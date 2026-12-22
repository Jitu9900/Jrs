package com.jrs.courseapp

import android.app.AlertDialog
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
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
    private lateinit var recyclerView: RecyclerView
    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var progress: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var pageCounter: TextView
    private lateinit var zoomLabel: TextView
    private lateinit var errorBox: LinearLayout
    private lateinit var errorText: TextView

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.statusBarColor = 0xFF0B111E.toInt()
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false

        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = (maxKb / 8).coerceAtLeast(8 * 1024)
        bitmapCache = object : LruCache<Int, Bitmap>(cacheKb) {
            override fun sizeOf(key: Int, bitmap: Bitmap): Int = bitmap.byteCount / 1024
        }

        docTitle = intent.getStringExtra("title") ?: "PDF Document"
        val local = intent.getStringExtra("localPath")
        val url = intent.getStringExtra("url")
        token = intent.getStringExtra("token").orEmpty()
        docKey = local ?: url.orEmpty()

        currentPage = savedInstanceState?.getInt("page") ?: CourseCache.getPdfPage(this, docKey)
        zoomScale = savedInstanceState?.getFloat("zoom") ?: CourseCache.getPdfZoom(this, docKey)

        buildUi()
        loadDocument(local, url)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("page", currentPage)
        outState.putFloat("zoom", zoomScale)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Preserve loaded PdfRenderer, current page, and zoom without reloading the PDF!
        val target = currentPage
        bitmapCache.evictAll()
        recyclerView.adapter?.notifyDataSetChanged()
        recyclerView.post { layoutManager.scrollToPositionWithOffset(target, 0) }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0F172A.toInt())
        }

        // Compact Dark Toolbar
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF0B111E.toInt())
            setPadding(Ui.dp(this@PdfActivity, 10f), Ui.dp(this@PdfActivity, 10f), Ui.dp(this@PdfActivity, 10f), Ui.dp(this@PdfActivity, 10f))
        }
        val backBtn = makeToolbarBtn("‹") { finish() }.apply { textSize = 24f }
        toolbar.addView(backBtn)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@PdfActivity, 8f), 0, Ui.dp(this@PdfActivity, 8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = docTitle
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        pageCounter = TextView(this).apply {
            text = "Loading…"
            textSize = 11f
            setTextColor(0xFF94A3B8.toInt())
            setOnClickListener { showJumpDialog() }
        }
        titleCol.addView(pageCounter)
        toolbar.addView(titleCol)

        toolbar.addView(makeToolbarBtn("−") { adjustZoom(-0.25f) })
        zoomLabel = TextView(this).apply {
            text = "${(zoomScale * 100).toInt()}%"
            textSize = 11.5f
            setTextColor(0xFFCBD5E1.toInt())
            gravity = Gravity.CENTER
            setPadding(Ui.dp(this@PdfActivity, 6f), 0, Ui.dp(this@PdfActivity, 6f), 0)
            setOnClickListener {
                zoomScale = 1.0f
                applyZoomChange()
            }
        }
        toolbar.addView(zoomLabel)
        toolbar.addView(makeToolbarBtn("+") { adjustZoom(0.25f) })
        root.addView(toolbar)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@PdfActivity, 3f))
        }
        root.addView(progress)

        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        layoutManager = LinearLayoutManager(this)
        recyclerView = RecyclerView(this).apply {
            layoutManager = this@PdfActivity.layoutManager
            setBackgroundColor(0xFF111827.toInt())
            setItemViewCacheSize(4)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val pos = this@PdfActivity.layoutManager.findFirstVisibleItemPosition()
                    if (pos >= 0 && pos != currentPage) {
                        currentPage = pos
                        updatePageCounter()
                        persistReadingState()
                    }
                }
            })
        }
        stage.addView(recyclerView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        statusText = TextView(this).apply {
            text = "Preparing PDF…"
            textSize = 13f
            setTextColor(0xFFCBD5E1.toInt())
            gravity = Gravity.CENTER
        }
        stage.addView(statusText, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        errorBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(Ui.dp(this@PdfActivity, 24f), Ui.dp(this@PdfActivity, 24f), Ui.dp(this@PdfActivity, 24f), Ui.dp(this@PdfActivity, 24f))
            visibility = View.GONE
        }
        errorBox.addView(Ui.label(this, "Unable to open PDF", 17f, Color.WHITE, bold = true))
        errorBox.addView(Ui.space(this, 8))
        errorText = Ui.label(this, "", 13f, 0xFFCBD5E1.toInt()).apply { gravity = Gravity.CENTER }
        errorBox.addView(errorText)
        errorBox.addView(Ui.space(this, 16))
        errorBox.addView(Ui.action(this, "Close", Ui.blue) { finish() })
        stage.addView(errorBox, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        root.addView(stage)
        setContentView(root)
    }

    private fun makeToolbarBtn(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 16f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = Ui.rounded(this@PdfActivity, 0x22FFFFFF, 8f)
        minWidth = Ui.dp(this@PdfActivity, 36f)
        minHeight = Ui.dp(this@PdfActivity, 34f)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun adjustZoom(delta: Float) {
        val next = (zoomScale + delta).coerceIn(1.0f, 3.0f)
        if (next == zoomScale) return
        zoomScale = next
        applyZoomChange()
    }

    private fun applyZoomChange() {
        zoomLabel.text = "${(zoomScale * 100).toInt()}%"
        val target = currentPage
        bitmapCache.evictAll()
        recyclerView.adapter?.notifyDataSetChanged()
        recyclerView.post { layoutManager.scrollToPositionWithOffset(target, 0) }
        persistReadingState()
    }

    private fun updatePageCounter() {
        pageCounter.text = if (pageCount > 0) "Page ${currentPage + 1} of $pageCount  •  Tap to jump" else "Loading…"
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
                updatePageCounter()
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
                    updatePageCounter()
                    if (clampedPage > 0) {
                        recyclerView.post { layoutManager.scrollToPositionWithOffset(clampedPage, 0) }
                    }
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
        inner class PageVH(val container: FrameLayout, val image: ImageView, val pageTag: TextView) :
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
                minimumHeight = Ui.dp(parent.context, 280f)
            }
            val image = ImageView(parent.context).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val tag = TextView(parent.context).apply {
                textSize = 11f
                setTextColor(0xFF64748B.toInt())
                setPadding(Ui.dp(parent.context, 10f), Ui.dp(parent.context, 6f), Ui.dp(parent.context, 10f), Ui.dp(parent.context, 6f))
            }
            container.addView(image)
            container.addView(tag, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))
            return PageVH(container, image, tag)
        }

        override fun getItemCount(): Int = pageCount

        override fun onBindViewHolder(holder: PageVH, position: Int) {
            holder.boundPosition = position
            holder.pageTag.text = "${position + 1} / $pageCount"
            val cached = bitmapCache.get(position)
            if (cached != null && !cached.isRecycled) {
                holder.image.setImageBitmap(cached)
                return
            }

            holder.image.setImageDrawable(null)
            val baseWidth = resources.displayMetrics.widthPixels.coerceAtLeast(600)
            val targetWidth = (baseWidth * zoomScale).toInt().coerceAtMost(2400)

            lifecycleScope.launch(Dispatchers.IO) {
                val bmp = renderPageSafe(position, targetWidth) ?: return@launch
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
}
