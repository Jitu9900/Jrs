package com.jrs.courseapp

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class MainActivity : AppCompatActivity() {
    private val courses = mutableListOf<CourseRepoFile>()
    private val metaMap = ConcurrentHashMap<String, ParsedCourse>()
    private var searchQuery = ""
    private var preloadLoaded = 0
    private var preloadTotal = 0
    private var preloadJob: Job? = null

    private lateinit var list: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var preloadText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var resumeContainer: LinearLayout
    private lateinit var rootFrame: FrameLayout
    private lateinit var scrollView: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.statusBarColor = Ui.surface
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = true

        buildUi()
        showSplashOverlay()

        // Immediately display cached courses if available (stale-while-revalidate)
        val cached = CourseCache.getCachedCatalog(this)
        if (!cached.isNullOrEmpty()) {
            courses.clear()
            courses.addAll(cached)
            cached.forEach { c ->
                CourseCache.getCachedCourse(this, c.name.removeSuffix(".txt"), c.downloadUrl)?.let {
                    metaMap[c.downloadUrl] = it
                }
            }
            renderCourses()
        }
        fetchCourses(force = false)
    }

    override fun onResume() {
        super.onResume()
        renderResumeCard()
    }

    private fun buildUi() {
        rootFrame = FrameLayout(this)
        val root = Ui.page(this)

        // Clean top branding bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Ui.surface)
            setPadding(Ui.dp(this@MainActivity, 18f), Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 18f), Ui.dp(this@MainActivity, 14f))
        }
        val logo = Ui.LogoView(this, inverted = false, animateOnAttach = false).apply {
            val sz = Ui.dp(this@MainActivity, 36f)
            layoutParams = LinearLayout.LayoutParams(sz, sz)
        }
        topBar.addView(logo)
        val brandCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 12f), 0, Ui.dp(this@MainActivity, 8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        brandCol.addView(Ui.label(this, "JRS Mantra", 19f, Ui.ink, bold = true))
        brandCol.addView(Ui.label(this, "Course library", 12f, Ui.muted))
        topBar.addView(brandCol)

        val syncBtn = Ui.action(this, "Sync", Ui.blue) { fetchCourses(force = true) }
        topBar.addView(syncBtn)
        root.addView(topBar)
        root.addView(Ui.divider(this))

        // Scrollable Body
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 24f))
        }

        // Search box
        val searchBox = EditText(this).apply {
            hint = "Search courses or topics"
            textSize = 14f
            setTextColor(Ui.ink)
            setHintTextColor(Ui.muted)
            isSingleLine = true
            background = Ui.rounded(this@MainActivity, Ui.surface, 12f, Ui.line, 1f)
            setPadding(Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 11f), Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 11f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString().orEmpty()
                    renderCourses()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        body.addView(searchBox)
        body.addView(Ui.space(this, 14))

        // Continue learning card container
        resumeContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(resumeContainer)

        // Section heading + status
        val headingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headingRow.addView(
            Ui.label(this, "Available courses", 17f, Ui.ink, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        preloadText = Ui.label(this, "", 11.5f, Ui.blue)
        headingRow.addView(preloadText)
        body.addView(headingRow)

        statusText = Ui.label(this, "Loading courses…", 12.5f, Ui.muted).apply {
            setPadding(0, Ui.dp(this@MainActivity, 4f), 0, Ui.dp(this@MainActivity, 8f))
        }
        body.addView(statusText)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Ui.dp(this@MainActivity, 3f)
            ).apply { bottomMargin = Ui.dp(this@MainActivity, 10f) }
        }
        body.addView(progress)

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(list)

        scrollView = Ui.scroll(this, body)
        root.addView(scrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // Clean bottom navigation bar
        root.addView(Ui.divider(this))
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.surface)
            setPadding(Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 8f), Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 10f))
        }
        bottom.addView(
            Ui.action(this, "Courses", Ui.blue) { scrollView.smoothScrollTo(0, 0) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        bottom.addView(Ui.hSpace(this, 10))
        bottom.addView(
            Ui.outlinedAction(this, "Offline Downloads", Ui.green, Ui.line) {
                startActivity(Intent(this@MainActivity, DownloadsActivity::class.java))
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        root.addView(bottom)

        rootFrame.addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(rootFrame)
    }

    private fun showSplashOverlay() {
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.cinema)
            isClickable = true
            isFocusable = true
        }
        val logo = Ui.LogoView(this, inverted = true, animateOnAttach = true).apply {
            val sz = Ui.dp(this@MainActivity, 76f)
            layoutParams = LinearLayout.LayoutParams(sz, sz)
        }
        overlay.addView(logo)
        overlay.addView(Ui.space(this, 18))
        overlay.addView(TextView(this).apply {
            text = "JRS Mantra"
            textSize = 28f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        overlay.addView(Ui.space(this, 6))
        overlay.addView(TextView(this).apply {
            text = "Courses  •  Lectures  •  Offline Study"
            textSize = 13f
            setTextColor(0xFF94A3B8.toInt())
            gravity = Gravity.CENTER
        })

        rootFrame.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val dismiss = {
            if (overlay.parent != null) {
                overlay.animate()
                    .alpha(0f)
                    .setDuration(260)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction { rootFrame.removeView(overlay) }
                    .start()
            }
        }
        overlay.setOnClickListener { dismiss() }
        lifecycleScope.launch {
            delay(1050)
            dismiss()
        }
    }

    private fun renderResumeCard() {
        resumeContainer.removeAllViews()
        val entry = CourseCache.getLastResume(this) ?: return
        val card = Ui.card(this, 14).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
        }
        Ui.applyPressAnim(card)
        card.addView(
            Ui.iconBox(
                this,
                if (entry.isPdf) "▤" else "▶",
                if (entry.isPdf) Ui.plumSoft else Ui.blueSoft,
                if (entry.isPdf) Ui.plum else Ui.blue,
                40f
            )
        )
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 12f), 0, Ui.dp(this@MainActivity, 8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(Ui.label(this, "Continue learning", 11f, if (entry.isPdf) Ui.plum else Ui.blue, bold = true))
        col.addView(Ui.label(this, entry.title, 13.5f, Ui.ink, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val detail = if (entry.isPdf) {
            "Page ${entry.pageIndex + 1}" + if (entry.numPages > 0) " of ${entry.numPages}" else ""
        } else {
            AppConfig.formatDuration(entry.positionMs) +
                if (entry.durationMs > 0L) " / ${AppConfig.formatDuration(entry.durationMs)}" else ""
        }
        col.addView(Ui.label(this, detail, 11.5f, Ui.muted))
        card.addView(col)
        card.addView(Ui.label(this, "›", 24f, Ui.muted, bold = true))
        card.setOnClickListener {
            if (entry.isPdf) {
                val intent = Intent(this, PdfActivity::class.java).putExtra("title", entry.title)
                if (entry.urlOrPath.startsWith("http")) {
                    intent.putExtra("url", entry.urlOrPath).putExtra("token", entry.token)
                } else {
                    intent.putExtra("localPath", entry.urlOrPath)
                }
                startActivity(intent)
            } else {
                startActivity(
                    Intent(this, PlayerActivity::class.java)
                        .putExtra("title", entry.title)
                        .putExtra("url", entry.urlOrPath)
                        .putExtra("token", entry.token)
                )
            }
        }
        resumeContainer.addView(card)
        resumeContainer.addView(Ui.space(this, 16))
    }

    private fun fetchCourses(force: Boolean) {
        progress.visibility = View.VISIBLE
        if (courses.isEmpty()) statusText.text = "Loading your course library…"

        lifecycleScope.launch {
            try {
                val found = CourseCache.fetchCatalog(this@MainActivity, force = force)
                courses.clear()
                courses.addAll(found)
                progress.visibility = View.GONE
                renderCourses()
                startBackgroundPreload(found)
            } catch (e: Exception) {
                progress.visibility = View.GONE
                statusText.text = if (courses.isNotEmpty()) {
                    "Showing cached library • ${e.message ?: "Offline"}"
                } else {
                    "Unable to load courses. ${e.message ?: "Please check internet and tap Sync."}"
                }
            }
        }
    }

    private fun startBackgroundPreload(listOfCourses: List<CourseRepoFile>) {
        preloadJob?.cancel()
        preloadJob = lifecycleScope.launch {
            CourseCache.preloadCourses(
                context = this@MainActivity,
                courses = listOfCourses,
                onCourseLoaded = { url, parsed ->
                    metaMap[url] = parsed
                    runOnUiThread { renderCourses() }
                },
                onProgress = { loaded, total ->
                    preloadLoaded = loaded
                    preloadTotal = total
                    runOnUiThread {
                        preloadText.text = if (total > 0 && loaded < total) {
                            "Preparing ($loaded/$total)"
                        } else {
                            ""
                        }
                    }
                }
            )
        }
    }

    private fun renderCourses() {
        list.removeAllViews()
        val q = searchQuery.trim().lowercase()
        val filtered = if (q.isEmpty()) courses else courses.filter { course ->
            val nameMatch = AppConfig.displayCourseTitle(course.name).lowercase().contains(q)
            if (nameMatch) return@filter true
            val meta = metaMap[course.downloadUrl] ?: return@filter false
            meta.items.any {
                it.title.lowercase().contains(q) || it.subject.lowercase().contains(q)
            }
        }

        val totalVideos = metaMap.values.sumOf { it.videoCount }
        val totalPdfs = metaMap.values.sumOf { it.pdfCount }
        statusText.text = buildString {
            append("${filtered.size} courses")
            if (totalVideos > 0 || totalPdfs > 0) {
                append("  •  $totalVideos videos  •  $totalPdfs PDFs")
            }
        }

        if (filtered.isEmpty()) {
            list.addView(
                Ui.card(this, 20).apply {
                    addView(
                        Ui.label(
                            this@MainActivity,
                            if (q.isNotEmpty()) "No courses match \"$searchQuery\"" else "No courses available right now.",
                            14f,
                            Ui.muted
                        )
                    )
                }
            )
            return
        }

        filtered.forEachIndexed { index, course ->
            val card = Ui.card(this, 15).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
            }
            Ui.applyPressAnim(card)
            card.addView(Ui.iconBox(this, "▤", Ui.blueSoft, Ui.blue, 44f))

            val labels = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(this@MainActivity, 14f), 0, Ui.dp(this@MainActivity, 8f), 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            labels.addView(Ui.label(this, AppConfig.displayCourseTitle(course.name), 15.5f, Ui.ink, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            val meta = metaMap[course.downloadUrl]
            val sub = if (meta != null) {
                "${meta.folderCount} folders  •  ${meta.videoCount} videos  •  ${meta.pdfCount} PDFs"
            } else {
                "Subjects  •  Units  •  Lessons"
            }
            labels.addView(Ui.label(this, sub, 12f, Ui.muted).apply {
                setPadding(0, Ui.dp(this@MainActivity, 2f), 0, 0)
            })
            card.addView(labels)
            card.addView(Ui.label(this, "›", 24f, Ui.blue, bold = true))

            card.setOnClickListener {
                startActivity(
                    Intent(this, CourseDetailActivity::class.java)
                        .putExtra("courseName", course.name.removeSuffix(".txt"))
                        .putExtra("rawUrl", course.downloadUrl)
                )
            }
            list.addView(card)
            if (q.isEmpty() && preloadLoaded <= 1) {
                Ui.animateCardIn(card, index)
            }
            if (index < filtered.lastIndex) list.addView(Ui.space(this, 10))
        }
    }
}
