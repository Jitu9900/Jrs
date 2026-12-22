package com.jrs.courseapp

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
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
import android.widget.ScrollView
import android.widget.TextView

object Ui {
    // Scholarly modern 60-30-10 palette
    const val bg = 0xFFF5F7FB.toInt()
    const val surface = 0xFFFFFFFF.toInt()
    const val ink = 0xFF131C2B.toInt()
    const val inkSecondary = 0xFF475569.toInt()
    const val muted = 0xFF64748B.toInt()
    const val line = 0xFFE2E8F0.toInt()
    const val blue = 0xFF1D4ED8.toInt()
    const val blueDark = 0xFF1E40AF.toInt()
    const val blueSoft = 0xFFEFF4FF.toInt()
    const val green = 0xFF0F766E.toInt()
    const val greenSoft = 0xFFCCFBF1.toInt()
    const val plum = 0xFF6D28D9.toInt()
    const val plumSoft = 0xFFF3E8FF.toInt()
    const val danger = 0xFFDC2626.toInt()
    const val dangerSoft = 0xFFFEE2E2.toInt()
    const val amber = 0xFFB45309.toInt()
    const val cinema = 0xFF080C16.toInt()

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

    fun rounded(color: Int, radius: Float = 22f, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
            if (stroke != 0) setStroke(1, stroke)
        }

    fun page(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(bg)
    }

    fun applyPressAnim(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.975f).scaleY(0.975f).setDuration(90).start()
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
        val delay = (index.coerceAtMost(8) * 35L)
        view.alpha = 0f
        view.translationY = dpF(view.context, 10f)
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delay)
            .setDuration(260)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun header(
        context: Context,
        title: String,
        subtitle: String? = null,
        back: (() -> Unit)? = null
    ): LinearLayout {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
            setPadding(dp(context, 16f), dp(context, 14f), dp(context, 16f), dp(context, 14f))
        }
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        if (back != null) {
            val backBtn = TextView(context).apply {
                text = "‹"
                textSize = 30f
                gravity = Gravity.CENTER
                setTextColor(blue)
                minimumWidth = dp(context, 40f)
                minimumHeight = dp(context, 40f)
                setPadding(0, 0, dp(context, 8f), dp(context, 2f))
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
            textSize = 20f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ink)
        })
        if (!subtitle.isNullOrBlank()) {
            titleCol.addView(TextView(context).apply {
                text = subtitle
                textSize = 12.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(muted)
                setPadding(0, dp(context, 2f), 0, 0)
            })
        }
        row.addView(titleCol)
        box.addView(row)
        val dividerLine = View(context).apply {
            setBackgroundColor(line)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 1f).coerceAtLeast(1)).apply {
                topMargin = dp(context, 12f)
            }
        }
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
        }
        box.setPadding(dp(context, 16f), dp(context, 14f), dp(context, 16f), dp(context, 0f))
        wrapper.addView(box)
        wrapper.addView(dividerLine)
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
        background = rounded(context, surface, 14f, line, 1f)
        elevation = dpF(context, 1f)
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
        setTextColor(0xFFFFFFFF.toInt())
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
        background = rounded(context, surface, 10f, strokeColor, 1f)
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
        textSize = 18f
        gravity = Gravity.CENTER
        setTextColor(fgColor)
        typeface = Typeface.DEFAULT_BOLD
        background = rounded(context, bgColor, 11f)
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

    /**
     * Custom vector-drawn animated JRS Mantra geometric open-book emblem.
     */
    class LogoView(
        context: Context,
        private val inverted: Boolean = false,
        animateOnAttach: Boolean = false
    ) : View(context) {
        private var progress = if (animateOnAttach) 0f else 1f
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = if (inverted) 0x22FFFFFF else blueSoft
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = if (inverted) 0x44FFFFFF else 0xFFDBEAFE.toInt()
        }
        private val primaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = if (inverted) 0xFFFFFFFF.toInt() else blue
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
                    duration = 750L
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
