package com.jrs.courseapp

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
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
    private var splashShown = false

    private lateinit var list: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var preloadText: TextView
    private lateinit var heroStatsText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var resumeContainer: LinearLayout
    private lateinit var downloadsNavBtn: TextView
    private lateinit var rootFrame: FrameLayout
    private lateinit var scrollView: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.applyTheme(this)
        splashShown = savedInstanceState?.getBoolean("splash_done", false) ?: false

        buildUi()
        if (!splashShown) {
            splashShown = true
            showSplashOverlay()
        }

        // Observe active download count in bottom navigation
        WorkManager.getInstance(this)
            .getWorkInfosByTagLiveData("jrs_download")
            .observe(this) { infos ->
                val active = infos?.count {
                    it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
                } ?: 0
                downloadsNavBtn.text = if (active > 0) "Downloads ($active)" else "Downloads"
            }

        // Immediately display cached courses (stale-while-revalidate)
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("splash_done", splashShown)
    }

    override fun onResume() {
        super.onResume()
        renderResumeCard()
        updateHeroStats()
    }

    private fun toggleTheme() {
        CourseCache.setDarkMode(this, !Ui.isDark)
        recreate()
    }

    private fun buildUi() {
        rootFrame = FrameLayout(this)
        val root = Ui.page(this)

        // Clean Top Bar with Brand + Light/Dark Mode Toggle + Sync
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(if (Ui.isDark) Ui.bg else Ui.surface)
            setPadding(
                Ui.dp(this@MainActivity, 16f),
                Ui.dp(this@MainActivity, 12f),
                Ui.dp(this@MainActivity, 16f),
                Ui.dp(this@MainActivity, 12f)
            )
        }
        val logo = Ui.LogoView(this, inverted = Ui.isDark, animateOnAttach = false).apply {
            val sz = Ui.dp(this@MainActivity, 36f)
            layoutParams = LinearLayout.LayoutParams(sz, sz)
        }
        topBar.addView(logo)

        val brandCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 10f), 0, Ui.dp(this@MainActivity, 8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        brandCol.addView(Ui.label(this, "JRS Mantra", 18.5f, Ui.ink, bold = true))
        brandCol.addView(Ui.label(this, "Learning library", 11.5f, Ui.muted))
        topBar.addView(brandCol)

        // Light / Dark Mode Switch Button right on Home header!
        val modeBtn = Ui.outlinedAction(
            this,
            if (Ui.isDark) "☀ Light" else "☾ Dark",
            Ui.ink,
            Ui.line
        ) { toggleTheme() }
        topBar.addView(modeBtn)
        topBar.addView(Ui.hSpace(this, 8))

        val syncBtn = Ui.action(this, "Sync", Ui.blue) { fetchCourses(force = true) }
        topBar.addView(syncBtn)
        root.addView(topBar)
        root.addView(Ui.divider(this))

        // Scrollable Body
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Ui.dp(this@MainActivity, 16f),
                Ui.dp(this@MainActivity, 16f),
                Ui.dp(this@MainActivity, 16f),
                Ui.dp(this@MainActivity, 24f)
            )
        }

        // Modern Gradient Hero Banner Card
        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.gradientRounded(
                this@MainActivity,
                if (Ui.isDark) 0xFF1E3A8A.toInt() else 0xFF1D4ED8.toInt(),
                if (Ui.isDark) 0xFF312E81.toInt() else 0xFF4F46E5.toInt(),
                18f,
                GradientDrawable.Orientation.TL_BR
            )
            setPadding(
                Ui.dp(this@MainActivity, 18f),
                Ui.dp(this@MainActivity, 18f),
                Ui.dp(this@MainActivity, 18f),
                Ui.dp(this@MainActivity, 18f)
            )
            elevation = Ui.dpF(this@MainActivity, 4f)
        }
        heroCard.addView(TextView(this).apply {
            text = "My Courses"
            textSize = 23f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        heroCard.addView(Ui.space(this, 4))
        heroStatsText = TextView(this).apply {
            text = "Subjects  •  Video lectures  •  PDF notes"
            textSize = 12.5f
            setTextColor(0xFFE0E7FF.toInt())
        }
        heroCard.addView(heroStatsText)
        heroCard.addView(Ui.space(this, 14))

        // Embedded crisp Search input inside Hero
        val searchBox = EditText(this).apply {
            hint = "Search courses or topics…"
            textSize = 14f
            setTextColor(0xFF0F172A.toInt())
            setHintTextColor(0xFF64748B.toInt())
            isSingleLine = true
            background = Ui.rounded(this@MainActivity, Color.WHITE, 12f)
            setPadding(
                Ui.dp(this@MainActivity, 14f),
                Ui.dp(this@MainActivity, 11f),
                Ui.dp(this@MainActivity, 14f),
                Ui.dp(this@MainActivity, 11f)
            )
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString().orEmpty()
                    renderCourses()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        heroCard.addView(searchBox)
        body.addView(heroCard)
        body.addView(Ui.space(this, 18))

        // Continue learning card container
        resumeContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(resumeContainer)

        // Section heading + preload progress
        val headingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headingRow.addView(
            Ui.label(this, "Available courses", 17f, Ui.ink, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        preloadText = Ui.label(this, "", 11.5f, Ui.blue, bold = true)
        headingRow.addView(preloadText)
        body.addView(headingRow)

        statusText = Ui.label(this, "Loading courses…", 12.5f, Ui.muted).apply {
            setPadding(0, Ui.dp(this@MainActivity, 3f), 0, Ui.dp(this@MainActivity, 10f))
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
        Ui.tintProgressBar(progress, Ui.blue, Ui.line)
        body.addView(progress)

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(list)

        scrollView = Ui.scroll(this, body)
        root.addView(scrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // Modern Bottom Navigation Bar
        root.addView(Ui.divider(this))
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.surface)
            setPadding(
                Ui.dp(this@MainActivity, 14f),
                Ui.dp(this@MainActivity, 10f),
                Ui.dp(this@MainActivity, 14f),
                Ui.dp(this@MainActivity, 12f)
            )
        }
        bottom.addView(
            Ui.action(this, "Courses", Ui.blue) { scrollView.smoothScrollTo(0, 0) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        bottom.addView(Ui.hSpace(this, 10))
        downloadsNavBtn = Ui.outlinedAction(this, "Downloads", Ui.green, Ui.line) {
            startActivity(Intent(this@MainActivity, DownloadsActivity::class.java))
        }
        bottom.addView(
            downloadsNavBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        root.addView(bottom)

        rootFrame.addView(
            root,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        setContentView(rootFrame)
    }

    private fun updateHeroStats() {
        val totalVids = metaMap.values.sumOf { it.videoCount }
        val totalPdfs = metaMap.values.sumOf { it.pdfCount }
        val offlineBytes = CourseCache.downloadsDir(this).listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".new") }
            ?.sumOf { it.length() } ?: 0L
        heroStatsText.text = buildString {
            append("${courses.size} courses")
            if (totalVids > 0 || totalPdfs > 0) append("  •  $totalVids videos  •  $totalPdfs PDFs")
            if (offlineBytes > 0L) append("  •  ${AppConfig.formatBytes(offlineBytes)} saved")
        }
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
            text = "Fast courses  •  Smooth lectures  •  Offline study"
            textSize = 13f
            setTextColor(0xFF94A3B8.toInt())
            gravity = Gravity.CENTER
        })

        rootFrame.addView(
            overlay,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        val dismiss = {
            if (overlay.parent != null) {
                overlay.animate()
                    .alpha(0f)
                    .setDuration(240)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction { rootFrame.removeView(overlay) }
                    .start()
            }
        }
        overlay.setOnClickListener { dismiss() }
        lifecycleScope.launch {
            delay(950)
            dismiss()
        }
    }

    private fun renderResumeCard() {
        resumeContainer.removeAllViews()
        val entry = CourseCache.getLastResume(this) ?: return
        val card = Ui.card(this, 14).apply {
            isClickable = true
            isFocusable = true
        }
        Ui.applyPressAnim(card)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(
            Ui.iconBox(
                this,
                if (entry.isPdf) "▤" else "▶",
                if (entry.isPdf) Ui.plumSoft else Ui.blueSoft,
                if (entry.isPdf) Ui.plum else Ui.blue,
                42f
            )
        )
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 12f), 0, Ui.dp(this@MainActivity, 8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(Ui.label(this, "Continue learning", 11f, if (entry.isPdf) Ui.plum else Ui.blue, bold = true))
        col.addView(Ui.label(this, entry.title, 14f, Ui.ink, bold = true).apply {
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
        row.addView(col)
        row.addView(Ui.label(this, "›", 24f, Ui.muted, bold = true))
        card.addView(row)

        val pct = if (entry.isPdf) {
            if (entry.numPages > 0) (((entry.pageIndex + 1) * 100) / entry.numPages) else 0
        } else {
            if (entry.durationMs > 0L) ((entry.positionMs * 100L) / entry.durationMs).toInt() else 0
        }.coerceIn(0, 100)

        if (pct > 0) {
            val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = pct
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    Ui.dp(this@MainActivity, 4f)
                ).apply { topMargin = Ui.dp(this@MainActivity, 10f) }
            }
            Ui.tintProgressBar(pb, if (entry.isPdf) Ui.plum else Ui.blue, Ui.line)
            card.addView(pb)
        }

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
        resumeContainer.addView(Ui.space(this, 18))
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
                EventLogger.log(this@MainActivity, "catalog_ui_error", "Course sync failed", e)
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
        updateHeroStats()

        val q = searchQuery.trim().lowercase()
        val filtered = if (q.isEmpty()) courses else courses.filter { course ->
            val nameMatch = AppConfig.displayCourseTitle(course.name).lowercase().contains(q)
            if (nameMatch) return@filter true
            val meta = metaMap[course.downloadUrl] ?: return@filter false
            meta.items.any {
                it.title.lowercase().contains(q) || it.subject.lowercase().contains(q)
            }
        }

        statusText.text = if (q.isEmpty()) {
            "${filtered.size} courses ready"
        } else {
            "${filtered.size} matching \"$searchQuery\""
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
            val (badgeBg, badgeFg) = Ui.subjectAccent(index)
            val card = Ui.card(this, 14).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
            }
            Ui.applyPressAnim(card)
            card.addView(Ui.iconBox(this, "▤", badgeBg, badgeFg, 46f))

            val labels = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(this@MainActivity, 14f), 0, Ui.dp(this@MainActivity, 8f), 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            labels.addView(
                Ui.label(this, AppConfig.displayCourseTitle(course.name), 15.5f, Ui.ink, bold = true).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            val meta = metaMap[course.downloadUrl]
            val sub = if (meta != null) {
                "${meta.folderCount} folders  •  ${meta.videoCount} videos  •  ${meta.pdfCount} PDFs"
            } else {
                "Subjects  •  Units  •  Lessons"
            }
            labels.addView(
                Ui.label(this, sub, 12f, Ui.muted).apply {
                    setPadding(0, Ui.dp(this@MainActivity, 2f), 0, 0)
                }
            )
            card.addView(labels)
            card.addView(Ui.label(this, "›", 24f, badgeFg, bold = true))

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
