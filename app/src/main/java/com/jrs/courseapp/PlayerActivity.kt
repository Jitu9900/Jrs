package com.jrs.courseapp

import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

class PlayerActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var topOverlay: LinearLayout
    private lateinit var bottomOverlay: LinearLayout
    private lateinit var playPauseBtn: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var timeLabel: TextView
    private lateinit var fullscreenBtn: TextView
    private lateinit var bufferingSpinner: ProgressBar
    private lateinit var seekFeedbackBadge: TextView
    private lateinit var errorOverlay: LinearLayout
    private lateinit var errorMessage: TextView
    private lateinit var resumeBanner: LinearLayout

    private val handler = Handler(Looper.getMainLooper())
    private var controlsVisible = true
    private var userScrubbing = false

    private var videoTitle = "Video"
    private var rawUrl = ""
    private var token = ""
    private var finalUrl = ""
    private var isOffline = false
    private var isFullscreen = false
    private var resizeModeIndex = 0
    private var savedPositionMs = 0L
    private var savedPlayWhenReady = true
    private var savedSpeed = 1.0f

    private val resizeModes = intArrayOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
        AspectRatioFrameLayout.RESIZE_MODE_FILL
    )
    private val resizeLabels = arrayOf("Fit", "Zoom", "Fill")
    private val speedOptions = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.25f, 2.5f, 2.75f, 3.0f)

    private val autoHideRunnable = Runnable {
        if (player?.isPlaying == true && !userScrubbing) {
            setControlsVisible(false)
        }
    }

    private val progressUpdateRunnable = object : Runnable {
        override fun run() {
            updateProgressUi()
            handler.postDelayed(this, 400L)
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()

        videoTitle = intent.getStringExtra("title") ?: "Video Lecture"
        rawUrl = intent.getStringExtra("url") ?: run {
            finish()
            return
        }
        token = intent.getStringExtra("token").orEmpty()
        finalUrl = if (!rawUrl.contains("?") && token.isNotBlank() && rawUrl.startsWith("http")) {
            "$rawUrl?edge-cache-token=$token"
        } else rawUrl
        isOffline = finalUrl.startsWith("file://")

        savedPositionMs = savedInstanceState?.getLong("pos_ms")
            ?: CourseCache.getVideoPosition(this, rawUrl)
        savedSpeed = savedInstanceState?.getFloat("speed")
            ?: CourseCache.getVideoSpeed(this, rawUrl)
        savedPlayWhenReady = savedInstanceState?.getBoolean("pwr", true) ?: true
        isFullscreen = savedInstanceState?.getBoolean("fs", false) ?: false

        buildUi()
        if (savedPositionMs > 4000L && savedInstanceState == null) {
            showResumeBanner(savedPositionMs)
        }
        initializePlayer()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("pos_ms", player?.currentPosition ?: savedPositionMs)
        outState.putFloat("speed", savedSpeed)
        outState.putBoolean("pwr", player?.playWhenReady ?: savedPlayWhenReady)
        outState.putBoolean("fs", isFullscreen)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyImmersiveMode()
        isFullscreen = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        updateFullscreenIcon()
    }

    private fun applyImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    @OptIn(UnstableApi::class)
    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.cinema) }

        // Pure surface PlayerView with default messy center controller completely disabled!
        playerView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setKeepContentOnPlayerReset(false)
        }

        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                setControlsVisible(!controlsVisible)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val w = playerView.width.coerceAtLeast(1)
                when {
                    e.x < w * 0.33f -> seekBy(-10_000L, "« 10s")
                    e.x > w * 0.67f -> seekBy(10_000L, "10s »")
                    else -> toggleFullscreen()
                }
                return true
            }
        })

        playerView.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            true
        }
        root.addView(playerView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Sleek buffering indicator
        bufferingSpinner = ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(0xFF60A5FA.toInt())
            visibility = View.GONE
        }
        root.addView(
            bufferingSpinner,
            FrameLayout.LayoutParams(Ui.dp(this, 42f), Ui.dp(this, 42f), Gravity.CENTER)
        )

        // Double-tap seek feedback pill
        seekFeedbackBadge = TextView(this).apply {
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = Ui.rounded(this@PlayerActivity, 0xCC0F172A.toInt(), 18f)
            setPadding(Ui.dp(this@PlayerActivity, 16f), Ui.dp(this@PlayerActivity, 8f), Ui.dp(this@PlayerActivity, 16f), Ui.dp(this@PlayerActivity, 8f))
            visibility = View.GONE
        }
        root.addView(seekFeedbackBadge, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // Clean minimal Top Strip (only Back + Title)
        topOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xD9070B14.toInt(), 0x00070B14)
            )
            setPadding(Ui.dp(this@PlayerActivity, 12f), Ui.dp(this@PlayerActivity, 16f), Ui.dp(this@PlayerActivity, 16f), Ui.dp(this@PlayerActivity, 20f))
        }
        val backBtn = makeIconBtn("‹") {
            if (isFullscreen) toggleFullscreen() else finish()
        }.apply { textSize = 26f }
        topOverlay.addView(backBtn)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@PlayerActivity, 10f), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = videoTitle
            textSize = 14.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        titleCol.addView(TextView(this).apply {
            text = if (isOffline) "Offline copy" else "Online stream"
            textSize = 11f
            setTextColor(0xFFCBD5E1.toInt())
        })
        topOverlay.addView(titleCol)
        root.addView(
            topOverlay,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        )

        // UNIFIED Bottom Control Bar:
        // [Play/Pause] [»10] [────── Large Seekbar ──────] [Settings ⚙] [Fullscreen ⛶]
        bottomOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xE6070B14.toInt(), 0x99070B14.toInt(), 0x00070B14)
            )
            setPadding(Ui.dp(this@PlayerActivity, 10f), Ui.dp(this@PlayerActivity, 22f), Ui.dp(this@PlayerActivity, 10f), Ui.dp(this@PlayerActivity, 14f))
        }

        // Compact time readout row above bar
        timeLabel = TextView(this).apply {
            text = "0:00 / 0:00"
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(0xFFE2E8F0.toInt())
            setPadding(Ui.dp(this@PlayerActivity, 8f), 0, 0, Ui.dp(this@PlayerActivity, 4f))
        }
        bottomOverlay.addView(timeLabel)

        val controlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        playPauseBtn = makeIconBtn("❚❚") { togglePlayPause() }.apply {
            textSize = 15f
            background = Ui.rounded(this@PlayerActivity, 0xFF2563EB.toInt(), 10f)
        }
        controlRow.addView(playPauseBtn)
        controlRow.addView(Ui.hSpace(this, 6))

        val next10Btn = makeIconBtn("+10") { seekBy(10_000L, "10s »") }.apply {
            textSize = 11.5f
        }
        controlRow.addView(next10Btn)
        controlRow.addView(Ui.hSpace(this, 6))

        // Large flexible seek area in the middle
        seekBar = SeekBar(this).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(0xFF3B82F6.toInt())
            secondaryProgressTintList = ColorStateList.valueOf(0x88FFFFFF.toInt())
            progressBackgroundTintList = ColorStateList.valueOf(0x44FFFFFF)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            setPadding(Ui.dp(this@PlayerActivity, 8f), Ui.dp(this@PlayerActivity, 8f), Ui.dp(this@PlayerActivity, 8f), Ui.dp(this@PlayerActivity, 8f))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    userScrubbing = true
                    handler.removeCallbacks(autoHideRunnable)
                }

                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val dur = player?.duration ?: 0L
                        if (dur > 0L) {
                            val target = (dur * progress) / 1000L
                            timeLabel.text = "${AppConfig.formatDuration(target)} / ${AppConfig.formatDuration(dur)}"
                        }
                    }
                }

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    val dur = player?.duration ?: 0L
                    if (dur > 0L && sb != null) {
                        val target = (dur * sb.progress) / 1000L
                        player?.seekTo(target)
                    }
                    userScrubbing = false
                    scheduleAutoHide()
                }
            })
        }
        controlRow.addView(seekBar)
        controlRow.addView(Ui.hSpace(this, 4))

        val settingsBtn = makeIconBtn("⚙") { anchor -> showSettingsMenu(anchor) }.apply {
            textSize = 18f
        }
        controlRow.addView(settingsBtn)
        controlRow.addView(Ui.hSpace(this, 6))

        fullscreenBtn = makeIconBtn("⛶") { toggleFullscreen() }.apply {
            textSize = 17f
        }
        updateFullscreenIcon()
        controlRow.addView(fullscreenBtn)

        bottomOverlay.addView(controlRow)
        root.addView(
            bottomOverlay,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        )

        // Subtle Resume notice
        resumeBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.rounded(this@PlayerActivity, 0xEE0F172A.toInt(), 10f, 0x33FFFFFF, 1f)
            setPadding(Ui.dp(this@PlayerActivity, 14f), Ui.dp(this@PlayerActivity, 8f), Ui.dp(this@PlayerActivity, 14f), Ui.dp(this@PlayerActivity, 8f))
            visibility = View.GONE
        }
        root.addView(
            resumeBanner,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = Ui.dp(this@PlayerActivity, 86f)
            }
        )

        // Error Recovery Overlay
        errorOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xF2070B14.toInt())
            setPadding(Ui.dp(this@PlayerActivity, 28f), Ui.dp(this@PlayerActivity, 28f), Ui.dp(this@PlayerActivity, 28f), Ui.dp(this@PlayerActivity, 28f))
            visibility = View.GONE
        }
        errorOverlay.addView(Ui.label(this, "Playback interrupted", 18f, Color.WHITE, bold = true))
        errorOverlay.addView(Ui.space(this, 8))
        errorMessage = Ui.label(this, "", 13.5f, 0xFFCBD5E1.toInt()).apply { gravity = Gravity.CENTER }
        errorOverlay.addView(errorMessage)
        errorOverlay.addView(Ui.space(this, 18))
        val errBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        errBtns.addView(Ui.action(this, "Retry", Ui.blue) {
            errorOverlay.visibility = View.GONE
            savedPositionMs = player?.currentPosition ?: savedPositionMs
            releasePlayer()
            initializePlayer()
        })
        errBtns.addView(Ui.hSpace(this, 10))
        errBtns.addView(Ui.outlinedAction(this, "Close", Color.WHITE, 0x44FFFFFF) { finish() })
        errorOverlay.addView(errBtns)
        root.addView(errorOverlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        setContentView(root)
        scheduleAutoHide()
    }

    private fun makeIconBtn(label: String, onClick: (View) -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(Color.WHITE)
        background = Ui.rounded(this@PlayerActivity, 0x33FFFFFF, 10f)
        val sz = Ui.dp(this@PlayerActivity, 38f)
        layoutParams = LinearLayout.LayoutParams(sz, sz)
        isClickable = true
        isFocusable = true
        setOnClickListener {
            onClick(it)
            scheduleAutoHide()
        }
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        val targetAlpha = if (visible) 1f else 0f
        if (visible) {
            topOverlay.visibility = View.VISIBLE
            bottomOverlay.visibility = View.VISIBLE
        }
        topOverlay.animate().alpha(targetAlpha).setDuration(180).withEndAction {
            if (!controlsVisible) topOverlay.visibility = View.GONE
        }.start()
        bottomOverlay.animate().alpha(targetAlpha).setDuration(180).withEndAction {
            if (!controlsVisible) bottomOverlay.visibility = View.GONE
        }.start()

        handler.removeCallbacks(autoHideRunnable)
        if (visible) scheduleAutoHide()
    }

    private fun scheduleAutoHide() {
        handler.removeCallbacks(autoHideRunnable)
        handler.postDelayed(autoHideRunnable, 2200L)
    }

    private fun togglePlayPause() {
        val exo = player ?: return
        if (exo.isPlaying) {
            exo.pause()
            playPauseBtn.text = "▶"
            handler.removeCallbacks(autoHideRunnable)
        } else {
            exo.play()
            playPauseBtn.text = "❚❚"
            scheduleAutoHide()
        }
    }

    private fun seekBy(deltaMs: Long, badgeText: String) {
        val exo = player ?: return
        val dur = if (exo.duration > 0L) exo.duration else Long.MAX_VALUE
        val target = (exo.currentPosition + deltaMs).coerceIn(0L, dur)
        exo.seekTo(target)
        updateProgressUi()
        seekFeedbackBadge.text = badgeText
        seekFeedbackBadge.alpha = 1f
        seekFeedbackBadge.visibility = View.VISIBLE
        seekFeedbackBadge.animate().alpha(0f).setStartDelay(380L).setDuration(240L).withEndAction {
            seekFeedbackBadge.visibility = View.GONE
        }.start()
    }

    private fun showSettingsMenu(anchor: View) {
        handler.removeCallbacks(autoHideRunnable)
        val menu = PopupMenu(this, anchor)
        menu.setOnDismissListener { scheduleAutoHide() }

        // Playback speed submenu (0.5x to 3.0x)
        val speedSub = menu.menu.addSubMenu("Speed (${formatSpeed(savedSpeed)})")
        speedOptions.forEach { rate ->
            val prefix = if (rate == savedSpeed) "✓ " else ""
            speedSub.add("$prefix${formatSpeed(rate)}").setOnMenuItemClickListener {
                savedSpeed = rate
                player?.setPlaybackSpeed(rate)
                scheduleAutoHide()
                true
            }
        }

        // Aspect ratio option
        val aspectSub = menu.menu.addSubMenu("Aspect (${resizeLabels[resizeModeIndex]})")
        resizeLabels.forEachIndexed { idx, lbl ->
            val prefix = if (idx == resizeModeIndex) "✓ " else ""
            aspectSub.add("$prefix$lbl").setOnMenuItemClickListener {
                resizeModeIndex = idx
                playerView.resizeMode = resizeModes[idx]
                scheduleAutoHide()
                true
            }
        }

        // Video Quality tracks (when available)
        val exo = player
        if (exo != null) {
            val videoGroups = exo.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO && it.length > 1 }
            if (videoGroups.isNotEmpty()) {
                val qualitySub = menu.menu.addSubMenu("Quality")
                qualitySub.add("Auto").setOnMenuItemClickListener {
                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                        .build()
                    scheduleAutoHide()
                    true
                }
                val group = videoGroups.first()
                for (i in 0 until group.length) {
                    val fmt = group.getTrackFormat(i)
                    val label = if (fmt.height > 0) "${fmt.height}p" else "Track ${i + 1}"
                    val selected = group.isTrackSelected(i)
                    qualitySub.add("${if (selected) "✓ " else ""}$label").setOnMenuItemClickListener {
                        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                            .build()
                        scheduleAutoHide()
                        true
                    }
                }
            }
        }

        menu.show()
    }

    private fun showResumeBanner(posMs: Long) {
        resumeBanner.removeAllViews()
        resumeBanner.addView(Ui.label(this, "Resumed at ${AppConfig.formatDuration(posMs)}", 12f, Color.WHITE))
        resumeBanner.addView(Ui.hSpace(this, 12))
        resumeBanner.addView(TextView(this).apply {
            text = "Start over"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF60A5FA.toInt())
            setOnClickListener {
                player?.seekTo(0L)
                resumeBanner.visibility = View.GONE
            }
        })
        resumeBanner.visibility = View.VISIBLE
        handler.postDelayed({ resumeBanner.visibility = View.GONE }, 4200L)
    }

    private fun toggleFullscreen() {
        isFullscreen = !isFullscreen
        requestedOrientation = if (isFullscreen) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        updateFullscreenIcon()
        applyImmersiveMode()
    }

    private fun updateFullscreenIcon() {
        fullscreenBtn.text = if (isFullscreen) "⤡" else "⛶"
        fullscreenBtn.contentDescription = if (isFullscreen) "Exit fullscreen" else "Fullscreen"
    }

    private fun formatSpeed(rate: Float): String =
        if (rate % 1f == 0f) "${rate.toInt()}.0×" else "${rate}×"

    private fun updateProgressUi() {
        val exo = player ?: return
        val dur = exo.duration.coerceAtLeast(0L)
        val pos = exo.currentPosition.coerceAtLeast(0L)
        val buf = exo.bufferedPosition.coerceAtLeast(0L)
        if (!userScrubbing) {
            timeLabel.text = "${AppConfig.formatDuration(pos)} / ${AppConfig.formatDuration(dur)}"
            if (dur > 0L) {
                seekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                seekBar.secondaryProgress = ((buf * 1000L) / dur).toInt().coerceIn(0, 1000)
            }
        }
        playPauseBtn.text = if (exo.playWhenReady && exo.playbackState != Player.STATE_ENDED) "❚❚" else "▶"
    }

    @OptIn(UnstableApi::class)
    private fun initializePlayer() {
        if (player != null) return

        // Fast recovery LoadControl with generous 30s back-buffer for instant backward seek
        val loadControl = if (isOffline) {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(5_000, 15_000, 400, 900)
                .setBackBuffer(20_000, true)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        } else {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(12_000, 45_000, 1_000, 1_800)
                .setBackBuffer(30_000, true)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        }

        // Prefer HARDWARE MediaCodec decoders first (EXTENSION_RENDERER_MODE_ON instead of PREFER)
        // Fixes the 3-second audio-only frame freeze when seeking on H.264/HLS streams!
        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(AppConfig.USER_AGENT)
            .setDefaultRequestProperties(AppConfig.STREAM_HEADERS)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(20_000)
            .setReadTimeoutMs(30_000)

        val mediaSource = when {
            isOffline ->
                ProgressiveMediaSource.Factory(FileDataSource.Factory())
                    .createMediaSource(MediaItem.fromUri(Uri.parse(finalUrl)))
            finalUrl.substringBefore('?').endsWith(".m3u8", true) ->
                HlsMediaSource.Factory(httpFactory)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(MediaItem.fromUri(Uri.parse(finalUrl)))
            finalUrl.substringBefore('?').endsWith(".mpd", true) ->
                DashMediaSource.Factory(httpFactory)
                    .createMediaSource(MediaItem.fromUri(Uri.parse(finalUrl)))
            else ->
                ProgressiveMediaSource.Factory(httpFactory)
                    .createMediaSource(MediaItem.fromUri(Uri.parse(finalUrl)))
        }

        player = ExoPlayer.Builder(this, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { exo ->
                // PREVIOUS_SYNC lands strictly on the nearest preceding IDR keyframe so video
                // renders IMMEDIATELY with audio on seek (zero 3-second blank/frozen frame)!
                exo.setSeekParameters(SeekParameters.PREVIOUS_SYNC)
                exo.setPlaybackSpeed(savedSpeed)
                exo.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        bufferingSpinner.visibility =
                            if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                        if (state == Player.STATE_READY && exo.isPlaying) {
                            scheduleAutoHide()
                        }
                        updateProgressUi()
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        playPauseBtn.text = if (isPlaying) "❚❚" else "▶"
                        if (isPlaying) scheduleAutoHide()
                        else handler.removeCallbacks(autoHideRunnable)
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        // Ready for quality submenu
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        savedPositionMs = exo.currentPosition
                        bufferingSpinner.visibility = View.GONE
                        errorMessage.text = error.message
                            ?: "Could not play this video. Check your connection or link availability."
                        errorOverlay.visibility = View.VISIBLE
                    }
                })
                playerView.player = exo
                exo.setMediaSource(mediaSource)
                if (savedPositionMs > 0L) exo.seekTo(savedPositionMs)
                exo.prepare()
                exo.playWhenReady = savedPlayWhenReady
            }

        handler.removeCallbacks(progressUpdateRunnable)
        handler.post(progressUpdateRunnable)
    }

    private fun saveProgress() {
        val exo = player ?: return
        val pos = exo.currentPosition
        val dur = if (exo.duration > 0L) exo.duration else 0L
        savedPositionMs = pos
        savedPlayWhenReady = exo.playWhenReady
        CourseCache.saveVideoProgress(this, rawUrl, videoTitle, token, pos, dur, savedSpeed)
    }

    private fun releasePlayer() {
        handler.removeCallbacks(progressUpdateRunnable)
        handler.removeCallbacks(autoHideRunnable)
        player?.let {
            saveProgress()
            playerView.player = null
            it.release()
        }
        player = null
    }

    override fun onStart() {
        super.onStart()
        if (player == null) initializePlayer()
    }

    override fun onPause() {
        super.onPause()
        saveProgress()
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
