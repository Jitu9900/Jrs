package com.jrs.courseapp

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val client get() = CourseCache.downloadHttpClient

    companion object {
        private const val CHANNEL_ID = "jrs_mantra_downloads"
        private const val HLS_PARALLELISM = 8
        private const val RANGE_PARALLELISM = 6
        private const val MIN_PARALLEL_FILE_BYTES = 2L * 1024L * 1024L
        private const val CHUNK_RETRY_COUNT = 3
    }

    private fun notificationId(): Int = id.hashCode() and 0x7FFFFFFF

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Course Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows progress for active offline course downloads"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundInfo(title: String, pct: Int, detail: String): ForegroundInfo {
        ensureNotificationChannel()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle(title.ifBlank { "JRS Mantra Download" })
            .setContentText(detail)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(100, pct.coerceIn(0, 100), pct <= 0)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId(), notification)
        }
    }

    private suspend fun promoteForeground(title: String, pct: Int, detail: String) {
        try {
            setForeground(buildForegroundInfo(title, pct, detail))
        } catch (_: Exception) {
            // Gracefully continue if notification permission not granted or OS restricts foreground promotion
        }
    }

    private fun auth(url: String, token: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return url
        return if (token.isBlank() || parsed.queryParameter("edge-cache-token") != null) url
        else parsed.newBuilder().addQueryParameter("edge-cache-token", token).build().toString()
    }

    private fun req(url: String, extraHeaders: Map<String, String> = emptyMap()) =
        Request.Builder().url(url).apply {
            AppConfig.STREAM_HEADERS.forEach { (k, v) -> header(k, v) }
            extraHeaders.forEach { (k, v) -> header(k, v) }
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
        val workDir = File(dir, ".work_${AppConfig.stableHash(url.substringBefore('?'))}").apply { mkdirs() }
        val staged = File(dir, "$name.$id.new")
        val dest = File(dir, name)

        promoteForeground(title, 0, if (hls) "Preparing parallel download…" else "Starting download…")

        try {
            require(url.isNotBlank()) { "Download URL missing" }
            setProgress(
                Data.Builder()
                    .putInt("percent", 0)
                    .putString("status", if (hls) "Loading playlist" else "Connecting")
                    .build()
            )

            when {
                hls -> downloadHlsParallel(url, token, title, workDir, staged)
                dash -> downloadDash(url, token, title, staged)
                else -> downloadDirectParallel(url, token, title, pdf, workDir, staged)
            }

            currentCoroutineContext().ensureActive()
            require(staged.exists() && staged.length() > 0L) { "Downloaded file is empty" }

            val backup = File(dir, "$name.backup")
            if (dest.exists()) {
                backup.delete()
                if (!dest.renameTo(backup)) dest.copyTo(backup, true)
            }
            if (!staged.renameTo(dest)) staged.copyTo(dest, true)
            staged.delete()
            require(dest.exists() && dest.length() > 0L) { "Saved file verification failed" }
            backup.delete()

            // Remove temp segment/chunk directory ONLY after verified completion
            workDir.deleteRecursively()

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
            // IMPORTANT: Keep workDir chunks/segments on disk so resuming continues from where it stopped!
            staged.delete()
            throw e
        } catch (e: Exception) {
            // Keep workDir intact for fast instant retry/resume!
            staged.delete()
            Result.failure(
                Data.Builder()
                    .putString("error", e.message ?: "Download failed")
                    .build()
            )
        }
    }

    private suspend fun getText(url: String, token: String): String {
        client.newCall(req(auth(url, token))).execute().use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            return r.body?.string() ?: error("Empty response")
        }
    }

    /**
     * Ultra-fast 8-way parallel HLS segment downloader with persistent per-segment disk caching.
     * Returning from background or retrying skips every segment already saved on disk!
     */
    private suspend fun downloadHlsParallel(
        manifest: String,
        token: String,
        title: String,
        workDir: File,
        output: File
    ) = coroutineScope {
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
        require(segments.isNotEmpty()) { "No HLS segments found" }

        val totalSegments = segments.size
        val segFiles = Array(totalSegments) { i -> File(workDir, String.format("seg_%05d.ts", i)) }
        val completedCount = AtomicInteger(0)
        val totalGotBytes = AtomicLong(0L)

        // Pre-count already-downloaded segments so resuming skips them immediately!
        for (f in segFiles) {
            if (f.exists() && f.length() > 0L) {
                completedCount.incrementAndGet()
                totalGotBytes.addAndGet(f.length())
            }
        }

        val semaphore = Semaphore(HLS_PARALLELISM)
        val progressLock = Any()
        var lastReportMs = SystemClock.elapsedRealtime()
        var lastReportBytes = totalGotBytes.get()
        var emaSpeedBps = 0.0

        suspend fun maybeReport(force: Boolean = false) {
            val now = SystemClock.elapsedRealtime()
            val shouldReport = synchronized(progressLock) {
                if (force || now - lastReportMs >= 300L) {
                    val dtSec = ((now - lastReportMs) / 1000.0).coerceAtLeast(0.1)
                    val curBytes = totalGotBytes.get()
                    val deltaBytes = (curBytes - lastReportBytes).coerceAtLeast(0L)
                    val instSpeed = deltaBytes / dtSec
                    emaSpeedBps = if (emaSpeedBps <= 0.0) instSpeed else (emaSpeedBps * 0.65 + instSpeed * 0.35)
                    lastReportMs = now
                    lastReportBytes = curBytes
                    true
                } else false
            }
            if (shouldReport) {
                val done = completedCount.get()
                val got = totalGotBytes.get()
                val estTotal = if (done > 0) (got / done) * totalSegments else 0L
                val pct = ((done * 97) / totalSegments).coerceIn(0, 97)
                val statusStr = "Part $done/$totalSegments (${HLS_PARALLELISM}x)"
                setProgress(
                    Data.Builder()
                        .putInt("percent", pct)
                        .putLong("received", got)
                        .putLong("total", estTotal)
                        .putLong("speedBps", emaSpeedBps.toLong())
                        .putString("status", statusStr)
                        .build()
                )
                promoteForeground(title, pct, "$pct% • ${AppConfig.formatBytes(emaSpeedBps.toLong())}/s")
            }
        }

        maybeReport(force = true)

        segments.indices.map { i ->
            async(Dispatchers.IO) {
                val targetFile = segFiles[i]
                if (targetFile.exists() && targetFile.length() > 0L) return@async
                semaphore.withPermit {
                    currentCoroutineContext().ensureActive()
                    val segUrl = auth(segments[i], token)
                    val tmpFile = File(workDir, String.format("seg_%05d.tmp", i))
                    var lastErr: Exception? = null
                    var ok = false
                    for (attempt in 1..CHUNK_RETRY_COUNT) {
                        try {
                            client.newCall(req(segUrl)).execute().use { r ->
                                if (!r.isSuccessful) error("Segment ${i + 1} HTTP ${r.code}")
                                val body = r.body ?: error("Empty segment")
                                body.byteStream().use { input ->
                                    tmpFile.outputStream().buffered(65536).use { out ->
                                        val buf = ByteArray(65536)
                                        while (true) {
                                            currentCoroutineContext().ensureActive()
                                            val n = input.read(buf)
                                            if (n < 0) break
                                            out.write(buf, 0, n)
                                            totalGotBytes.addAndGet(n.toLong())
                                        }
                                    }
                                }
                            }
                            if (!tmpFile.renameTo(targetFile)) {
                                tmpFile.copyTo(targetFile, overwrite = true)
                                tmpFile.delete()
                            }
                            ok = true
                            break
                        } catch (ce: CancellationException) {
                            tmpFile.delete()
                            throw ce
                        } catch (e: Exception) {
                            tmpFile.delete()
                            lastErr = e
                            if (attempt < CHUNK_RETRY_COUNT) delay(250L * attempt)
                        }
                    }
                    if (!ok) throw (lastErr ?: IllegalStateException("Segment ${i + 1} failed"))
                    completedCount.incrementAndGet()
                    maybeReport()
                }
            }
        }.awaitAll()

        setProgress(
            Data.Builder()
                .putInt("percent", 98)
                .putLong("received", totalGotBytes.get())
                .putLong("total", totalGotBytes.get())
                .putLong("speedBps", 0L)
                .putString("status", "Saving video…")
                .build()
        )
        promoteForeground(title, 98, "Finalizing video…")

        // Merge all ordered segments into final .ts file with large buffer
        output.outputStream().buffered(256 * 1024).use { out ->
            val buf = ByteArray(256 * 1024)
            for (f in segFiles) {
                currentCoroutineContext().ensureActive()
                f.inputStream().buffered(256 * 1024).use { inp ->
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            out.flush()
        }
    }

    /**
     * Parallel 6-way HTTP Range chunk downloader for MP4 / PDF files > 2 MB.
     * Falls back seamlessly to single-stream resumable download if server rejects Range.
     */
    private suspend fun downloadDirectParallel(
        url: String,
        token: String,
        title: String,
        isPdf: Boolean,
        workDir: File,
        output: File
    ) = coroutineScope {
        val authedUrl = auth(url, token)

        // Probe server for Content-Length and Range support
        var totalSize = -1L
        var supportsRange = false
        try {
            client.newCall(req(authedUrl, mapOf("Range" to "bytes=0-0"))).execute().use { r ->
                if (r.code == 206) {
                    supportsRange = true
                    val cr = r.header("Content-Range").orEmpty()
                    totalSize = cr.substringAfter('/', "").toLongOrNull() ?: -1L
                } else if (r.isSuccessful) {
                    totalSize = r.body?.contentLength() ?: -1L
                    supportsRange = r.header("Accept-Ranges")?.equals("bytes", true) == true
                }
            }
        } catch (_: Exception) {
            // Fall through to single-stream download
        }

        if (!supportsRange || totalSize < MIN_PARALLEL_FILE_BYTES) {
            downloadSingleResumable(authedUrl, title, isPdf, workDir, output)
            return@coroutineScope
        }

        val numChunks = RANGE_PARALLELISM
        val chunkSize = (totalSize + numChunks - 1) / numChunks
        val chunkFiles = Array(numChunks) { i -> File(workDir, "chunk_$i.part") }
        val totalGotBytes = AtomicLong(0L)

        // Count existing partial progress
        for (i in 0 until numChunks) {
            if (chunkFiles[i].exists()) {
                totalGotBytes.addAndGet(chunkFiles[i].length())
            }
        }

        val progressLock = Any()
        var lastReportMs = SystemClock.elapsedRealtime()
        var lastReportBytes = totalGotBytes.get()
        var emaSpeedBps = 0.0

        suspend fun maybeReport(force: Boolean = false) {
            val now = SystemClock.elapsedRealtime()
            val should = synchronized(progressLock) {
                if (force || now - lastReportMs >= 300L) {
                    val dtSec = ((now - lastReportMs) / 1000.0).coerceAtLeast(0.1)
                    val cur = totalGotBytes.get()
                    val inst = (cur - lastReportBytes).coerceAtLeast(0L) / dtSec
                    emaSpeedBps = if (emaSpeedBps <= 0.0) inst else (emaSpeedBps * 0.65 + inst * 0.35)
                    lastReportMs = now
                    lastReportBytes = cur
                    true
                } else false
            }
            if (should) {
                val got = totalGotBytes.get()
                val pct = ((got * 98L) / totalSize).toInt().coerceIn(0, 98)
                setProgress(
                    Data.Builder()
                        .putInt("percent", pct)
                        .putLong("received", got)
                        .putLong("total", totalSize)
                        .putLong("speedBps", emaSpeedBps.toLong())
                        .putString("status", if (isPdf) "Downloading PDF" else "Downloading (${numChunks}x)")
                        .build()
                )
                promoteForeground(title, pct, "$pct% • ${AppConfig.formatBytes(emaSpeedBps.toLong())}/s")
            }
        }

        maybeReport(force = true)

        (0 until numChunks).map { i ->
            async(Dispatchers.IO) {
                val startBase = i * chunkSize
                val endByte = minOf(totalSize - 1, startBase + chunkSize - 1)
                val expectedLen = endByte - startBase + 1
                val file = chunkFiles[i]
                var existingLen = if (file.exists()) file.length() else 0L
                if (existingLen >= expectedLen) return@async

                var lastErr: Exception? = null
                var ok = false
                for (attempt in 1..CHUNK_RETRY_COUNT) {
                    try {
                        val rangeStart = startBase + existingLen
                        val request = req(authedUrl, mapOf("Range" to "bytes=$rangeStart-$endByte"))
                        client.newCall(request).execute().use { resp ->
                            if (!resp.isSuccessful && resp.code != 206) error("HTTP ${resp.code}")
                            val body = resp.body ?: error("Empty chunk")
                            val append = resp.code == 206 && existingLen > 0L
                            if (!append && existingLen > 0L) {
                                totalGotBytes.addAndGet(-existingLen)
                                existingLen = 0L
                            }
                            java.io.FileOutputStream(file, append).buffered(65536).use { out ->
                                body.byteStream().use { inp ->
                                    val buf = ByteArray(65536)
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val n = inp.read(buf)
                                        if (n < 0) break
                                        out.write(buf, 0, n)
                                        existingLen += n
                                        totalGotBytes.addAndGet(n.toLong())
                                        maybeReport()
                                    }
                                }
                            }
                        }
                        ok = true
                        break
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        lastErr = e
                        if (attempt < CHUNK_RETRY_COUNT) delay(300L * attempt)
                    }
                }
                if (!ok) throw (lastErr ?: IllegalStateException("Chunk ${i + 1} failed"))
            }
        }.awaitAll()

        output.outputStream().buffered(256 * 1024).use { out ->
            val buf = ByteArray(256 * 1024)
            for (f in chunkFiles) {
                f.inputStream().buffered(256 * 1024).use { inp ->
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            out.flush()
        }
    }

    private suspend fun downloadSingleResumable(
        authedUrl: String,
        title: String,
        isPdf: Boolean,
        workDir: File,
        output: File
    ) {
        val partFile = File(workDir, "single.part")
        var got = if (partFile.exists()) partFile.length() else 0L
        val headers = if (got > 0L) mapOf("Range" to "bytes=$got-") else emptyMap()
        client.newCall(req(authedUrl, headers)).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) error("HTTP ${response.code}")
            val body = response.body ?: error("Empty response")
            val append = response.code == 206 && got > 0L
            if (!append) got = 0L
            val contentLen = body.contentLength()
            val total = if (contentLen > 0L) got + contentLen else -1L

            var lastTickMs = SystemClock.elapsedRealtime()
            var lastBytes = got
            var emaSpeed = 0.0

            java.io.FileOutputStream(partFile, append).buffered(65536).use { out ->
                body.byteStream().use { input ->
                    val b = ByteArray(65536)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(b)
                        if (n < 0) break
                        out.write(b, 0, n)
                        got += n

                        val now = SystemClock.elapsedRealtime()
                        if (now - lastTickMs >= 300L) {
                            val dtSec = ((now - lastTickMs) / 1000.0).coerceAtLeast(0.1)
                            val inst = ((got - lastBytes).coerceAtLeast(0L)) / dtSec
                            emaSpeed = if (emaSpeed <= 0.0) inst else (emaSpeed * 0.65 + inst * 0.35)
                            lastTickMs = now
                            lastBytes = got
                            val pct = if (total > 0L) ((got * 99L) / total).toInt().coerceIn(0, 99) else 0
                            setProgress(
                                Data.Builder()
                                    .putInt("percent", pct)
                                    .putLong("received", got)
                                    .putLong("total", total)
                                    .putLong("speedBps", emaSpeed.toLong())
                                    .putString("status", if (isPdf) "Downloading PDF" else "Downloading video")
                                    .build()
                            )
                            promoteForeground(title, pct, "$pct% • ${AppConfig.formatBytes(emaSpeed.toLong())}/s")
                        }
                    }
                }
            }
            require(got > 0L) { "Empty download" }
        }
        if (!partFile.renameTo(output)) {
            partFile.copyTo(output, overwrite = true)
            partFile.delete()
        }
    }

    private suspend fun downloadDash(url: String, token: String, title: String, output: File) =
        withContext(Dispatchers.IO) {
            promoteForeground(title, 0, "Remuxing DASH stream…")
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