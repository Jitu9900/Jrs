package com.jrs.courseapp

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.io.File

class CourseDetailActivity : AppCompatActivity() {
    private var tokenPool = TokenPool()
    private val items = mutableListOf<MediaItem>()
    private lateinit var content: LinearLayout
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var filterRow: LinearLayout

    private var courseName = ""
    private var rawUrl = ""
    private var currentPath = emptyList<String>()
    private var searchQuery = ""
    private var typeFilter = "all"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.applyTheme(this)

        courseName = intent.getStringExtra("courseName") ?: "Course"
        rawUrl = intent.getStringExtra("rawUrl").orEmpty()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentPath.isNotEmpty()) {
                    renderFolder(currentPath.dropLast(1))
                } else {
                    finish()
                }
            }
        })

        buildUi()
        loadCourse(force = false)
    }

    override fun onResume() {
        super.onResume()
        if (items.isNotEmpty()) renderFolder(currentPath)
    }

    private fun buildUi() {
        val root = Ui.page(this)
        val dlBtn = Ui.outlinedAction(this, "Downloads", Ui.green, Ui.line) {
            startActivity(Intent(this, DownloadsActivity::class.java))
        }
        root.addView(
            Ui.header(
                this,
                AppConfig.displayCourseTitle(courseName),
                "Folders  •  Video lectures  •  PDF notes",
                back = {
                    if (currentPath.isNotEmpty()) renderFolder(currentPath.dropLast(1))
                    else finish()
                },
                trailing = dlBtn
            )
        )

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Ui.dp(this@CourseDetailActivity, 16f),
                Ui.dp(this@CourseDetailActivity, 14f),
                Ui.dp(this@CourseDetailActivity, 16f),
                Ui.dp(this@CourseDetailActivity, 28f)
            )
        }

        val searchInput = EditText(this).apply {
            hint = "Filter folders or lessons…"
            textSize = 14f
            isSingleLine = true
            setTextColor(Ui.ink)
            setHintTextColor(Ui.muted)
            background = Ui.rounded(this@CourseDetailActivity, Ui.surface, 12f, Ui.line, 1f)
            setPadding(
                Ui.dp(this@CourseDetailActivity, 14f),
                Ui.dp(this@CourseDetailActivity, 10f),
                Ui.dp(this@CourseDetailActivity, 14f),
                Ui.dp(this@CourseDetailActivity, 10f)
            )
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString().orEmpty()
                    if (items.isNotEmpty()) renderFolder(currentPath)
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        body.addView(searchInput)
        body.addView(Ui.space(this, 10))

        filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        body.addView(filterRow)
        renderFilterTabs()

        status = Ui.label(this, "Loading course content…", 12.5f, Ui.muted).apply {
            setPadding(0, Ui.dp(this@CourseDetailActivity, 10f), 0, Ui.dp(this@CourseDetailActivity, 8f))
        }
        body.addView(status)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Ui.dp(this@CourseDetailActivity, 3f)
            ).apply { bottomMargin = Ui.dp(this@CourseDetailActivity, 8f) }
        }
        Ui.tintProgressBar(progress, Ui.blue, Ui.line)
        body.addView(progress)

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(content)

        root.addView(Ui.scroll(this, body), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun renderFilterTabs() {
        filterRow.removeAllViews()
        listOf("all" to "All", "video" to "Videos", "pdf" to "PDFs").forEach { (id, label) ->
            val selected = typeFilter == id
            val tab = TextView(this).apply {
                text = label
                textSize = 12.5f
                gravity = Gravity.CENTER
                setTextColor(if (selected) 0xFFFFFFFF.toInt() else Ui.inkSecondary)
                background = Ui.rounded(
                    this@CourseDetailActivity,
                    if (selected) Ui.blue else Ui.surface,
                    10f,
                    if (selected) 0 else Ui.line,
                    1f
                )
                setPadding(
                    Ui.dp(this@CourseDetailActivity, 14f),
                    Ui.dp(this@CourseDetailActivity, 7f),
                    Ui.dp(this@CourseDetailActivity, 14f),
                    Ui.dp(this@CourseDetailActivity, 7f)
                )
                setOnClickListener {
                    typeFilter = id
                    renderFilterTabs()
                    if (items.isNotEmpty()) renderFolder(currentPath)
                }
            }
            Ui.applyPressAnim(tab)
            filterRow.addView(tab)
            filterRow.addView(Ui.hSpace(this, 8))
        }
    }

    private fun loadCourse(force: Boolean) {
        val cached = CourseCache.getCachedCourse(this, courseName, rawUrl)
        if (cached != null && !force) {
            items.clear()
            items.addAll(cached.items)
            tokenPool = cached.tokenPool
            progress.visibility = View.GONE
            renderFolder(currentPath)
            if (CourseCache.isCourseFresh(cached)) return
        }

        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val parsed = CourseCache.fetchCourseMetadata(this@CourseDetailActivity, courseName, rawUrl, force)
                items.clear()
                items.addAll(parsed.items)
                tokenPool = parsed.tokenPool
                progress.visibility = View.GONE
                renderFolder(currentPath)
            } catch (e: Exception) {
                progress.visibility = View.GONE
                if (items.isEmpty()) {
                    status.text = "Unable to load this course. ${e.message ?: "Please try again."}"
                }
            }
        }
    }

    private fun groupsAt(path: List<String>): List<LectureGroup> {
        val here = items.filter { it.folderPath == path }
        val grouped = linkedMapOf<String, MutableList<MediaItem>>()
        here.forEach { item ->
            val key = AppConfig.normalize(item.title)
            grouped.getOrPut(key) { mutableListOf() }.add(item)
        }
        return grouped.map { (key, values) ->
            val video = values.firstOrNull { !it.isPdf }
            val pdf = values.firstOrNull { it.isPdf }
            val base = video ?: pdf!!
            LectureGroup(key, video?.title ?: base.title, video, pdf, base.unit, base.subject, base.lectureNo)
        }.sortedWith(compareBy({ if (it.lectureNo == 999) Int.MAX_VALUE else it.lectureNo }, { it.title.lowercase() }))
    }

    private fun findSavedFile(item: MediaItem): File? {
        val dir = CourseCache.downloadsDir(this)
        val exact = File(dir, item.fileName)
        if (exact.exists() && exact.length() > 0L) return exact
        return null
    }

    private fun renderFolder(path: List<String>) {
        currentPath = path
        content.removeAllViews()
        val q = searchQuery.trim().lowercase()

        if (path.isNotEmpty()) {
            content.addView(Ui.outlinedAction(this, "‹  Parent folder", Ui.blue, Ui.line) {
                renderFolder(path.dropLast(1))
            })
            content.addView(Ui.space(this, 10))
        }

        val childFolders = items.mapNotNull { item ->
            if (item.folderPath.size > path.size && item.folderPath.take(path.size) == path) {
                item.folderPath[path.size]
            } else null
        }.distinct()
            .filter { q.isEmpty() || it.lowercase().contains(q) }
            .sortedBy { it.lowercase() }

        val lessons = groupsAt(path).filter { lesson ->
            val matchesQuery = q.isEmpty() || lesson.title.lowercase().contains(q)
            val matchesType = when (typeFilter) {
                "video" -> lesson.video != null
                "pdf" -> lesson.pdf != null
                else -> true
            }
            matchesQuery && matchesType
        }

        status.text = (if (path.isEmpty()) "Course root" else path.joinToString("  ›  ")) +
            "  •  ${childFolders.size} folders  •  ${lessons.size} lessons"

        childFolders.forEachIndexed { idx, folder ->
            val (bgAccent, fgAccent) = Ui.subjectAccent(idx)
            val count = items.count { it.folderPath.size > path.size && it.folderPath.take(path.size + 1) == path + folder }
            val vids = items.count { !it.isPdf && it.folderPath.size > path.size && it.folderPath.take(path.size + 1) == path + folder }
            val pdfs = items.count { it.isPdf && it.folderPath.size > path.size && it.folderPath.take(path.size + 1) == path + folder }
            val card = Ui.card(this, 14).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
            }
            Ui.applyPressAnim(card)
            card.addView(Ui.iconBox(this, "▰", bgAccent, fgAccent, 42f))
            val labels = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(this@CourseDetailActivity, 12f), 0, Ui.dp(this@CourseDetailActivity, 8f), 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            labels.addView(Ui.label(this, folder, 15f, Ui.ink, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            labels.addView(Ui.label(this, "$count files  •  $vids videos  •  $pdfs PDFs", 11.5f, Ui.muted))
            card.addView(labels)
            card.addView(Ui.label(this, "›", 24f, fgAccent, bold = true))
            card.setOnClickListener {
                searchQuery = ""
                renderFolder(path + folder)
            }
            content.addView(card)
            content.addView(Ui.space(this, 9))
        }

        lessons.forEach { lesson ->
            val video = if (typeFilter == "pdf") null else lesson.video
            val pdf = if (typeFilter == "video") null else lesson.pdf

            val card = Ui.card(this, 14)
            card.addView(Ui.label(this, lesson.title, 14.5f, Ui.ink, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            val metaParts = buildList {
                if (video != null) {
                    val saved = findSavedFile(video)
                    add(if (saved != null) "Video saved (${AppConfig.formatBytes(saved.length())})" else "Video lecture")
                }
                if (pdf != null) {
                    val saved = findSavedFile(pdf)
                    add(if (saved != null) "PDF saved (${AppConfig.formatBytes(saved.length())})" else "PDF notes")
                }
            }
            card.addView(Ui.label(this, metaParts.joinToString("  •  "), 11.5f, Ui.muted).apply {
                setPadding(0, Ui.dp(this@CourseDetailActivity, 3f), 0, Ui.dp(this@CourseDetailActivity, 10f))
            })

            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            video?.let { v ->
                val saved = findSavedFile(v)
                actionRow.addView(Ui.action(this, if (saved != null) "Play Offline" else "Watch", Ui.blue) {
                    if (saved != null) {
                        startActivity(
                            Intent(this, PlayerActivity::class.java)
                                .putExtra("title", v.title)
                                .putExtra("url", "file://${saved.absolutePath}")
                        )
                    } else {
                        openVideo(v)
                    }
                })
                actionRow.addView(Ui.hSpace(this, 8))
                if (saved == null) {
                    actionRow.addView(Ui.outlinedAction(this, "Save", Ui.green, Ui.line) { download(v) })
                    actionRow.addView(Ui.hSpace(this, 8))
                }
            }

            pdf?.let { p ->
                val saved = findSavedFile(p)
                actionRow.addView(Ui.action(this, "View PDF", Ui.plum) {
                    if (saved != null) {
                        startActivity(
                            Intent(this, PdfActivity::class.java)
                                .putExtra("title", p.title)
                                .putExtra("localPath", saved.absolutePath)
                        )
                    } else {
                        openPdf(p)
                    }
                })
                if (saved == null && video == null) {
                    actionRow.addView(Ui.hSpace(this, 8))
                    actionRow.addView(Ui.outlinedAction(this, "Save", Ui.green, Ui.line) { download(p) })
                }
            }

            card.addView(actionRow)
            content.addView(card)
            content.addView(Ui.space(this, 9))
        }

        if (childFolders.isEmpty() && lessons.isEmpty()) {
            content.addView(
                Ui.card(this, 18).apply {
                    addView(
                        Ui.label(
                            this@CourseDetailActivity,
                            if (q.isNotEmpty()) "No matching folders or lessons." else "This folder is empty.",
                            14f,
                            Ui.muted
                        )
                    )
                }
            )
        }
    }

    private fun openVideo(item: MediaItem) {
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra("title", item.title)
                .putExtra("url", item.url)
                .putExtra("token", tokenPool.tokenFor(item.url).orEmpty())
        )
    }

    private fun openPdf(item: MediaItem) {
        startActivity(
            Intent(this, PdfActivity::class.java)
                .putExtra("title", item.title)
                .putExtra("url", item.url)
                .putExtra("token", tokenPool.tokenFor(item.url).orEmpty())
        )
    }

    private fun download(item: MediaItem) {
        val token = tokenPool.tokenFor(item.url).orEmpty()
        startActivity(
            Intent(this, DownloadsActivity::class.java)
                .putExtra("downloadUrl", item.url)
                .putExtra("downloadToken", token)
                .putExtra("downloadTitle", item.title)
                .putExtra("downloadFileName", item.fileName)
                .putExtra("downloadIsPdf", item.isPdf)
        )
    }
}
