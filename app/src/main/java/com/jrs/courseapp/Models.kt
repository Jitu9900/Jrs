package com.jrs.courseapp

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

object AppConfig {
    const val USER_AGENT = "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
    const val REFERER = "https://player.akamai.net.in/"
    val STREAM_HEADERS = mapOf(
        "Referer" to REFERER,
        "User-Agent" to USER_AGENT,
        "Accept" to "*/*",
        "Accept-Encoding" to "identity"
    )
    private val tokenPattern = Pattern.compile("edge-cache-token=([^&\\s]+)", Pattern.CASE_INSENSITIVE)

    fun extractToken(url: String): String? =
        tokenPattern.matcher(url).let { if (it.find()) it.group(1) else null }

    fun baseDirOf(url: String): String =
        url.substringBefore("?").substringBeforeLast("/", "")

    fun safeName(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|]+"), "_")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '.', '_')
            .ifBlank { "download" }
            .take(100)

    fun normalize(s: String): String = s.lowercase(Locale.ROOT)
        .replace(Regex("\\[(pdf|video)\\]", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\.(pdf|mp4|m3u8|mpd)$"), "")
        .replace(Regex("\\b(pdf|video)\\b"), "")
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim()

    fun displayCourseTitle(raw: String): String =
        raw.removeSuffix(".txt").replace('_', ' ').trim()

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, if (kb < 10.0) "%.1f KB" else "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, if (mb < 100.0) "%.1f MB" else "%.0f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return "0:00"
        val totalSec = ms / 1000L
        val hrs = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hrs > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%d:%02d", mins, secs)
        }
    }

    fun stableHash(input: String): String {
        var h = 5381L
        for (ch in input) {
            h = ((h shl 5) + h + ch.code) and 0x7FFFFFFFL
        }
        return h.toString(36)
    }
}

data class CourseRepoFile(val name: String, val downloadUrl: String)

data class MediaItem(
    val course: String,
    val subject: String,
    val unit: String,
    val lectureNo: Int,
    val title: String,
    val url: String,
    val isPdf: Boolean,
    val folderPath: List<String> = emptyList()
) {
    val fileName: String
        get() = "${AppConfig.safeName(title)}.${
            when {
                isPdf -> "pdf"
                url.substringBefore('?').endsWith(".mpd", true) -> "mp4"
                url.substringBefore('?').endsWith(".m3u8", true) -> "ts"
                else -> "mp4"
            }
        }"
}

data class LectureGroup(
    val key: String,
    val title: String,
    val video: MediaItem?,
    val pdf: MediaItem?,
    val unit: String,
    val subject: String,
    val lectureNo: Int
)

data class ParsedCourse(
    val courseName: String,
    val rawUrl: String,
    val items: List<MediaItem>,
    val tokenPool: TokenPool,
    val folderCount: Int,
    val videoCount: Int,
    val pdfCount: Int,
    val fetchedAtMs: Long
)

data class ResumeEntry(
    val key: String,
    val title: String,
    val urlOrPath: String,
    val token: String,
    val isPdf: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val pageIndex: Int,
    val numPages: Int,
    val updatedAtMs: Long
)

class TokenPool {
    private val pool = ConcurrentHashMap<String, String>()
    fun addFromUrl(url: String) {
        AppConfig.extractToken(url)?.let { pool[AppConfig.baseDirOf(url)] = it }
    }
    fun tokenFor(url: String): String? =
        AppConfig.extractToken(url) ?: pool[AppConfig.baseDirOf(url)]
}

/**
 * Shared networking, persistent metadata cache, background preloader, and playback progress store.
 */
object CourseCache {
    private const val PREFS = "jrs_mantra_prefs"
    private const val CATALOG_TTL_MS = 10L * 60L * 1000L
    private const val COURSE_TTL_MS = 30L * 60L * 1000L

    // Single pooled OkHttpClient shared for API / PDF / metadata
    val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    // High-throughput OkHttpClient dedicated to parallel HLS segment & Range chunk downloads
    val downloadHttpClient: OkHttpClient by lazy {
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 40
            maxRequestsPerHost = 20
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(20, 5, TimeUnit.MINUTES))
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val memoryCatalog = ConcurrentHashMap<String, List<CourseRepoFile>>()
    private val memoryCourses = ConcurrentHashMap<String, ParsedCourse>()
    private val inFlightUrls = ConcurrentHashMap.newKeySet<String>()
    private var catalogFetchedAt = 0L

    private fun metaDir(context: Context): File =
        File(context.cacheDir, "jrs_meta").apply { mkdirs() }

    private fun catalogFile(context: Context): File =
        File(metaDir(context), "catalog.json")

    private fun courseFile(context: Context, rawUrl: String): File =
        File(metaDir(context), "course_${AppConfig.stableHash(rawUrl)}.txt")

    private fun appxCourseFile(context: Context, rawUrl: String): File =
        File(metaDir(context), "appx_course_${AppConfig.stableHash(rawUrl)}.json")

    private fun saveAppxCourse(context: Context, parsed: ParsedCourse) {
        val array = JSONArray()
        parsed.items.forEach { item ->
            array.put(org.json.JSONObject()
                .put("subject", item.subject)
                .put("unit", item.unit)
                .put("lectureNo", item.lectureNo)
                .put("title", item.title)
                .put("url", item.url)
                .put("isPdf", item.isPdf)
                .put("folderPath", JSONArray(item.folderPath)))
        }
        runCatching { appxCourseFile(context, parsed.rawUrl).writeText(array.toString()) }
    }

    private fun readAppxCourse(context: Context, courseName: String, rawUrl: String): ParsedCourse? {
        val file = appxCourseFile(context, rawUrl)
        if (!file.exists() || file.length() == 0L) return null
        val array = JSONArray(file.readText())
        val tokenPool = TokenPool()
        val items = ArrayList<MediaItem>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val url = obj.optString("url")
            if (url.isBlank()) continue
            val pathArray = obj.optJSONArray("folderPath") ?: JSONArray()
            val path = (0 until pathArray.length()).map { pathArray.optString(it) }
            val pdf = obj.optBoolean("isPdf")
            if (!pdf) tokenPool.addFromUrl(url)
            items.add(MediaItem(courseName, obj.optString("subject", "General"),
                obj.optString("unit", "General"), obj.optInt("lectureNo", 999),
                obj.optString("title", "Lesson"), url, pdf, path))
        }
        val folders = items.flatMap { item ->
            (1..item.folderPath.size).map { item.folderPath.take(it).joinToString("/") }
        }.distinct().size
        return ParsedCourse(courseName, rawUrl, items, tokenPool, folders,
            items.count { !it.isPdf }, items.count { it.isPdf }, file.lastModified())
            .also { memoryCourses[rawUrl] = it }
    }

    fun parseCourseText(courseName: String, rawUrl: String, text: String, fetchedAtMs: Long = System.currentTimeMillis()): ParsedCourse {
        val parsed = mutableListOf<MediaItem>()
        val seen = mutableSetOf<String>()
        val tokenPool = TokenPool()
        val foldersSet = mutableSetOf<String>()
        var videos = 0
        var pdfs = 0

        val unitRe = Regex("(?:unit|u)\\s*[-_:#]*0*(\\d+)", RegexOption.IGNORE_CASE)
        val lecRe = Regex("(?:lecture|lect|lec|lesson)\\s*[-_:#]*0*(\\d+)", RegexOption.IGNORE_CASE)

        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isBlank()) return@forEach
            val urlMatch = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(line) ?: return@forEach
            val url = urlMatch.value.trimEnd(')', ']', '}', ',', ';')
            if (!seen.add(url)) return@forEach
            val cleanUrl = url.substringBefore('?').lowercase(Locale.ROOT)
            val pdf = cleanUrl.endsWith(".pdf")
            val video = cleanUrl.endsWith(".mp4") || cleanUrl.endsWith(".m3u8") || cleanUrl.endsWith(".mpd")
            if (!pdf && !video) return@forEach

            if (pdf) pdfs++ else videos++

            val prefix = line.substring(0, urlMatch.range.first).trim().trimEnd(':').trim()
            val close = prefix.indexOf(']')
            val open = prefix.indexOf('[')
            val pathText = if (open >= 0 && close > open) prefix.substring(open + 1, close) else ""
            val titleText = if (close >= 0) prefix.substring(close + 1).trim().trimStart(':', '-', '|') else prefix
            val folders = pathText.split(Regex("\\s*(?:→|->|/)\\s*"))
                .map { it.trim() }
                .filter { it.isNotBlank() && !it.equals("Home", true) }

            if (folders.isNotEmpty()) {
                val sb = StringBuilder()
                for (f in folders) {
                    if (sb.isNotEmpty()) sb.append('/')
                    sb.append(f)
                    foldersSet.add(sb.toString())
                }
            }

            val title = titleText
                .replace(Regex("\\s*\\[(?:PDF|VIDEO)]\\s*$", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s*[✓✔]\\s*done\\s*$", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s{2,}"), " ")
                .trim()
                .ifBlank { url.substringAfterLast('/').substringBefore('?') }

            if (video) tokenPool.addFromUrl(url)
            val unit = unitRe.find(title)?.groupValues?.getOrNull(1)?.let { "Unit ${it.padStart(2, '0')}" }
                ?: folders.lastOrNull() ?: "General"
            val lectureNo = lecRe.find(title)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 999
            val subject = folders.firstOrNull() ?: "General"
            parsed.add(MediaItem(courseName, subject, unit, lectureNo, title, url, pdf, folders))
        }

        return ParsedCourse(
            courseName = courseName,
            rawUrl = rawUrl,
            items = parsed,
            tokenPool = tokenPool,
            folderCount = foldersSet.size,
            videoCount = videos,
            pdfCount = pdfs,
            fetchedAtMs = fetchedAtMs
        )
    }

    fun getCachedCatalog(context: Context): List<CourseRepoFile>? {
        memoryCatalog["main"]?.let { return it }
        return try {
            val file = catalogFile(context)
            if (!file.exists()) return null
            val array = JSONArray(file.readText())
            val found = mutableListOf<CourseRepoFile>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                found.add(CourseRepoFile(obj.optString("name"), obj.optString("url")))
            }
            if (found.isNotEmpty()) {
                catalogFetchedAt = file.lastModified()
                memoryCatalog["main"] = found
                found
            } else null
        } catch (_: Exception) {
            null
        }
    }

    fun isCatalogFresh(context: Context): Boolean {
        val file = catalogFile(context)
        val ts = if (catalogFetchedAt > 0L) catalogFetchedAt else file.lastModified()
        return ts > 0L && (System.currentTimeMillis() - ts) < CATALOG_TTL_MS
    }

    suspend fun fetchCatalog(context: Context, force: Boolean = false): List<CourseRepoFile> =
        withContext(Dispatchers.IO) {
            if (!force) {
                val cached = getCachedCatalog(context)
                if (cached != null && isCatalogFresh(context)) return@withContext cached
            }
            try {
                val sorted = AppxApi.fetchCatalog(context)
                val saveArr = JSONArray()
                sorted.forEach {
                    saveArr.put(org.json.JSONObject().put("name", it.name).put("url", it.downloadUrl))
                }
                runCatching { catalogFile(context).writeText(saveArr.toString()) }
                catalogFetchedAt = System.currentTimeMillis()
                memoryCatalog["main"] = sorted
                EventLogger.log(context, "catalog_loaded", "courses=${sorted.size}")
                sorted
            } catch (e: Exception) {
                EventLogger.log(context, "catalog_error", "Appx catalog request failed", e)
                throw e
            }
        }

    fun getCachedCourse(context: Context, courseName: String, rawUrl: String): ParsedCourse? {
        memoryCourses[rawUrl]?.let { return it }
        if (rawUrl.startsWith("appx://")) {
            return try { readAppxCourse(context, courseName, rawUrl) } catch (_: Exception) { null }
        }
        return try {
            val file = courseFile(context, rawUrl)
            if (!file.exists() || file.length() == 0L) return null
            val parsed = parseCourseText(courseName, rawUrl, file.readText(), file.lastModified())
            memoryCourses[rawUrl] = parsed
            parsed
        } catch (_: Exception) {
            null
        }
    }

    fun isCourseFresh(parsed: ParsedCourse?): Boolean =
        parsed != null && (System.currentTimeMillis() - parsed.fetchedAtMs) < COURSE_TTL_MS

    suspend fun fetchCourseMetadata(
        context: Context,
        courseName: String,
        rawUrl: String,
        force: Boolean = false
    ): ParsedCourse = withContext(Dispatchers.IO) {
        if (!force) {
            val cached = getCachedCourse(context, courseName, rawUrl)
            if (isCourseFresh(cached)) return@withContext cached!!
        }
        if (rawUrl.startsWith("appx://")) {
            try {
                val parsed = AppxApi.fetchCourseMetadata(courseName, rawUrl)
                memoryCourses[rawUrl] = parsed
                saveAppxCourse(context, parsed)
                EventLogger.log(context, "course_loaded", "course=$courseName items=${parsed.items.size}")
                return@withContext parsed
            } catch (e: Exception) {
                EventLogger.log(context, "course_error", "course=$courseName", e)
                throw e
            }
        }
        val req = Request.Builder()
            .url(rawUrl)
            .header("User-Agent", AppConfig.USER_AGENT)
            .build()
        httpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) error("Course file returned HTTP ${res.code}")
            val text = res.body?.string().orEmpty()
            runCatching { courseFile(context, rawUrl).writeText(text) }
            val parsed = parseCourseText(courseName, rawUrl, text, System.currentTimeMillis())
            memoryCourses[rawUrl] = parsed
            parsed
        }
    }

    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Preloads only lightweight TXT course metadata (never video/PDF files)
     * with max concurrency of 2 to protect mobile data, battery, and memory.
     */
    suspend fun preloadCourses(
        context: Context,
        courses: List<CourseRepoFile>,
        onCourseLoaded: suspend (String, ParsedCourse) -> Unit,
        onProgress: suspend (Int, Int) -> Unit
    ) = coroutineScope {
        if (courses.isEmpty()) return@coroutineScope
        val total = courses.size
        var done = 0
        val semaphore = Semaphore(2)
        val lock = Any()

        // Immediately emit already-cached entries
        val toFetch = mutableListOf<CourseRepoFile>()
        for (course in courses) {
            val name = course.name.removeSuffix(".txt")
            val cached = getCachedCourse(context, name, course.downloadUrl)
            if (cached != null) {
                onCourseLoaded(course.downloadUrl, cached)
            }
            if (isCourseFresh(cached)) {
                done++
            } else {
                toFetch.add(course)
            }
        }
        onProgress(done, total)

        if (!isOnline(context) || toFetch.isEmpty()) return@coroutineScope

        toFetch.map { course ->
            async(Dispatchers.IO) {
                if (!inFlightUrls.add(course.downloadUrl)) return@async
                try {
                    semaphore.withPermit {
                        val name = course.name.removeSuffix(".txt")
                        val parsed = fetchCourseMetadata(context, name, course.downloadUrl, force = false)
                        onCourseLoaded(course.downloadUrl, parsed)
                    }
                } catch (_: Exception) {
                    // Silent background preload failure; explicit open shows retry UI
                } finally {
                    inFlightUrls.remove(course.downloadUrl)
                    val cur = synchronized(lock) { ++done }
                    onProgress(cur.coerceAtMost(total), total)
                }
            }
        }.awaitAll()
    }

    fun saveVideoProgress(
        context: Context,
        urlOrPath: String,
        title: String,
        token: String,
        positionMs: Long,
        durationMs: Long,
        speed: Float
    ) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = AppConfig.stableHash(urlOrPath.substringBefore('?'))
        prefs.edit()
            .putLong("vid_pos_$key", positionMs.coerceAtLeast(0L))
            .putLong("vid_dur_$key", durationMs.coerceAtLeast(0L))
            .putFloat("vid_spd_$key", speed)
            .putString("last_type", "video")
            .putString("last_title", title)
            .putString("last_url", urlOrPath)
            .putString("last_token", token)
            .putLong("last_pos", positionMs.coerceAtLeast(0L))
            .putLong("last_dur", durationMs.coerceAtLeast(0L))
            .putLong("last_ts", System.currentTimeMillis())
            .apply()
    }

    fun getVideoPosition(context: Context, urlOrPath: String): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = AppConfig.stableHash(urlOrPath.substringBefore('?'))
        val pos = prefs.getLong("vid_pos_$key", 0L)
        val dur = prefs.getLong("vid_dur_$key", 0L)
        return if (pos > 4000L && (dur <= 0L || pos < dur - 8000L)) pos else 0L
    }

    fun getVideoSpeed(context: Context, urlOrPath: String): Float {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = AppConfig.stableHash(urlOrPath.substringBefore('?'))
        return prefs.getFloat("vid_spd_$key", 1.0f).coerceIn(0.5f, 3.0f)
    }

    fun savePdfProgress(
        context: Context,
        urlOrPath: String,
        title: String,
        token: String,
        pageIndex: Int,
        numPages: Int,
        zoom: Float
    ) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = AppConfig.stableHash(urlOrPath.substringBefore('?'))
        prefs.edit()
            .putInt("pdf_page_$key", pageIndex.coerceAtLeast(0))
            .putInt("pdf_pages_$key", numPages.coerceAtLeast(0))
            .putFloat("pdf_zoom_$key", zoom.coerceIn(1.0f, 3.0f))
            .putString("last_type", "pdf")
            .putString("last_title", title)
            .putString("last_url", urlOrPath)
            .putString("last_token", token)
            .putInt("last_page", pageIndex.coerceAtLeast(0))
            .putInt("last_pages", numPages.coerceAtLeast(0))
            .putLong("last_ts", System.currentTimeMillis())
            .apply()
    }

    fun getPdfPage(context: Context, urlOrPath: String): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getInt("pdf_page_${AppConfig.stableHash(urlOrPath.substringBefore('?'))}", 0)
    }

    fun getPdfZoom(context: Context, urlOrPath: String): Float {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getFloat("pdf_zoom_${AppConfig.stableHash(urlOrPath.substringBefore('?'))}", 1.0f).coerceIn(1.0f, 3.0f)
    }

    fun getLastResume(context: Context): ResumeEntry? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val url = prefs.getString("last_url", null) ?: return null
        val title = prefs.getString("last_title", null) ?: return null
        val isPdf = prefs.getString("last_type", "video") == "pdf"
        return ResumeEntry(
            key = AppConfig.stableHash(url.substringBefore('?')),
            title = title,
            urlOrPath = url,
            token = prefs.getString("last_token", "").orEmpty(),
            isPdf = isPdf,
            positionMs = prefs.getLong("last_pos", 0L),
            durationMs = prefs.getLong("last_dur", 0L),
            pageIndex = prefs.getInt("last_page", 0),
            numPages = prefs.getInt("last_pages", 0),
            updatedAtMs = prefs.getLong("last_ts", 0L)
        )
    }

    fun isWifiOnly(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("wifi_only_dl", false)

    fun setWifiOnly(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("wifi_only_dl", enabled)
            .apply()
    }

    fun isDarkMode(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("dark_mode", false)

    fun setDarkMode(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("dark_mode", enabled)
            .apply()
    }

    fun downloadsDir(context: Context): File =
        File(context.filesDir, "downloads/JRS").apply { mkdirs() }
}
