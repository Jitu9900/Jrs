package com.jrs.courseapp

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat

object Ui {
    // Dynamic theme colors (updated by applyTheme)
    var isDark = false
        private set

    var bg = 0xFFF1F5F9.toInt()
    var surface = 0xFFFFFFFF.toInt()
    var surfaceAlt = 0xFFF8FAFC.toInt()
    var ink = 0xFF0F172A.toInt()
    var inkSecondary = 0xFF334155.toInt()
    var muted = 0xFF64748B.toInt()
    var line = 0xFFE2E8F0.toInt()
    var blue = 0xFF2563EB.toInt()
    var blueDark = 0xFF1D4ED8.toInt()
    var blueSoft = 0xFFEFF6FF.toInt()
    var green = 0xFF059669.toInt()
    var greenSoft = 0xFFECFDF5.toInt()
    var plum = 0xFF7C3AED.toInt()
    var plumSoft = 0xFFF5F3FF.toInt()
    var danger = 0xFFDC2626.toInt()
    var dangerSoft = 0xFFFEF2F2.toInt()
    var amber = 0xFFD97706.toInt()
    const val cinema = 0xFF070B14.toInt()

    // Distinct refined accents for course icons
    private val lightAccents = listOf(
        0xFFEFF6FF.toInt() to 0xFF2563EB.toInt(),
        0xFFECFDF5.toInt() to 0xFF059669.toInt(),
        0xFFF5F3FF.toInt() to 0xFF7C3AED.toInt(),
        0xFFFFF7ED.toInt() to 0xFFEA580C.toInt(),
        0xFFECFEFF.toInt() to 0xFF0891B2.toInt(),
        0xFFFDF2F8.toInt() to 0xFFDB2777.toInt()
    )

    private val darkAccents = listOf(
        0xFF172554.toInt() to 0xFF60A5FA.toInt(),
        0xFF064E3B.toInt() to 0xFF34D399.toInt(),
        0xFF2E1065.toInt() to 0xFFA78BFA.toInt(),
        0xFF431407.toInt() to 0xFFFB923C.toInt(),
        0xFF083344.toInt() to 0xFF22D3EE.toInt(),
        0xFF500724.toInt() to 0xFFF472B6.toInt()
    )

    fun subjectAccent(index: Int): Pair<Int, Int> {
        val list = if (isDark) darkAccents else lightAccents
        return list[index % list.size]
    }

    fun applyTheme(activity: Activity) {
        val dark = CourseCache.isDarkMode(activity)
        isDark = dark
        if (dark) {
            bg = 0xFF0B1120.toInt()
            surface = 0xFF131C31.toInt()
            surfaceAlt = 0xFF1A2540.toInt()
            ink = 0xFFF8FAFC.toInt()
            inkSecondary = 0xFFCBD5E1.toInt()
            muted = 0xFF94A3B8.toInt()
            line = 0xFF1E293B.toInt()
            blue = 0xFF3B82F6.toInt()
            blueDark = 0xFF2563EB.toInt()
            blueSoft = 0xFF172554.toInt()
            green = 0xFF10B981.toInt()
            greenSoft = 0xFF064E3B.toInt()
            plum = 0xFF8B5CF6.toInt()
            plumSoft = 0xFF2E1065.toInt()
            danger = 0xFFF87171.toInt()
            dangerSoft = 0xFF450A0A.toInt()
            amber = 0xFFFBBF24.toInt()
        } else {
            bg = 0xFFF1F5F9.toInt()
            surface = 0xFFFFFFFF.toInt()
            surfaceAlt = 0xFFF8FAFC.toInt()
            ink = 0xFF0F172A.toInt()
            inkSecondary = 0xFF334155.toInt()
            muted = 0xFF64748B.toInt()
            line = 0xFFE2E8F0.toInt()
            blue = 0xFF2563EB.toInt()
            blueDark = 0xFF1D4ED8.toInt()
            blueSoft = 0xFFEFF6FF.toInt()
            green = 0xFF059669.toInt()
            greenSoft = 0xFFECFDF5.toInt()
            plum = 0xFF7C3AED.toInt()
            plumSoft = 0xFFF5F3FF.toInt()
            danger = 0xFFDC2626.toInt()
            dangerSoft = 0xFFFEF2F2.toInt()
            amber = 0xFFD97706.toInt()
        }

        WindowCompat.setDecorFitsSystemWindows(activity.window, true)
        activity.window.statusBarColor = if (dark) bg else surface
        activity.window.navigationBarColor = surface
        WindowInsetsControllerCompat(activity.window, activity.window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun dpF(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    fun rounded(
        context: Context,
        color: Int,
        radiusDp: Float = 14f,
        strokeColor: Int = 0,
        strokeWidthDp: Float = 1f
    ): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dpF(context, radiusDp)
        if (strokeColor != 0) setStroke(dp(context, strokeWidthDp).coerceAtLeast(1), strokeColor)
    }

    fun gradientRounded(
        context: Context,
        startColor: Int,
        endColor: Int,
        radiusDp: Float = 16f,
        orientation: GradientDrawable.Orientation = GradientDrawable.Orientation.TL_BR
    ): GradientDrawable = GradientDrawable(orientation, intArrayOf(startColor, endColor)).apply {
        cornerRadius = dpF(context, radiusDp)
    }

    fun tintProgressBar(pb: ProgressBar, fillColor: Int, trackColor: Int = line) {
        pb.progressTintList = ColorStateList.valueOf(fillColor)
        pb.indeterminateTintList = ColorStateList.valueOf(fillColor)
        pb.progressBackgroundTintList = ColorStateList.valueOf(trackColor)
    }

    fun page(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(bg)
    }

    fun applyPressAnim(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(85).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140)
                        .setInterpolator(DecelerateInterpolator()).start()
                }
            }
            false
        }
    }

    fun animateCardIn(view: View, index: Int) {
        val delay = (index.coerceAtMost(8) * 30L)
        view.alpha = 0f
        view.translationY = dpF(view.context, 12f)
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delay)
            .setDuration(250)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun header(
        context: Context,
        title: String,
        subtitle: String? = null,
        back: (() -> Unit)? = null,
        trailing: View? = null
    ): LinearLayout {
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
        }
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(context, 16f), dp(context, 12f), dp(context, 16f), dp(context, 12f))
        }
        if (back != null) {
            val backBtn = TextView(context).apply {
                text = "‹"
                textSize = 28f
                gravity = Gravity.CENTER
                setTextColor(ink)
                background = rounded(context, surfaceAlt, 10f, line, 1f)
                val sz = dp(context, 38f)
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    marginEnd = dp(context, 12f)
                }
                setPadding(0, 0, dp(context, 2f), dp(context, 3f))
                contentDescription = "Back"
                isClickable = true
                isFocusable = true
                setOnClickListener { back() }
            }
            applyPressAnim(backBtn)
            row.addView(backBtn)
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = title
            textSize = 18.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ink)
        })
        if (!subtitle.isNullOrBlank()) {
            titleCol.addView(TextView(context).apply {
                text = subtitle
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(muted)
                setPadding(0, dp(context, 1f), 0, 0)
            })
        }
        row.addView(titleCol)
        if (trailing != null) {
            row.addView(trailing)
        }
        wrapper.addView(row)
        wrapper.addView(divider(context))
        return wrapper
    }

    fun label(
        context: Context,
        text: String,
        size: Float = 14f,
        color: Int = muted,
        bold: Boolean = false
    ): TextView = TextView(context).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    fun card(context: Context, paddingDp: Int = 16): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val p = dp(context, paddingDp.toFloat())
        setPadding(p, p, p, p)
        background = rounded(context, surface, 16f, line, 1f)
        elevation = if (isDark) 0f else dpF(context, 1.5f)
    }

    fun action(
        context: Context,
        text: String,
        color: Int = blue,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 12.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(Color.WHITE)
        background = rounded(context, color, 10f)
        setPadding(dp(context, 14f), dp(context, 9f), dp(context, 14f), dp(context, 9f))
        minHeight = dp(context, 38f)
        isClickable = true
        isFocusable = true
        maxLines = 1
        applyPressAnim(this)
        setOnClickListener { onClick() }
    }

    fun outlinedAction(
        context: Context,
        text: String,
        textColor: Int = ink,
        strokeColor: Int = line,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 12.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(textColor)
        background = rounded(context, surfaceAlt, 10f, strokeColor, 1f)
        setPadding(dp(context, 12f), dp(context, 9f), dp(context, 12f), dp(context, 9f))
        minHeight = dp(context, 38f)
        isClickable = true
        isFocusable = true
        maxLines = 1
        applyPressAnim(this)
        setOnClickListener { onClick() }
    }

    fun iconBox(
        context: Context,
        glyph: String,
        bgColor: Int,
        fgColor: Int,
        sizeDp: Float = 44f
    ): TextView = TextView(context).apply {
        text = glyph
        textSize = 17f
        gravity = Gravity.CENTER
        setTextColor(fgColor)
        typeface = Typeface.DEFAULT_BOLD
        background = rounded(context, bgColor, 12f)
        val sz = dp(context, sizeDp)
        layoutParams = LinearLayout.LayoutParams(sz, sz)
    }

    fun divider(context: Context): View = View(context).apply {
        setBackgroundColor(line)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(context, 1f).coerceAtLeast(1)
        )
    }

    fun scroll(context: Context, child: View): ScrollView = ScrollView(context).apply {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(child)
    }

    fun space(context: Context, heightDp: Int = 10): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(context, heightDp.toFloat()))
    }

    fun hSpace(context: Context, widthDp: Int = 8): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(dp(context, widthDp.toFloat()), 1)
    }

    class LogoView(
        context: Context,
        private val inverted: Boolean = false,
        animateOnAttach: Boolean = false
    ) : View(context) {
        private var progress = if (animateOnAttach) 0f else 1f
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = if (inverted) 0x26FFFFFF else blueSoft
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = if (inverted) 0x4DFFFFFF else line
        }
        private val primaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = if (inverted) Color.WHITE else blue
        }
        private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = if (inverted) 0xFF93C5FD.toInt() else green
        }
        private val rect = RectF()
        private val bookPath = Path()
        private val basePath = Path()
        private var animator: ValueAnimator? = null

        init {
            if (animateOnAttach) {
                animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 700L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener {
                        progress = it.animatedValue as Float
                        invalidate()
                    }
                }
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            animator?.start()
        }

        override fun onDetachedFromWindow() {
            animator?.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val s = minOf(w, h)
            val scale = s / 40f

            borderPaint.strokeWidth = 1.25f * scale
            primaryPaint.strokeWidth = 2.2f * scale
            accentPaint.strokeWidth = 2.0f * scale

            rect.set(2f * scale, 2f * scale, 38f * scale, 38f * scale)
            canvas.drawRoundRect(rect, 10f * scale, 10f * scale, bgPaint)
            canvas.drawRoundRect(rect, 10f * scale, 10f * scale, borderPaint)

            val alphaInt = (255f * (0.25f + 0.75f * progress)).toInt().coerceIn(0, 255)
            primaryPaint.alpha = alphaInt
            accentPaint.alpha = alphaInt

            val drawScale = 0.88f + 0.12f * progress
            canvas.save()
            canvas.scale(drawScale, drawScale, w / 2f, h / 2f)

            bookPath.reset()
            bookPath.moveTo(11f * scale, 26.5f * scale)
            bookPath.lineTo(11f * scale, 14.5f * scale)
            bookPath.lineTo(20f * scale, 10.5f * scale)
            bookPath.lineTo(29f * scale, 14.5f * scale)
            bookPath.lineTo(29f * scale, 26.5f * scale)
            bookPath.lineTo(20f * scale, 22.5f * scale)
            bookPath.close()
            canvas.drawPath(bookPath, primaryPaint)

            canvas.drawLine(20f * scale, 10.5f * scale, 20f * scale, 22.5f * scale, accentPaint)

            basePath.reset()
            basePath.moveTo(15.5f * scale, 28.5f * scale)
            basePath.lineTo(20f * scale, 26.5f * scale)
            basePath.lineTo(24.5f * scale, 28.5f * scale)
            canvas.drawPath(basePath, accentPaint)

            canvas.restore()
        }
    }
}
