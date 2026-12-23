package com.jrs.courseapp

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Appx course catalog adapter. It only consumes ordinary, directly supplied media URLs;
 * it does not decrypt protected fields or request DRM license/link endpoints.
 */
object AppxApi {
    private const val APPX_API = "https://jrsmantraapi.akamai.net.in"
    private const val AUTH_JSON_URL = "https://raw.githubusercontent.com/Jitu9900/Authorization/main/2deef6e253700203.json"
    private const val UA = "okhttp/4.9.1"
    private val courseCache = ConcurrentHashMap<String, ParsedCourse>()
    @Volatile private var auth: Pair<String, String>? = null

    // Keep metadata calls gentle; never fan out requests to the Appx host.
    private const val MIN_REQUEST_GAP_MS = 350L
    @Volatile private var lastRequestAtMs = 0L
    @Volatile private var blockedUntilMs = 0L

    private fun paceRequests() {
        synchronized(this) {
            val now = System.currentTimeMillis()
            val allowedAt = maxOf(lastRequestAtMs + MIN_REQUEST_GAP_MS, blockedUntilMs)
            val waitMs = (allowedAt - now).coerceAtLeast(0L)
            if (waitMs > 0L) Thread.sleep(waitMs)
            lastRequestAtMs = System.currentTimeMillis()
        }
    }

    private fun credentials(): Pair<String, String> {
        auth?.let { return it }
        val req = Request.Builder().url(AUTH_JSON_URL).header("Accept", "application/json").build()
        CourseCache.httpClient.newCall(req).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            check(response.isSuccessful) { "Authorization repository HTTP ${response.code}" }
            val json = JSONObject(raw)
            val token = json.optString("token").trim()
            val userId = json.optString("user_id").trim().ifBlank { json.optString("jwt_id").trim() }
            check(token.isNotBlank() && userId.isNotBlank()) { "Token/user_id missing in Authorization repository JSON." }
            return (token to userId).also { auth = it }
        }
    }

    private fun request(path: String): JSONArray {
        require(path.startsWith("/get/")) { "Invalid Appx API path." }
        val (token, userId) = credentials()
        val separator = if (path.contains("?")) "&" else "?"
        val withUser = if (Regex("(?i)([?&]userid=)").containsMatchIn(path)) path else "$path${separator}userid=${encode(userId)}"
        paceRequests()
        val req = Request.Builder()
            .url(APPX_API + withUser)
            .get()
            .header("Authorization", token)
            .header("User-ID", userId)
            .header("Auth-Key", "appxapi")
            .header("Client-Service", "Appx")
            .header("source", "website")
            .header("User-Agent", UA)
            .header("Accept", "application/json")
            .build()
        CourseCache.httpClient.newCall(req).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (response.code == 429) {
                val retrySeconds = response.header("Retry-After")?.toLongOrNull()?.coerceIn(2L, 120L) ?: 21L
                synchronized(this) { blockedUntilMs = maxOf(blockedUntilMs, System.currentTimeMillis() + retrySeconds * 1000L) }
                error("Appx API rate limited (429). Retry after about ${retrySeconds}s.")
            }
            if (!response.isSuccessful) error("Appx API HTTP ${response.code}: ${raw.take(240)}")
            val trimmed = raw.trim()
            if (trimmed.startsWith("[")) return JSONArray(trimmed)
            val body = runCatching { JSONObject(trimmed) }
                .getOrElse { error("Invalid Appx response") }
            val data = body.opt("data")
            return when (data) {
                is JSONArray -> data
                is JSONObject -> JSONArray().put(data)
                else -> if (body.has("id")) JSONArray().put(body) else JSONArray()
            }
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    suspend fun fetchCatalog(context: Context): List<CourseRepoFile> = withContext(Dispatchers.IO) {
        val candidates = listOf(
            "/get/mycoursev2",
            "/get/mycourse",
            "/get/get_all_purchases?item_type=10"
        )
        var courses = emptyList<JSONObject>()
        for (path in candidates) {
            val data = request(path)
            val found = mutableListOf<JSONObject>()
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val nested = item.optJSONArray("coursedt")
                if (nested != null) {
                    for (j in 0 until nested.length()) nested.optJSONObject(j)?.let(found::add)
                } else if (item.has("id")) found.add(item)
            }
            if (found.isNotEmpty()) {
                courses = found
                break
            }
        }
        val unique = linkedMapOf<String, CourseRepoFile>()
        courses.forEach { c ->
            val id = c.optString("id").trim()
            if (id.isNotEmpty() && id != "null") {
                val name = c.optString("course_name").takeIf { it.isNotBlank() && it != "null" } ?: "Course $id"
                unique[id] = CourseRepoFile(name, "appx://course/$id")
            }
        }
        require(unique.isNotEmpty()) { "No courses returned for this Appx account." }
        unique.values.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    suspend fun fetchCourseMetadata(courseName: String, rawUrl: String): ParsedCourse = withContext(Dispatchers.IO) {
        courseCache[rawUrl]?.let { return@withContext it }
        val courseId = rawUrl.substringAfterLast('/').takeIf { it.isNotBlank() }
            ?: error("Invalid Appx course reference.")
        val tokenPool = TokenPool()
        val items = linkedMapOf<String, MediaItem>()
        val folders = linkedSetOf<String>()

        fun addMaterial(obj: JSONObject, path: List<String>, fallbackType: String = "") {
            val type = obj.optString("material_type", fallbackType).uppercase(Locale.ROOT)
            val title = obj.optString("Title").takeIf { it.isNotBlank() && it != "null" }
                ?: obj.optString("title").takeIf { it.isNotBlank() && it != "null" }
                ?: obj.optString("name").takeIf { it.isNotBlank() && it != "null" }
                ?: "Lesson ${obj.optString("id")}"
            if (type == "FOLDER") return
            if (type !in setOf("VIDEO", "PDF", "IMAGE", "TEST")) return

            // Use only direct, ordinary URLs supplied as readable URL fields.
            val candidates = listOf("pdf_url", "video_url", "download_link", "file_url", "attachment_url", "url", "path")
            val direct = candidates.asSequence().map { key -> obj.optString(key).trim() }
                .firstOrNull { value ->
                    value.startsWith("https://") || value.startsWith("http://")
                } ?: return
            val lower = direct.substringBefore('?').lowercase(Locale.ROOT)
            val isPdf = type == "PDF" || type == "TEST" && lower.endsWith(".pdf")
            val isVideo = type == "VIDEO" && (lower.endsWith(".mp4") || lower.endsWith(".m3u8"))
            if (!isPdf && !isVideo) return
            if (isVideo) tokenPool.addFromUrl(direct)
            val subject = path.firstOrNull() ?: "General"
            val unit = path.lastOrNull() ?: "General"
            val key = direct.substringBefore('?')
            items.putIfAbsent(key, MediaItem(
                course = courseName, subject = subject, unit = unit,
                lectureNo = Regex("(?:lecture|lect|lec|lesson)\\s*[-_:#]*0*(\\d+)", RegexOption.IGNORE_CASE)
                    .find(title)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 999,
                title = title, url = direct, isPdf = isPdf, folderPath = path
            ))
        }

        suspend fun walkFolder(parentId: String, path: List<String>, depth: Int) {
            if (depth > 12) return
            val data = request("/get/folder_contentsv3?start=0&course_id=${encode(courseId)}&parent_id=${encode(parentId)}")
            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                val type = obj.optString("material_type").uppercase(Locale.ROOT)
                val title = obj.optString("Title").takeIf { it.isNotBlank() && it != "null" }
                    ?: obj.optString("id")
                if (type == "FOLDER") {
                    val next = path + title
                    folders.add(next.joinToString("/"))
                    walkFolder(obj.optString("id"), next, depth + 1)
                } else addMaterial(obj, path)
            }
        }

        val courseList = request("/get/mycoursev2")
        var folderWise = false
        for (i in 0 until courseList.length()) {
            val c = courseList.optJSONObject(i) ?: continue
            if (c.optString("id") == courseId) {
                folderWise = c.optString("folder_wise_course") == "1"
                break
            }
            val nested = c.optJSONArray("coursedt")
            if (nested != null) for (j in 0 until nested.length()) {
                val n = nested.optJSONObject(j) ?: continue
                if (n.optString("id") == courseId) folderWise = n.optString("folder_wise_course") == "1"
            }
        }

        if (!folderWise) {
            val subjects = request("/get/allsubjectfrmlivecourseclass?courseid=${encode(courseId)}&start=-1")
            for (i in 0 until subjects.length()) {
                val subject = subjects.optJSONObject(i) ?: continue
                val sid = subject.optString("subjectid")
                val subjectName = subject.optString("subject_name").ifBlank { "Subject" }
                val topics = request("/get/alltopicfrmlivecourseclass?courseid=${encode(courseId)}&subjectid=${encode(sid)}&start=-1")
                for (j in 0 until topics.length()) {
                    val topic = topics.optJSONObject(j) ?: continue
                    val tid = topic.optString("topicid")
                    val topicName = topic.optString("topic_name").ifBlank { "Topic" }
                    val lessons = request("/get/livecourseclassbycoursesubtopconceptapiv3?topicid=${encode(tid)}&start=-1&courseid=${encode(courseId)}&subjectid=${encode(sid)}")
                    for (k in 0 until lessons.length()) {
                        lessons.optJSONObject(k)?.let { addMaterial(it, listOf(subjectName, topicName)) }
                    }
                    folders.add("$subjectName/$topicName")
                }
            }
        } else {
            walkFolder("-1", listOf(courseName), 0)
        }

        // Do not fetch the folder tree a second time for non-folder-wise courses.
        // The subject/topic API path above is the source for those courses.

        val all = items.values.toList()
        val parsed = ParsedCourse(
            courseName = courseName, rawUrl = rawUrl, items = all, tokenPool = tokenPool,
            folderCount = folders.size, videoCount = all.count { !it.isPdf },
            pdfCount = all.count { it.isPdf }, fetchedAtMs = System.currentTimeMillis()
        )
        courseCache[rawUrl] = parsed
        parsed
    }
}
