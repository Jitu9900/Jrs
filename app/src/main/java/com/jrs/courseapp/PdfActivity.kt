package com.jrs.courseapp

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

class PdfActivity : AppCompatActivity() {
    private lateinit var zoomFrame: ZoomableFrameLayout
    private lateinit var recyclerView: RecyclerView
    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var floatingBar: LinearLayout
    private lateinit var floatingPagePill: TextView
    private lateinit var progress: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var pageCounter: TextView
    private lateinit var zoomLabel: TextView
    private lateinit var errorBox: LinearLayout
    private lateinit var errorText: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var barVisible = true
    private var renderer: PdfRenderer? = null
    private var fileDescriptor: ParcelFileDescriptor? = null
    private val renderLock = Any()
    private lateinit var bitmapCache: LruCache<Int, Bitmap>

    private var docTitle = "PDF Document"
    private var docKey = ""
    private var token = ""
    private var pageCount = 0
    private var currentPage = 0
    private var zoomScale = 1.0f

    private val autoHideBar = Runnable {
        setBarVisible(false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveBars()

        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = (maxKb / 7).coerceAtLeast(10 * 1024)
        bitmapCache = object : LruCache<Int, Bitmap>(cacheKb) {
            override fun sizeOf(key: Int, bitmap: Bitmap): Int = bitmap.byteCount / 1024
        }

        docTitle = intent.getStringExtra("title") ?: "PDF Document"
        val local = intent.getStringExtra("localPath")
        val url = intent.getStringExtra("url")
        token = intent.getStringExtra("token").orEmpty()
        docKey = local ?: url.orEmpty()

        currentPage = savedInstanceState?.getInt("page") ?: CourseCache.getPdfPage(this, docKey)
        zoomScale = (savedInstanceState?.getFloat("zoom") ?: CourseCache.getPdfZoom(this, docKey)).coerceIn(1.0f, 3.5f)

        buildUi()
        loadDocument(local, url)
    }

    private fun applyImmersiveBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("page", currentPage)
        outState.putFloat("zoom", zoomScale)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyImmersiveBars()
        val target = currentPage
        bitmapCache.evictAll()
        recyclerView.adapter?.notifyDataSetChanged()
        recyclerView.post { layoutManager.scrollToPositionWithOffset(target, 0) }
    }

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF0B1120.toInt()) }

        // Edge-to-edge zoomable PDF stage (REAL smooth zoom 1.0x - 3.5x with pinch, pan, double-tap, and single-tap bar toggle!)
        zoomFrame = ZoomableFrameLayout(
            context = this,
            onSingleTap = { setBarVisible(!barVisible) },
            onScaleChanged = { newScale ->
                zoomScale = newScale
                zoomLabel.text = "${(newScale * 100).toInt()}%"
                persistReadingState()
            }
        )

        layoutManager = LinearLayoutManager(this)
        recyclerView = RecyclerView(this).apply {
            layoutManager = this@PdfActivity.layoutManager
            setBackgroundColor(0xFF0F172A.toInt())
            setItemViewCacheSize(4)
            clipToPadding = false
            setPadding(0, Ui.dp(this@PdfActivity, 10f), 0, Ui.dp(this@PdfActivity, 28f))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val pos = this@PdfActivity.layoutManager.findFirstVisibleItemPosition()
                    if (pos >= 0 && pos != currentPage) {
                        currentPage = pos
                        updatePageLabels()
                        persistReadingState()
                    }
                }
            })
        }
        zoomFrame.addView(recyclerView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(zoomFrame, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Floating top toolbar overlay — hides automatically and toggles on ANY tap!
        floatingBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xEE0B1120.toInt(), 0xCC0B1120.toInt(), 0x000B1120)
            )
            setPadding(Ui.dp(this@PdfActivity, 12f), Ui.dp(this@PdfActivity, 16f), Ui.dp(this@PdfActivity, 12f), Ui.dp(this@PdfActivity, 18f))
        }

        val backBtn = makeToolbarBtn("‹") { finish() }.apply { textSize = 24f }
        floatingBar.addView(backBtn)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@PdfActivity, 10f), 0, Ui.dp(this@PdfActivity, 8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = docTitle
            textSize = 13.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        pageCounter = TextView(this).apply {
            text = "Loading…"
            textSize = 11f
            setTextColor(0xFFCBD5E1.toInt())
            setOnClickListener {
                handler.removeCallbacks(autoHideBar)
                showJumpDialog()
            }
        }
        titleCol.addView(pageCounter)
        floatingBar.addView(titleCol)

        floatingBar.addView(makeToolbarBtn("−") {
            zoomFrame.animateToScale((zoomScale - 0.4f).coerceIn(1.0f, 3.5f))
            scheduleAutoHide()
        })
        zoomLabel = TextView(this).apply {
            text = "${(zoomScale * 100).toInt()}%"
            textSize = 11.5f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(Ui.dp(this@PdfActivity, 6f), 0, Ui.dp(this@PdfActivity, 6f), 0)
            setOnClickListener {
                zoomFrame.animateToScale(1.0f)
                scheduleAutoHide()
            }
        }
        floatingBar.addView(zoomLabel)
        floatingBar.addView(makeToolbarBtn("+") {
            zoomFrame.animateToScale((zoomScale + 0.4f).coerceIn(1.0f, 3.5f))
            scheduleAutoHide()
        })

        root.addView(
            floatingBar,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        )

        // Subtle floating bottom-right page pill (tap to jump to any page!)
        floatingPagePill = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            background = Ui.rounded(this@PdfActivity, 0xCC0F172A.toInt(), 16f, 0x33FFFFFF, 1f)
            setPadding(Ui.dp(this@PdfActivity, 12f), Ui.dp(this@PdfActivity, 6f), Ui.dp(this@PdfActivity, 12f), Ui.dp(this@PdfActivity, 6f))
            visibility = View.GONE
            setOnClickListener { showJumpDialog() }
        }
        root.addView(
            floatingPagePill,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = Ui.dp(this@PdfActivity, 14f)
                bottomMargin = Ui.dp(this@PdfActivity, 18f)
            }
        )

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(0xFF8B5CF6.toInt())
        }
        root.addView(progress, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 3f), Gravity.TOP))

        statusText = TextView(this).apply {
            text = "Opening PDF…"
            textSize = 13.5f
            setTextColor(0xFFCBD5E1.toInt())
            gravity = Gravity.CENTER
        }
        root.addView(statusText, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        errorBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xF00B1120.toInt())
            setPadding(Ui.dp(this@PdfActivity, 24f), Ui.dp(this@PdfActivity, 24f), Ui.dp(this@PdfActivity, 24f), Ui.dp(this@PdfActivity, 24f))
            visibility = View.GONE
        }
        errorBox.addView(Ui.label(this, "Unable to open PDF", 17f, Color.WHITE, bold = true))
        errorBox.addView(Ui.space(this, 8))
        errorText = Ui.label(this, "", 13f, 0xFFCBD5E1.toInt()).apply { gravity = Gravity.CENTER }
        errorBox.addView(errorText)
        errorBox.addView(Ui.space(this, 16))
        errorBox.addView(Ui.action(this, "Close", Ui.blue) { finish() })
        root.addView(errorBox, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        setContentView(root)
    }

    private fun setBarVisible(visible: Boolean) {
        barVisible = visible
        val target = if (visible) 1f else 0f
        if (visible) floatingBar.visibility = View.VISIBLE
        floatingBar.animate().alpha(target).setDuration(180).withEndAction {
            if (!barVisible) floatingBar.visibility = View.GONE
        }.start()
        handler.removeCallbacks(autoHideBar)
        if (visible) scheduleAutoHide()
    }

    private fun scheduleAutoHide() {
        handler.removeCallbacks(autoHideBar)
        handler.postDelayed(autoHideBar, 2400L)
    }

    private fun makeToolbarBtn(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 17f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = Ui.rounded(this@PdfActivity, 0x2EFFFFFF, 9f)
        val sz = Ui.dp(this@PdfActivity, 36f)
        layoutParams = LinearLayout.LayoutParams(sz, sz)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun updatePageLabels() {
        if (pageCount > 0) {
            pageCounter.text = "Page ${currentPage + 1} of $pageCount  •  Tap to jump"
            floatingPagePill.text = "${currentPage + 1} / $pageCount"
            floatingPagePill.visibility = View.VISIBLE
        }
    }

    private fun showJumpDialog() {
        if (pageCount <= 1) return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "1 - $pageCount"
            setText("${currentPage + 1}")
        }
        AlertDialog.Builder(this)
            .setTitle("Go to page")
            .setView(input)
            .setPositiveButton("Go") { _, _ ->
                val target = (input.text?.toString()?.toIntOrNull() ?: 1).coerceIn(1, pageCount) - 1
                currentPage = target
                layoutManager.scrollToPositionWithOffset(target, 0)
                updatePageLabels()
                persistReadingState()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun persistReadingState() {
        if (pageCount > 0 && docKey.isNotBlank()) {
            CourseCache.savePdfProgress(this, docKey, docTitle, token, currentPage, pageCount, zoomScale)
        }
    }

    private fun loadDocument(local: String?, rawUrl: String?) {
        var url = rawUrl
        if (!url.isNullOrBlank() && !url.contains("?") && token.isNotBlank()) {
            url += "?edge-cache-token=$token"
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val file = if (!local.isNullOrBlank()) {
                    File(local)
                } else {
                    require(!url.isNullOrBlank()) { "Document link is missing" }
                    val pdfCacheDir = File(cacheDir, "pdf_cache").apply { mkdirs() }
                    val cached = File(pdfCacheDir, "pdf_${AppConfig.stableHash(rawUrl ?: url)}.pdf")
                    if (!cached.exists() || cached.length() == 0L) {
                        val request = Request.Builder().url(url!!).apply {
                            AppConfig.STREAM_HEADERS.forEach { (k, v) -> header(k, v) }
                        }.build()
                        CourseCache.httpClient.newCall(request).execute().use { response ->
                            if (!response.isSuccessful) {
                                error("PDF server returned HTTP ${response.code}. Link may have expired.")
                            }
                            val tmp = File(pdfCacheDir, "${cached.name}.tmp")
                            response.body?.byteStream()?.use { input ->
                                tmp.outputStream().buffered().use { input.copyTo(it) }
                            } ?: error("Empty PDF response")
                            if (!tmp.renameTo(cached)) tmp.copyTo(cached, overwrite = true)
                            tmp.delete()
                        }
                    }
                    cached
                }

                require(file.exists() && file.length() > 0L) { "The PDF file is empty" }
                val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val pdf = PdfRenderer(fd)
                fileDescriptor = fd
                renderer = pdf
                pageCount = pdf.pageCount

                withContext(Dispatchers.Main) {
                    progress.visibility = View.GONE
                    statusText.visibility = View.GONE
                    recyclerView.adapter = PdfAdapter()
                    val clampedPage = currentPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
                    currentPage = clampedPage
                    updatePageLabels()
                    if (clampedPage > 0) {
                        recyclerView.post { layoutManager.scrollToPositionWithOffset(clampedPage, 0) }
                    }
                    if (zoomScale > 1.01f) {
                        zoomFrame.animateToScale(zoomScale)
                    }
                    scheduleAutoHide()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    progress.visibility = View.GONE
                    statusText.visibility = View.GONE
                    errorText.text = e.message ?: "Please try again."
                    errorBox.visibility = View.VISIBLE
                }
            }
        }
    }

    private inner class PdfAdapter : RecyclerView.Adapter<PdfAdapter.PageVH>() {
        inner class PageVH(val container: FrameLayout, val image: ImageView) :
            RecyclerView.ViewHolder(container) {
            var boundPosition = -1
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageVH {
            val container = FrameLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = Ui.dp(parent.context, 8f)
                }
                setBackgroundColor(Color.WHITE)
                minimumHeight = Ui.dp(parent.context, 260f)
            }
            val image = ImageView(parent.context).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            }
            container.addView(image)
            return PageVH(container, image)
        }

        override fun getItemCount(): Int = pageCount

        override fun onBindViewHolder(holder: PageVH, position: Int) {
            holder.boundPosition = position
            val cached = bitmapCache.get(position)
            if (cached != null && !cached.isRecycled) {
                holder.image.setImageBitmap(cached)
                return
            }

            holder.image.setImageDrawable(null)
            // Render crisp high-res bitmap so pinch/button zooming looks razor sharp!
            val baseWidth = (resources.displayMetrics.widthPixels * 1.4f).toInt().coerceIn(900, 1800)

            lifecycleScope.launch(Dispatchers.IO) {
                val bmp = renderPageSafe(position, baseWidth) ?: return@launch
                bitmapCache.put(position, bmp)
                withContext(Dispatchers.Main) {
                    if (holder.boundPosition == position) {
                        holder.image.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private fun renderPageSafe(index: Int, targetWidth: Int): Bitmap? {
        return synchronized(renderLock) {
            val pdf = renderer ?: return null
            if (index < 0 || index >= pdf.pageCount) return null
            try {
                val page = pdf.openPage(index)
                val height = (page.height.toFloat() * targetWidth / page.width).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(targetWidth, height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()
                bitmap
            } catch (_: Exception) {
                null
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        persistReadingState()
        synchronized(renderLock) {
            runCatching { renderer?.close() }
            runCatching { fileDescriptor?.close() }
            renderer = null
            fileDescriptor = null
        }
        bitmapCache.evictAll()
        super.onDestroy()
    }

    /**
     * Smooth 60fps zoom/pan wrapper for RecyclerView supporting:
     * - Pinch-to-zoom (1.0x to 3.5x)
     * - Panning when zoomed in without breaking vertical scrolling
     * - Double-tap zoom (1.0x <-> 2.0x)
     * - Single-tap callback to toggle floating toolbar
     */
    private class ZoomableFrameLayout(
        context: android.content.Context,
        private val onSingleTap: () -> Unit,
        private val onScaleChanged: (Float) -> Unit
    ) : FrameLayout(context) {
        private var currentScale = 1.0f
        private var transX = 0f
        private var transY = 0f
        private var lastTouchX = 0f
        private var lastTouchY = 0f
        private var dragging = false

        private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val next = (currentScale * detector.scaleFactor).coerceIn(1.0f, 3.5f)
                if (next != currentScale) {
                    currentScale = next
                    applyTransform()
                    onScaleChanged(currentScale)
                }
                return true
            }
        })

        private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onSingleTap()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val target = if (currentScale > 1.25f) 1.0f else 2.0f
                animateToScale(target)
                return true
            }
        })

        fun animateToScale(targetScale: Float) {
            val clamped = targetScale.coerceIn(1.0f, 3.5f)
            currentScale = clamped
            if (clamped <= 1.01f) {
                transX = 0f
                transY = 0f
            }
            clampTranslation()
            val child = getChildAt(0) ?: return
            child.animate()
                .scaleX(currentScale)
                .scaleY(currentScale)
                .translationX(transX)
                .translationY(transY)
                .setDuration(180L)
                .start()
            onScaleChanged(currentScale)
        }

        private fun clampTranslation() {
            val maxTx = (width * (currentScale - 1f)) / 2f
            val maxTy = (height * (currentScale - 1f)) / 2f
            transX = transX.coerceIn(-maxTx, maxTx)
            transY = transY.coerceIn(-maxTy, maxTy)
        }

        private fun applyTransform() {
            if (currentScale <= 1.01f) {
                currentScale = 1.0f
                transX = 0f
                transY = 0f
            }
            clampTranslation()
            val child = getChildAt(0) ?: return
            child.scaleX = currentScale
            child.scaleY = currentScale
            child.translationX = transX
            child.translationY = transY
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(ev)
            gestureDetector.onTouchEvent(ev)

            if (scaleDetector.isInProgress) {
                return true
            }

            if (currentScale > 1.02f) {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        lastTouchX = ev.x
                        lastTouchY = ev.y
                        dragging = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.x - lastTouchX
                        val dy = ev.y - lastTouchY
                        lastTouchX = ev.x
                        lastTouchY = ev.y
                        // Allow horizontal pan smoothly while letting RecyclerView still scroll vertically
                        if (kotlin.math.abs(dx) > kotlin.math.abs(dy) * 0.6f || dragging) {
                            dragging = true
                            transX += dx
                            applyTransform()
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        dragging = false
                    }
                }
            }
            return super.dispatchTouchEvent(ev)
        }
    }
}
