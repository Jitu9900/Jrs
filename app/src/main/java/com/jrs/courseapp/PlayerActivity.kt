package com.jrs.courseapp

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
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
    private lateinit var errorOverlay: LinearLayout
    private lateinit var errorMessage: TextView
    private lateinit var resumeBanner: LinearLayout
    private lateinit var speedButton: TextView
    private lateinit var aspectButton: TextView
    private lateinit var fullscreenButton: TextView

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
    private val speedOptions = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.25f, 2.5f, 2.75f, 3.0f)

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
        // Do NOT recreate or reload ExoPlayer — keep playback seamless across rotations!
        applyImmersiveMode()
        isFullscreen = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        updateFullscreenLabel()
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
        val root = FrameLayout(this).apply {
            setBackgroundColor(Ui.cinema)
        }

        playerView = PlayerView(this).apply {
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setControllerAutoShow(true)
            controllerShowTimeoutMs = 3200
            setShowSubtitleButton(true)
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            useController = true
            setKeepContentOnPlayerReset(true)
            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                topOverlay.animate()
                    .alpha(if (visibility == View.VISIBLE) 1f else 0f)
                    .setDuration(180)
                    .withStartAction { if (visibility == View.VISIBLE) topOverlay.visibility = View.VISIBLE }
                    .withEndAction { if (visibility != View.VISIBLE) topOverlay.visibility = View.GONE }
                    .start()
            })
        }

        // Double-tap anywhere on the video stage to toggle fullscreen; single tap toggles controls
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                toggleFullscreen()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (playerView.isControllerFullyVisible) playerView.hideController()
                else playerView.showController()
                return true
            }
        })
        playerView.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            false
        }
        root.addView(playerView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Clean Top Overlay Bar
        topOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xBB080C16.toInt())
            setPadding(Ui.dp(this@PlayerActivity, 10f), Ui.dp(this@PlayerActivity, 14f), Ui.dp(this@PlayerActivity, 10f), Ui.dp(this@PlayerActivity, 10f))
        }

        val backBtn = makePillControl("‹") {
            if (isFullscreen) {
                toggleFullscreen()
            } else {
                finish()
            }
        }.apply { textSize = 24f }
        topOverlay.addView(backBtn)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@PlayerActivity, 8f), 0, Ui.dp(this@PlayerActivity, 8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = videoTitle
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        titleCol.addView(TextView(this).apply {
            text = if (isOffline) "Offline copy" else "Online stream"
            textSize = 11f
            setTextColor(0xFF94A3B8.toInt())
        })
        topOverlay.addView(titleCol)

        speedButton = makePillControl(formatSpeed(savedSpeed)) { anchor ->
            val menu = PopupMenu(this@PlayerActivity, anchor)
            speedOptions.forEach { rate ->
                menu.menu.add(formatSpeed(rate)).setOnMenuItemClickListener {
                    savedSpeed = rate
                    player?.setPlaybackSpeed(rate)
                    speedButton.text = formatSpeed(rate)
                    true
                }
            }
            menu.show()
        }
        topOverlay.addView(speedButton)
        topOverlay.addView(Ui.hSpace(this, 6))

        aspectButton = makePillControl("Fit") {
            resizeModeIndex = (resizeModeIndex + 1) % resizeModes.size
            playerView.resizeMode = resizeModes[resizeModeIndex]
            aspectButton.text = resizeLabels[resizeModeIndex]
        }
        topOverlay.addView(aspectButton)
        topOverlay.addView(Ui.hSpace(this, 6))

        fullscreenButton = makePillControl("⛶") { toggleFullscreen() }
        updateFullscreenLabel()
        topOverlay.addView(fullscreenButton)

        root.addView(
            topOverlay,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        )

        // Subtle Resume Banner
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
                bottomMargin = Ui.dp(this@PlayerActivity, 76f)
            }
        )

        // Graceful Error Recovery Overlay
        errorOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xEE080C16.toInt())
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
    }

    private fun makePillControl(label: String, onClick: (View) -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(Color.WHITE)
        background = Ui.rounded(this@PlayerActivity, 0x33FFFFFF, 8f)
        setPadding(Ui.dp(this@PlayerActivity, 10f), Ui.dp(this@PlayerActivity, 6f), Ui.dp(this@PlayerActivity, 10f), Ui.dp(this@PlayerActivity, 6f))
        minWidth = Ui.dp(this@PlayerActivity, 36f)
        minHeight = Ui.dp(this@PlayerActivity, 34f)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick(it) }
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
        resumeBanner.postDelayed({ resumeBanner.visibility = View.GONE }, 4500L)
    }

    private fun toggleFullscreen() {
        isFullscreen = !isFullscreen
        requestedOrientation = if (isFullscreen) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        updateFullscreenLabel()
        applyImmersiveMode()
    }

    private fun updateFullscreenLabel() {
        fullscreenButton.text = if (isFullscreen) "⤡" else "⛶"
        fullscreenButton.contentDescription = if (isFullscreen) "Exit fullscreen" else "Enter fullscreen"
    }

    private fun formatSpeed(rate: Float): String =
        if (rate % 1f == 0f) "${rate.toInt()}.0×" else "${rate}×"

    @OptIn(UnstableApi::class)
    private fun initializePlayer() {
        if (player != null) return

        // Separate buffer tuning for online streaming vs local offline files
        val loadControl = if (isOffline) {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(5_000, 15_000, 500, 1_000)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        } else {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 50_000, 1_500, 3_000)
                .setBackBuffer(15_000, true)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        }

        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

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
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { exo ->
                // Faster, smoother seeking without excessive frame freezing
                exo.setSeekParameters(SeekParameters.CLOSEST_SYNC)
                exo.setPlaybackSpeed(savedSpeed)
                exo.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        savedPositionMs = exo.currentPosition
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
}
