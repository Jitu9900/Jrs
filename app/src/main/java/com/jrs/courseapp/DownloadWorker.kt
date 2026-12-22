package com.jrs.courseapp

import android.content.Context
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.net.URL

class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val client get() = CourseCache.httpClient

    private fun auth(url: String, token: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return url
        return if (token.isBlank() || parsed.queryParameter("edge-cache-token") != null) url
        else parsed.newBuilder().addQueryParameter("edge-cache-token", token).build().toString()
    }

    private fun req(url: String) = Request.Builder().url(url).apply {
        AppConfig.STREAM_HEADERS.forEach { (k, v) -> header(k, v) }
    }.build()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = inputData.getString("url").orEmpty()
        val token = inputData.getString("token").orEmpty()
        val title = inputData.getString("title").orEmpty()
        val requested = inputData.getString("fileName") ?: "download.bin"
        val pdf = inputData.getBoolean("isPdf", requested.endsWith(".pdf", true))
        val hls = url.substringBefore('?').endsWith(".m3u8", true)
        val dash = url.substringBefore('?').endsWith(".mpd", true)
        val name = when {
            hls -> requested.substringBeforeLast('.') + ".ts"
            dash -> requested.substringBeforeLast('.') + ".mp4"
            else -> requested
        }
        val dir = CourseCache.downloadsDir(applicationContext)
        val temp = File(dir, "$name.$id.part")
        val staged = File(dir, "$name.$id.new")
        val dest = File(dir, name)
        try {
            require(url.isNotBlank()) { "Download URL missing" }
            setProgress(
                Data.Builder()
                    .putInt("percent", 0)
                    .putString("status", if (hls) "Loading stream playlist" else "Connecting")
                    .build()
            )
            when {
                hls -> downloadHls(url, token, temp)
                dash -> downloadDash(url, token, temp)
                else -> downloadFile(url, token, temp, pdf)
            }
            currentCoroutineContext().ensureActive()
            require(temp.exists() && temp.length() > 0L) { "Downloaded file is empty" }
            if (!temp.renameTo(staged)) temp.copyTo(staged, true)
            temp.delete()
            require(staged.exists() && staged.length() > 0L) { "Could not finalize download" }

            val backup = File(dir, "$name.backup")
            if (dest.exists()) {
                backup.delete()
                if (!dest.renameTo(backup)) dest.copyTo(backup, true)
            }
            if (!staged.renameTo(dest)) staged.copyTo(dest, true)
            staged.delete()
            require(dest.exists() && dest.length() > 0L) { "Saved file verification failed" }
            backup.delete()

            val finalBytes = dest.length()
            setProgress(
                Data.Builder()
                    .putInt("percent", 100)
                    .putLong("received", finalBytes)
                    .putLong("total", finalBytes)
                    .putLong("speedBps", 0L)
                    .putString("status", "Saved offline")
                    .build()
            )
            Result.success(
                Data.Builder()
                    .putString("savedName", name)
                    .putString("title", title)
                    .putLong("sizeBytes", finalBytes)
                    .putBoolean("isPdf", pdf)
                    .build()
            )
        } catch (e: CancellationException) {
            temp.delete()
            staged.delete()
            throw e
        } catch (e: Exception) {
            temp.delete()
            staged.delete()
            Result.failure(
                Data.Builder()
                    .putString("error", e.message ?: "Download failed")
                    .build()
            )
        }
    }

    private suspend fun downloadFile(url: String, token: String, output: File, isPdf: Boolean) {
        client.newCall(req(auth(url, token))).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val body = response.body ?: error("Empty response")
            val total = body.contentLength()
            var got = 0L
            var lastTickMs = SystemClock.elapsedRealtime()
            var lastBytes = 0L

            body.byteStream().use { input ->
                output.outputStream().buffered().use { out ->
                    val b = ByteArray(65536)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(b)
                        if (n < 0) break
                        out.write(b, 0, n)
                        got += n

                        val now = SystemClock.elapsedRealtime()
                        if (now - lastTickMs >= 250L) {
                            val dtSec = ((now - lastTickMs) / 1000.0).coerceAtLeast(0.05)
                            val speedBps = ((got - lastBytes) / dtSec).toLong().coerceAtLeast(0L)
                            lastTickMs = now
                            lastBytes = got
                            val pct = if (total > 0L) (got * 99 / total).toInt().coerceIn(0, 99) else 0
                            setProgress(
                                Data.Builder()
                                    .putInt("percent", pct)
                                    .putLong("received", got)
                                    .putLong("total", total)
                                    .putLong("speedBps", speedBps)
                                    .putString("status", if (isPdf) "Downloading PDF" else "Downloading video")
                                    .build()
                            )
                        }
                    }
                }
            }
            require(got > 0L) { "Empty download" }
        }
    }

    private suspend fun getText(url: String, token: String): String {
        client.newCall(req(auth(url, token))).execute().use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            return r.body?.string() ?: error("Empty response")
        }
    }

    private suspend fun downloadHls(manifest: String, token: String, output: File) {
        var playlistUrl = auth(manifest, token)
        var playlist = getText(playlistUrl, token)
        if (playlist.lineSequence().any { it.trim().startsWith("#EXT-X-STREAM-INF") }) {
            val lines = playlist.lineSequence().toList()
            val variants = lines.mapIndexedNotNull { i, line ->
                if (line.trim().startsWith("#EXT-X-STREAM-INF")) {
                    val bw = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    val next = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.trim().startsWith("#") }
                    if (next != null) bw to next.trim() else null
                } else null
            }
            val best = variants.maxByOrNull { it.first } ?: error("No HLS variant")
            playlistUrl = URL(URL(playlistUrl), best.second).toString()
            playlist = getText(playlistUrl, token)
        }
        val segments = playlist.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { URL(URL(playlistUrl), it).toString() }
            .toList()
        require(segments.isNotEmpty()) { "No HLS segments" }

        var gotBytes = 0L
        var lastTickMs = SystemClock.elapsedRealtime()
        var lastBytes = 0L

        output.outputStream().buffered().use { out ->
            segments.forEachIndexed { i, segment ->
                currentCoroutineContext().ensureActive()
                client.newCall(req(auth(segment, token))).execute().use { r ->
                    if (!r.isSuccessful) error("Segment ${i + 1} HTTP ${r.code}")
                    val copied = (r.body ?: error("Empty segment")).byteStream().use { it.copyTo(out, 65536) }
                    gotBytes += copied
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastTickMs >= 250L || i == segments.lastIndex) {
                    val dtSec = ((now - lastTickMs) / 1000.0).coerceAtLeast(0.05)
                    val speedBps = ((gotBytes - lastBytes) / dtSec).toLong().coerceAtLeast(0L)
                    lastTickMs = now
                    lastBytes = gotBytes
                    val estTotal = (gotBytes / (i + 1).coerceAtLeast(1)) * segments.size
                    out.flush()
                    setProgress(
                        Data.Builder()
                            .putInt("percent", ((i + 1) * 99 / segments.size).coerceIn(0, 99))
                            .putLong("received", gotBytes)
                            .putLong("total", estTotal)
                            .putLong("speedBps", speedBps)
                            .putString("status", "Segment ${i + 1} of ${segments.size}")
                            .build()
                    )
                }
            }
        }
    }

    private suspend fun downloadDash(url: String, token: String, output: File) = withContext(Dispatchers.IO) {
        setProgress(
            Data.Builder()
                .putInt("percent", 0)
                .putString("status", "Remuxing DASH stream")
                .build()
        )
        val headers = AppConfig.STREAM_HEADERS.entries.joinToString("") { (k, v) -> "$k: $v\r\n" }
        val s = FFmpegKit.executeWithArguments(
            arrayOf(
                "-y", "-headers", headers, "-i", auth(url, token),
                "-map", "0:v:0?", "-map", "0:a:0?",
                "-c", "copy", "-movflags", "+faststart", "-f", "mp4",
                output.absolutePath
            )
        )
        if (!ReturnCode.isSuccess(s.returnCode) || !output.exists() || output.length() == 0L) {
            error("DASH failed: ${s.failStackTrace ?: s.returnCode}")
        }
    }
}