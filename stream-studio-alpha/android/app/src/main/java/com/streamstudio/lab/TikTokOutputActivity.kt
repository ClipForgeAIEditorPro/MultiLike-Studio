package com.streamstudio.lab

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.util.concurrent.Executors
import kotlin.math.roundToInt

@UnstableApi
class TikTokOutputActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val videoPlayers = linkedMapOf<String, Pair<PlayerView, ExoPlayer>>()
    private val audioPlayers = mutableListOf<LaptopRtspAudioPlaybackReceiver>()
    private val readySourceIds = mutableSetOf<String>()
    private val retryAttempts = mutableMapOf<String, Int>()
    private val retryCallbacks = mutableMapOf<String, Runnable>()
    private val uiHandler = Handler(Looper.getMainLooper())
    private var currentPlan: TikTokOutputPlan? = null
    private val firstFrameWatchdog = Runnable {
        val plan = currentPlan ?: return@Runnable
        if (readySourceIds.size >= expectedVideoCount) return@Runnable
        val missingIds = plan.videoLayers
            .filterNot { readySourceIds.contains(it.stream.sourceId) }
            .map { it.stream.sourceId }
        refreshDiagnosticsAndReconnect(missingIds)
    }
    private lateinit var root: FrameLayout
    private lateinit var canvas: FrameLayout
    private lateinit var status: TextView
    private var expectedVideoCount = 0

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()
        val keepAlive = Intent(this, TikTokOutputKeepAliveService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(keepAlive)
        else startService(keepAlive)

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        canvas = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            clipChildren = true
            clipToPadding = true
            contentDescription = "Salida vertical 9:16 para compartir en TikTok LIVE"
        }
        root.addView(canvas, FrameLayout.LayoutParams(1, 1, Gravity.CENTER))

        status = TextView(this).apply {
            text = "Conectando con las fuentes USB…"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                setColor(0xD9000000.toInt())
                cornerRadius = dp(10).toFloat()
            }
        }
        root.addView(
            status,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
        setContentView(root)
        loadOutputPlan()
    }

    private fun applyImmersiveMode() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveMode()
    }

    private fun loadOutputPlan() {
        status.text = "Comprobando vídeo y audio de la laptop…"
        worker.execute {
            val result = runCatching {
                val streams = PcAgentClient.fetchStreams()
                val preferences = getSharedPreferences("scene-layout", MODE_PRIVATE)
                val presets = preferences.getString("scene_presets_v1", null)
                    ?.let { runCatching { ScenePresetStore.decode(it) }.getOrNull() }
                    .orEmpty()
                val activePresetId = preferences.getString("active_scene_preset_id", "").orEmpty()
                val activePreset = presets.firstOrNull { it.id == activePresetId }
                val storedCompositions = preferences.getString("scene_canvas_compositions_v2", null)
                    ?.let {
                        runCatching { ScenePresetStore.decodeCanvasCompositionsJson(it) }.getOrNull()
                    }
                TikTokOutputPolicy.buildPlan(
                    streams = streams,
                    storedCompositions = storedCompositions,
                    activePreset = activePreset,
                    microphoneVolumePercent = preferences.getInt(
                        "volume_microphone",
                        activePreset?.microphoneVolumePercent ?: 100
                    ),
                    systemAudioVolumePercent = preferences.getInt(
                        "volume_system_audio",
                        activePreset?.systemAudioVolumePercent ?: 100
                    )
                )
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val plan = result.getOrNull()
                if (plan == null) {
                    showStatus(
                        result.exceptionOrNull()?.message
                            ?: "No hay vídeo activo. Regresa al editor y activa el juego o la webcam."
                    )
                    return@runOnUiThread
                }
                root.post {
                    if (!isFinishing && !isDestroyed) renderPlan(plan)
                }
            }
        }
    }

    private fun showStatus(message: String) {
        status.text = message
        status.visibility = View.VISIBLE
    }

    private fun renderPlan(plan: TikTokOutputPlan) {
        expectedVideoCount = plan.videoLayers.size
        currentPlan = plan
        readySourceIds.clear()
        uiHandler.removeCallbacks(firstFrameWatchdog)
        uiHandler.postDelayed(firstFrameWatchdog, 10_000L)
        val canvasSize = sizePortraitCanvas()
        if (canvasSize == null) {
            showStatus("No se pudo calcular el lienzo vertical de salida.")
            return
        }
        plan.videoLayers.forEachIndexed { index, item ->
            addVideoLayer(item, index, canvasSize.first, canvasSize.second)
        }
        plan.audioSources.forEach { source ->
            val volume = when (source.kind) {
                "microphone" -> plan.microphoneVolume
                "system_audio" -> plan.systemAudioVolume
                else -> 0f
            }
            runCatching {
                LaptopRtspAudioPlaybackReceiver(
                    context = this,
                    sourceKind = source.kind,
                    streamUrl = source.streamUrl,
                    initialVolume = volume
                ) { error ->
                    runOnUiThread {
                        showStatus("Audio ${source.displayName}: " + error.take(110))
                    }
                }.also(audioPlayers::add)
            }.onFailure {
                showStatus("No se pudo iniciar el audio ${source.displayName}: " +
                    (it.message ?: "error"))
            }
        }
    }

    private fun refreshDiagnosticsAndReconnect(missingSourceIds: List<String>) {
        worker.execute {
            val refreshed = runCatching { PcAgentClient.fetchStreams() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val plan = currentPlan ?: return@runOnUiThread
                val latestById = refreshed.getOrNull()?.associateBy { it.sourceId }.orEmpty()
                val updatedLayers = plan.videoLayers.map { layer ->
                    val updatedStream = latestById[layer.stream.sourceId]
                    if (updatedStream == null) layer else layer.copy(stream = updatedStream)
                }
                val updatedPlan = plan.copy(videoLayers = updatedLayers)
                currentPlan = updatedPlan
                val missing = updatedPlan.videoLayers.filter {
                    it.stream.sourceId in missingSourceIds &&
                        !readySourceIds.contains(it.stream.sourceId)
                }
                val details = missing.joinToString(" · ") {
                    it.stream.displayName + ": " + TikTokOutputDiagnostics.describe(it.stream)
                }
                val refreshError = refreshed.exceptionOrNull()?.message
                showStatus(
                    "Sin primer fotograma confirmado en Android. " + details +
                        if (refreshError.isNullOrBlank()) "" else " · No se pudo actualizar el diagnóstico: " + refreshError.take(90)
                )
                missing.forEach { item ->
                    val player = videoPlayers[item.stream.sourceId]?.second ?: return@forEach
                    scheduleReconnect(item, player, "No llegó el primer fotograma")
                }
                if (readySourceIds.size < expectedVideoCount) {
                    uiHandler.postDelayed(firstFrameWatchdog, 10_000L)
                }
            }
        }
    }

    private fun scheduleReconnect(
        item: TikTokOutputLayer,
        player: ExoPlayer,
        reason: String
    ) {
        val sourceId = item.stream.sourceId
        if (isFinishing || isDestroyed || videoPlayers[sourceId]?.second !== player) return
        retryCallbacks.remove(sourceId)?.let(uiHandler::removeCallbacks)
        val attempt = ((retryAttempts[sourceId] ?: 0) + 1).coerceAtMost(8)
        retryAttempts[sourceId] = attempt
        val delayMs = minOf(15_000L, 1_000L shl (attempt - 1).coerceAtMost(4))
        showStatus(
            "Reconectando ${item.stream.displayName} (intento $attempt) en " +
                "${delayMs / 1000}s. " + reason.take(130)
        )
        val retry = Runnable {
            if (isFinishing || isDestroyed || videoPlayers[sourceId]?.second !== player) return@Runnable
            runCatching {
                player.stop()
                player.setMediaSource(
                    RtspMediaSource.Factory()
                        .setForceUseRtpTcp(true)
                        .createMediaSource(MediaItem.fromUri(item.stream.streamUrl))
                )
                player.prepare()
                player.playWhenReady = true
            }.onFailure {
                scheduleReconnect(item, player, it.message ?: "No se pudo reiniciar el receptor RTSP")
            }
        }
        retryCallbacks[sourceId] = retry
        uiHandler.postDelayed(retry, delayMs)
    }

    private fun sizePortraitCanvas(): Pair<Int, Int>? {
        val availableWidth = root.width
        val availableHeight = root.height
        if (availableWidth <= 0 || availableHeight <= 0) return null
        val ratio = SceneCanvasProfile.PORTRAIT_9_16.aspectRatio
        val width = minOf(availableWidth, (availableHeight * ratio).roundToInt()).coerceAtLeast(1)
        val height = (width / ratio).roundToInt().coerceAtLeast(1)
        canvas.layoutParams = FrameLayout.LayoutParams(width, height, Gravity.CENTER)
        return width to height
    }

    private fun addVideoLayer(
        item: TikTokOutputLayer,
        index: Int,
        canvasWidth: Int,
        canvasHeight: Int
    ) {
        val layer = item.layout
        val frame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            clipChildren = true
            clipToPadding = true
            alpha = layer.opacity
            visibility = if (layer.visible) View.VISIBLE else View.INVISIBLE
            rotation = layer.rotationDegrees.toFloat()
            elevation = (index + 1) * dp(2).toFloat()
            contentDescription = "Fuente ${item.stream.displayName}"
        }
        val playerView = layoutInflater.inflate(
            R.layout.view_tiktok_output_player,
            frame,
            false
        ) as PlayerView
        playerView.useController = false
        playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        playerView.setShutterBackgroundColor(Color.BLACK)
        playerView.setBackgroundColor(Color.BLACK)
        frame.addView(
            playerView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val player = ExoPlayer.Builder(this)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(250, 900, 100, 200)
                    .build()
            )
            .build()
        val crop = SceneCanvasCropTransformation(
            SceneCanvasProfile.PORTRAIT_9_16,
            layer
        )
        player.setVideoEffects(listOf(crop))
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build()
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onRenderedFirstFrame(
                eventTime: AnalyticsListener.EventTime,
                output: Any,
                renderTimeMs: Long
            ) {
                readySourceIds.add(item.stream.sourceId)
                retryCallbacks.remove(item.stream.sourceId)?.let(uiHandler::removeCallbacks)
                retryAttempts.remove(item.stream.sourceId)
                if (readySourceIds.size >= expectedVideoCount) {
                    uiHandler.removeCallbacks(firstFrameWatchdog)
                    status.visibility = View.GONE
                }
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_BUFFERING) {
                    showStatus("Recibiendo vídeo de la laptop…")
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val aspect = videoSize.width.toFloat() *
                        videoSize.pixelWidthHeightRatio / videoSize.height.toFloat()
                    crop.updateSourceAspectRatio(aspect)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                showStatus(
                    "Se perdió ${item.stream.displayName}: " +
                        error.errorCodeName + " · " +
                        (error.message ?: "sin detalle").take(100) + ". Reconectando…"
                )
                scheduleReconnect(
                    item,
                    player,
                    error.errorCodeName + " · " + TikTokOutputDiagnostics.describe(item.stream)
                )
            }
        })
        playerView.player = player
        player.setMediaSource(
            RtspMediaSource.Factory()
                .setForceUseRtpTcp(true)
                .createMediaSource(MediaItem.fromUri(item.stream.streamUrl))
        )
        player.prepare()
        player.playWhenReady = true
        videoPlayers[item.stream.sourceId] = playerView to player

        val params = FrameLayout.LayoutParams(
            (canvasWidth * layer.width).roundToInt().coerceAtLeast(1),
            (canvasHeight * layer.height).roundToInt().coerceAtLeast(1)
        )
        params.leftMargin = (canvasWidth * layer.x).roundToInt()
        params.topMargin = (canvasHeight * layer.y).roundToInt()
        canvas.addView(frame, params)
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveMode()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onDestroy() {
        audioPlayers.forEach { runCatching { it.close() } }
        audioPlayers.clear()
        uiHandler.removeCallbacks(firstFrameWatchdog)
        retryCallbacks.values.forEach(uiHandler::removeCallbacks)
        retryCallbacks.clear()
        retryAttempts.clear()
        videoPlayers.values.forEach { (view, player) ->
            view.player = null
            runCatching { player.stop() }
            runCatching { player.release() }
        }
        videoPlayers.clear()
        worker.shutdownNow()
        stopService(Intent(this, TikTokOutputKeepAliveService::class.java))
        super.onDestroy()
    }
}
