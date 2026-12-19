package com.streamstudio.lab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.video.NoVideoSource
import com.pedro.library.base.StreamBase
import com.pedro.library.multiple.MultiStream
import com.pedro.library.rtmp.RtmpStream
import com.pedro.library.util.streamclient.RtmpStreamClient
import org.json.JSONObject

@UnstableApi
class SceneBroadcastService : Service(), ConnectChecker {

    private data class VideoInput(
        val sourceId: String,
        val displayName: String,
        val streamUrl: String,
        val layout: SceneLayerLayout
    )

    private data class AudioInput(
        val sourceId: String,
        val kind: String,
        val displayName: String,
        val streamUrl: String
    )

    private data class SceneRequest(
        val videos: List<VideoInput>,
        val audios: List<AudioInput>,
        val microphoneVolume: Float,
        val systemVolume: Float
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var stream: StreamBase? = null
    private var streamClient: RtmpStreamClient? = null
    private var multiDestinationAdapter: RootEncoderMultiDestinationAdapter? = null
    private var multiDestinationCount = 0
    private var multiLiveCount = 0
    private var audioSource: PcmMixAudioSource? = null
    private val videoPlayers = mutableListOf<ExoPlayer>()
    private val audioReceivers = mutableListOf<LaptopRtspAudioReceiver>()
    private val surfaceFilters = mutableListOf<SceneSurfaceLayer>()
    private val surfaceFiltersBySource = mutableMapOf<String, SceneSurfaceLayer>()
    private val cropTransformationsBySource = mutableMapOf<String, SceneCropTransformation>()
    private var outputPreviewSurface: Surface? = null
    private var outputPreviewAttached = false
    private var previewAttachGeneration = 0
    private var previewAttachRunnable: Runnable? = null
    private var foreground = false
    private var reconnectAllowed = false
    private var reconnectAttempts = 0
    private var terminalFailure = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopScene()
            }
            ACTION_SET_VOLUME -> {
                val kind = intent.getStringExtra(EXTRA_SOURCE_KIND).orEmpty()
                val volume = intent.getFloatExtra(EXTRA_VOLUME, 1f)
                runCatching { audioSource?.setSourceVolume(kind, volume) }
            }
            ACTION_ATTACH_PREVIEW -> {
                val surface = readPreviewSurface(intent)
                if (surface != null) {
                    attachOutputPreview(
                        surface,
                        intent.getIntExtra(EXTRA_PREVIEW_WIDTH, 0),
                        intent.getIntExtra(EXTRA_PREVIEW_HEIGHT, 0)
                    )
                }
            }
            ACTION_DETACH_PREVIEW -> detachOutputPreview()
            ACTION_UPDATE_LAYER -> updateLiveVideoLayer(intent)
            ACTION_START -> {
                val endpoint = intent.getStringExtra(EXTRA_ENDPOINT).orEmpty()
                val config = intent.getStringExtra(EXTRA_SCENE_CONFIG).orEmpty()
                val destinationsJson = intent.getStringExtra(EXTRA_DESTINATIONS_JSON).orEmpty()
                val previewSurface = readPreviewSurface(intent)
                val previewWidth = intent.getIntExtra(EXTRA_PREVIEW_WIDTH, 0)
                val previewHeight = intent.getIntExtra(EXTRA_PREVIEW_HEIGHT, 0)
                if (!promoteToForeground()) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                try {
                    startScene(endpoint, config, previewSurface, previewWidth, previewHeight, destinationsJson)
                } catch (_: Exception) {
                    publishStatus("No se pudo preparar la escena. Revisa fuentes y destino.")
                    stopSceneAfterFailure()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun promoteToForeground(): Boolean {
        return try {
            val notification = buildNotification("Preparando el codificador de escena…")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            foreground = true
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun startScene(
        endpoint: String,
        configJson: String,
        previewSurface: Surface?,
        previewWidth: Int,
        previewHeight: Int,
        destinationsJson: String
    ) {
        // Keep destination validation independent from the encoder implementation.
        // The endpoint can contain a private stream key; never include it in logs/status.
        val destinations = parseBroadcastDestinations(destinationsJson, endpoint)
        val outputGroup = SceneOutputRoutingPolicy.requireCurrentServiceGroup(destinations)
        val useMultiDestination = outputGroup.destinations.size > 1
        stopPipelineOnly()

        val request = parseSceneRequest(configJson)
        reconnectAllowed = !useMultiDestination
        reconnectAttempts = 0
        terminalFailure = false
        multiDestinationCount = if (useMultiDestination) destinations.size else 0
        multiLiveCount = 0

        var selectedProfile: RtmpVideoProfile? = null
        for (profile in RtmpVideoProfilePolicy.candidates(outputGroup.profile)) {
            val source = PcmMixAudioSource()
            if (useMultiDestination) {
                val adapter = RootEncoderMultiDestinationAdapter(
                    applicationContext,
                    destinations,
                    NoVideoSource(),
                    source,
                    object : RootEncoderMultiDestinationAdapter.Listener {
                        override fun onDestinationStatus(status: DestinationStatus) {
                            mainHandler.post {
                                val snapshot = multiDestinationAdapter?.snapshot().orEmpty()
                                multiLiveCount = snapshot.count { it.state == DestinationState.LIVE }
                                val failed = snapshot.count { it.state == DestinationState.FAILED }
                                val connecting = snapshot.count {
                                    it.state == DestinationState.CONNECTING ||
                                        it.state == DestinationState.RETRYING
                                }
                                val message = when {
                                    multiLiveCount == multiDestinationCount ->
                                        "EN DIRECTO · $multiLiveCount/$multiDestinationCount destinos activos"
                                    multiLiveCount > 0 ->
                                        "EN DIRECTO · $multiLiveCount/$multiDestinationCount · $failed con error · $connecting conectando"
                                    else ->
                                        "Conectando destinos · $connecting pendientes · $failed con error"
                                }
                                publishStatus(message)
                            }
                        }

                        override fun onDestinationBitrate(destinationId: String, bitrateKbps: Long) {
                            // Keep aggregate status stable; destination bitrate is tracked by the adapter.
                        }
                    }
                )
                val videoReady = runCatching {
                    adapter.prepareVideo(profile.width, profile.height, profile.videoBitrate, profile.fps)
                }.getOrDefault(false)
                val audioReady = videoReady && runCatching {
                    adapter.prepareAudio(48_000, true, 128_000, false, false)
                }.getOrDefault(false)
                if (videoReady && audioReady) {
                    multiDestinationAdapter = adapter
                    stream = adapter.streamBase
                    audioSource = source
                    selectedProfile = profile
                    break
                }
                runCatching { adapter.release() }
            } else {
                val candidate = RtmpStream(applicationContext, this, NoVideoSource(), source)
                val videoReady = runCatching {
                    candidate.prepareVideo(profile.width, profile.height, profile.videoBitrate, profile.fps)
                }.getOrDefault(false)
                val audioReady = videoReady && runCatching {
                    candidate.prepareAudio(48_000, true, 128_000, false, false)
                }.getOrDefault(false)
                if (videoReady && audioReady) {
                    stream = candidate
                    audioSource = source
                    selectedProfile = profile
                    break
                }
                runCatching { candidate.release() }
            }
        }

        val profile = selectedProfile ?: throw IllegalStateException("No compatible video/audio encoder profile.")
        val current = stream ?: throw IllegalStateException("Scene encoder is missing.")
        if (!useMultiDestination) configureRtmpClient(current as RtmpStream)
        current.getGlInterface().setForceRender(true, profile.fps)

        audioSource?.setSourceVolume("microphone", request.microphoneVolume)
        audioSource?.setSourceVolume("system_audio", request.systemVolume)

        request.videos.sortedBy { it.layout.z }.forEach { input ->
            addVideoInput(current, input, profile.width, profile.height)
        }

        request.audios.forEach { input ->
            audioReceivers += LaptopRtspAudioReceiver(
                applicationContext,
                input.kind,
                input.streamUrl,
                audioSource ?: throw IllegalStateException("Audio mixer is unavailable.")
            ) { error ->
                mainHandler.post {
                    publishStatus("Audio de laptop no disponible: " + error.take(90))
                }
            }
        }

        if (useMultiDestination) {
            publishStatus("Iniciando ${destinations.size} destinos RTMP…")
            destinations.forEach { destination ->
                multiDestinationAdapter?.startDestination(destination.id)
                    ?: throw IllegalStateException("Multi-destination engine unavailable.")
            }
        } else {
            publishStatus("Enviando escena al servidor RTMP…")
            current.startStream(destinations.single().endpoint)
        }
        if (previewSurface != null) {
            attachOutputPreview(previewSurface, previewWidth, previewHeight)
        }
    }

    @Suppress("DEPRECATION")
    private fun readPreviewSurface(intent: Intent): Surface? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_PREVIEW_SURFACE, Surface::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_PREVIEW_SURFACE)
        }
    }

    private fun attachOutputPreview(surface: Surface, width: Int, height: Int) {
        detachOutputPreview()
        val current = stream
        if (current == null || !surface.isValid || width <= 0 || height <= 0) {
            runCatching { surface.release() }
            sendPreviewFailure()
            return
        }

        outputPreviewSurface = surface
        val generation = ++previewAttachGeneration
        val deadline = System.currentTimeMillis() + 5_000L
        lateinit var retry: Runnable
        retry = Runnable {
            if (generation != previewAttachGeneration || stream !== current) return@Runnable
            if (!surface.isValid) {
                previewAttachRunnable = null
                detachOutputPreview()
                sendPreviewFailure()
                return@Runnable
            }

            if (current.getGlInterface().isRunning) {
                runCatching { current.startPreview(surface, width, height) }
                    .onSuccess {
                        outputPreviewAttached = true
                        previewAttachRunnable = null
                        sendPreviewReady()
                    }
                    .onFailure {
                        previewAttachRunnable = null
                        detachOutputPreview()
                        sendPreviewFailure()
                    }
            } else if (System.currentTimeMillis() < deadline) {
                mainHandler.postDelayed(retry, 25L)
            } else {
                previewAttachRunnable = null
                detachOutputPreview()
                sendPreviewFailure()
            }
        }
        previewAttachRunnable = retry
        mainHandler.post(retry)
    }

    private fun detachOutputPreview() {
        previewAttachGeneration += 1
        previewAttachRunnable?.let(mainHandler::removeCallbacks)
        previewAttachRunnable = null
        if (outputPreviewAttached) {
            runCatching { stream?.stopPreview() }
        }
        outputPreviewAttached = false
        outputPreviewSurface?.let { surface -> runCatching { surface.release() } }
        outputPreviewSurface = null
    }

    private fun sendPreviewReady() {
        publishStatus("Monitor compuesto listo; conectando la emisión…")
        sendBroadcast(
            Intent(ACTION_PREVIEW_READY).apply { setPackage(packageName) }
        )
    }

    private fun sendPreviewFailure() {
        publishStatus("No se pudo mostrar el monitor compuesto; la emisión puede continuar.")
        sendBroadcast(
            Intent(ACTION_PREVIEW_FAILED).apply { setPackage(packageName) }
        )
    }

    private fun parseBroadcastDestinations(json: String, fallbackEndpoint: String): List<BroadcastDestination> {
        if (json.isBlank()) {
            return listOf(
                BroadcastDestination(
                    id = "primary",
                    displayName = "Destino principal",
                    endpoint = fallbackEndpoint
                )
            )
        }
        val array = org.json.JSONArray(json)
        require(array.length() in 2..BroadcastDestinationPolicy.MAX_DESTINATIONS) {
            "Multi-destination mode requires between two and four destinations."
        }
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            BroadcastDestination(
                id = item.getString("id"),
                displayName = item.getString("displayName"),
                endpoint = item.getString("endpoint"),
                outputGroupId = item.optString("outputGroupId", "program-main"),
                canvasProfileId = item.optString(
                    "canvasProfileId",
                    SceneCanvasProfile.LANDSCAPE_16_9.id
                )
            )
        }
    }

    private fun parseSceneRequest(json: String): SceneRequest {
        val root = JSONObject(json)
        val videoArray = root.optJSONArray("videos")
            ?: throw IllegalArgumentException("Video sources are missing.")
        val audioArray = root.optJSONArray("audios")
            ?: throw IllegalArgumentException("Audio sources are missing.")
        require(videoArray.length() in 1..2)
        require(audioArray.length() in 0..2)

        val videos = ArrayList<VideoInput>(videoArray.length())
        val audios = ArrayList<AudioInput>(audioArray.length())
        val seenIds = HashSet<String>()

        for (index in 0 until videoArray.length()) {
            val item = videoArray.getJSONObject(index)
            val sourceId = item.getString("sourceId")
            val streamUrl = item.getString("streamUrl")
            require(sourceId.matches(Regex("src-[0-9a-f]{20}")) && seenIds.add(sourceId))
            require(streamUrl == "rtsp://127.0.0.1:8554/" + sourceId)
            val layout = SceneLayoutPolicy.clamp(
                SceneLayerLayout(
                    x = item.optDouble("x", 0.0).toFloat(),
                    y = item.optDouble("y", 0.0).toFloat(),
                    width = item.optDouble("width", 1.0).toFloat(),
                    z = item.optInt("z", index),
                    visible = item.optBoolean("visible", true),
                    opacity = item.optDouble("opacity", 1.0).toFloat()
                        .takeIf { it.isFinite() } ?: 1f,
                    rotationDegrees = item.optInt("rotationDegrees", 0),
                    crop = SceneCropState(
                        zoom = item.optDouble("cropZoom", 1.0).toFloat(),
                        panX = item.optDouble("cropPanX", 0.0).toFloat(),
                        panY = item.optDouble("cropPanY", 0.0).toFloat()
                    )
                )
            )
            videos += VideoInput(
                sourceId,
                item.optString("displayName", "Vídeo"),
                streamUrl,
                layout
            )
        }

        for (index in 0 until audioArray.length()) {
            val item = audioArray.getJSONObject(index)
            val sourceId = item.getString("sourceId")
            val kind = item.getString("kind")
            val streamUrl = item.getString("streamUrl")
            require(sourceId.matches(Regex("src-[0-9a-f]{20}")) && seenIds.add(sourceId))
            require(kind == "microphone" || kind == "system_audio")
            require(streamUrl == "rtsp://127.0.0.1:8554/" + sourceId)
            audios += AudioInput(
                sourceId,
                kind,
                item.optString("displayName", kind),
                streamUrl
            )
        }

        return SceneRequest(
            videos,
            audios,
            root.optDouble("microphoneVolume", 1.0).toFloat().coerceIn(0f, 1f),
            root.optDouble("systemVolume", 1.0).toFloat().coerceIn(0f, 1f)
        )
    }

    private fun addVideoInput(
        current: StreamBase,
        input: VideoInput,
        outputWidth: Int,
        outputHeight: Int
    ) {
        val cropTransformation = SceneCropTransformation(input.layout.crop)
        cropTransformationsBySource[input.sourceId] = cropTransformation
        lateinit var filter: SceneSurfaceLayer
        filter = SceneSurfaceLayer { surfaceTexture ->
            mainHandler.post {
                if (terminalFailure || stream !== current) return@post
                runCatching {
                    filter.setDefaultBufferSize(outputWidth, outputHeight)
                    val surface = filter.surface ?: return@runCatching
                    var player: ExoPlayer? = null
                    try {
                        val created = ExoPlayer.Builder(applicationContext)
                            .setLoadControl(
                                DefaultLoadControl.Builder()
                                    .setBufferDurationsMs(300, 1_000, 100, 250)
                                    .build()
                            )
                            .build()
                        player = created
                        // Register ownership immediately: every later setup step may fail.
                        videoPlayers += created
                        created.volume = 0f
                        created.trackSelectionParameters = created.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                            .build()
                        created.setVideoEffects(listOf(cropTransformation))
                        created.setVideoSurface(surface)
                        signalVideoOutputResolution(created, outputWidth, outputHeight)
                        // ADB reverse carries the RTSP control/data path over the USB tunnel.
                        // Force interleaved RTP over TCP so broadcast does not depend on UDP
                        // forwarding through the USB tunnel.
                        val rtspSource = RtspMediaSource.Factory()
                            .setForceUseRtpTcp(true)
                            .createMediaSource(MediaItem.fromUri(input.streamUrl))
                        created.setMediaSource(rtspSource)
                        created.addListener(object : Player.Listener {
                            override fun onPlayerError(error: PlaybackException) {
                                publishStatus("Se perdió la señal de " + input.displayName.take(60))
                            }
                        })
                        created.prepare()
                        created.playWhenReady = true
                    } catch (error: Exception) {
                        player?.let { failedPlayer ->
                            videoPlayers.remove(failedPlayer)
                            runCatching { failedPlayer.release() }
                        }
                        if (cropTransformationsBySource[input.sourceId] === cropTransformation) {
                            cropTransformationsBySource.remove(input.sourceId)
                        }
                        throw error
                    }
                }.onFailure {
                    publishStatus("No se pudo abrir la señal de " + input.displayName.take(60))
                }
            }
        }
        val transform = SceneLayoutPolicy.spriteTransform(input.layout)
        filter.setScale(transform.scaleX * 100f, transform.scaleY * 100f)
        filter.setPosition(transform.positionX * 100f, transform.positionY * 100f)
        filter.setRotation(transform.rotationDegrees)
        filter.setAlpha(SceneLayerVisibilityPolicy.alpha(input.layout.visible, input.layout.opacity))
        surfaceFilters += filter
        surfaceFiltersBySource[input.sourceId] = filter
        current.getGlInterface().addFilter(filter.render)
    }

    /**
     * Media3 requires the direct Surface output size to be sent to its video
     * renderer after setVideoEffects(). Cropping preserves these dimensions.
     */
    private fun signalVideoOutputResolution(player: ExoPlayer, width: Int, height: Int) {
        val outputSize = Size(width.coerceAtLeast(1), height.coerceAtLeast(1))
        for (index in 0 until player.rendererCount) {
            if (player.getRendererType(index) == C.TRACK_TYPE_VIDEO) {
                player.createMessage(player.getRenderer(index))
                    .setType(Renderer.MSG_SET_VIDEO_OUTPUT_RESOLUTION)
                    .setPayload(outputSize)
                    .send()
            }
        }
    }

    private fun updateLiveVideoLayer(intent: Intent) {
        val current = stream ?: return
        if (!current.isStreaming) return

        val sourceId = intent.getStringExtra(EXTRA_LAYER_SOURCE_ID).orEmpty()
        if (!sourceId.matches(Regex("src-[0-9a-f]{20}"))) return

        val x = intent.getFloatExtra(EXTRA_LAYER_X, Float.NaN)
        val y = intent.getFloatExtra(EXTRA_LAYER_Y, Float.NaN)
        val width = intent.getFloatExtra(EXTRA_LAYER_WIDTH, Float.NaN)
        val visible = intent.getBooleanExtra(EXTRA_LAYER_VISIBLE, true)
        val opacity = intent.getFloatExtra(EXTRA_LAYER_OPACITY, 1f)
        val rotationDegrees = intent.getIntExtra(EXTRA_LAYER_ROTATION, 0)
        val crop = SceneCropState(
            zoom = intent.getFloatExtra(EXTRA_LAYER_CROP_ZOOM, 1f),
            panX = intent.getFloatExtra(EXTRA_LAYER_CROP_PAN_X, 0f),
            panY = intent.getFloatExtra(EXTRA_LAYER_CROP_PAN_Y, 0f)
        )
        if (!x.isFinite() || !y.isFinite() || !width.isFinite() || !opacity.isFinite()) return

        val filter = surfaceFiltersBySource[sourceId] ?: return
        val layout = SceneLayoutPolicy.clamp(
            SceneLayerLayout(
                x = x, y = y, width = width, z = 0,
                visible = visible,
                opacity = opacity,
                rotationDegrees = rotationDegrees,
                crop = crop
            )
        )
        val transform = SceneLayoutPolicy.spriteTransform(layout)
        // Update the existing sprite transform. Recreating it would replace its
        // SurfaceTexture and interrupt the RTSP decoder.
        filter.setScale(transform.scaleX * 100f, transform.scaleY * 100f)
        filter.setPosition(transform.positionX * 100f, transform.positionY * 100f)
        filter.setRotation(transform.rotationDegrees)
        filter.setAlpha(SceneLayerVisibilityPolicy.alpha(layout.visible, layout.opacity))
        cropTransformationsBySource[sourceId]?.update(layout.crop)
    }

    private fun configureRtmpClient(current: RtmpStream) {
        streamClient = current.getStreamClient() as? RtmpStreamClient
            ?: throw IllegalStateException("RTMP client unavailable.")
        streamClient?.apply {
            setReTries(RtmpRetryPolicy.MAX_ATTEMPTS)
            shouldFailOnRead(true)
            shouldSendPings(true)
            setSocketTimeout(5_000)
        }
    }

    private fun stopPipelineOnly() {
        detachOutputPreview()
        reconnectAllowed = false
        reconnectAttempts = 0
        videoPlayers.forEach { player ->
            runCatching { player.stop() }
            runCatching { player.release() }
        }
        videoPlayers.clear()
        audioReceivers.forEach { runCatching { it.close() } }
        audioReceivers.clear()
        surfaceFilters.clear()
        surfaceFiltersBySource.clear()
        cropTransformationsBySource.clear()
        multiDestinationAdapter?.let { adapter -> runCatching { adapter.release() } }
        multiDestinationAdapter = null
        if (stream != null && stream !is MultiStream) {
            runCatching { stream?.stopStream() }
            runCatching { stream?.release() }
        }
        stream = null
        streamClient = null
        audioSource = null
        multiDestinationCount = 0
        multiLiveCount = 0
    }

    private fun stopScene() {
        stopPipelineOnly()
        publishStatus("Emisión detenida")
        stopForegroundSession()
        markInactive()
        stopSelf()
    }

    private fun stopSceneAfterFailure() {
        stopPipelineOnly()
        stopForegroundSession()
        markInactive()
        stopSelf()
    }

    private fun publishStatus(message: String) {
        getSharedPreferences(STATUS_PREFS, MODE_PRIVATE).edit()
            .putString(STATUS_TEXT, message)
            .putBoolean(STATUS_ACTIVE, foreground)
            .putBoolean(STATUS_LIVE, message.startsWith("EN DIRECTO"))
            .apply()

        sendBroadcast(
            Intent(ACTION_STATUS).apply {
                setPackage(packageName)
                putExtra(EXTRA_STATUS_MESSAGE, message)
            }
        )
        if (foreground) {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(message))
        }
    }

    private fun markInactive() {
        val preferences = getSharedPreferences(STATUS_PREFS, MODE_PRIVATE)
        val previous = preferences.getString(STATUS_TEXT, "").orEmpty()
        val finalMessage = if (previous.startsWith("EN DIRECTO")) {
            "Emisión finalizada"
        } else {
            previous.ifBlank { "Emisión detenida" }
        }
        preferences.edit()
            .putString(STATUS_TEXT, finalMessage)
            .putBoolean(STATUS_ACTIVE, false)
            .putBoolean(STATUS_LIVE, false)
            .apply()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Emisión de escena",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Estado de la escena de laptop emitida por MultiLike Studio."
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val stopIntent = Intent(this, SceneBroadcastService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this,
            STOP_REQUEST_CODE,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = Intent(this, SceneEditorActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            OPEN_REQUEST_CODE,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_multilike)
            .setContentTitle("MultiLike Studio")
            .setContentText(message.take(100))
            .setContentIntent(openPendingIntent)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, "Detener", stopPendingIntent)
            .build()
    }

    private fun stopForegroundSession() {
        if (!foreground) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
    }

    override fun onConnectionStarted(url: String) {
        publishStatus("Conectando escena al servidor…")
    }

    override fun onConnectionSuccess() {
        reconnectAttempts = 0
        terminalFailure = false
        streamClient?.setReTries(RtmpRetryPolicy.MAX_ATTEMPTS)
        publishStatus("EN DIRECTO · Escena de laptop activa")
    }

    override fun onConnectionFailed(reason: String) {
        if (!reconnectAllowed) return
        if (RtmpRetryPolicy.isRetryable(reason)) {
            val delayMs = RtmpRetryPolicy.delayMs(reconnectAttempts)
            val scheduled = runCatching { streamClient?.reTry(delayMs, reason) == true }.getOrDefault(false)
            if (scheduled) {
                reconnectAttempts = (reconnectAttempts + 1).coerceAtMost(RtmpRetryPolicy.MAX_ATTEMPTS)
                publishStatus(
                    "Conexión interrumpida · reintento " + reconnectAttempts + "/" +
                        RtmpRetryPolicy.MAX_ATTEMPTS + " en " + delayMs / 1000L + "s"
                )
                return
            }
        }
        terminalFailure = true
        reconnectAllowed = false
        publishStatus("No se pudo conectar. Revisa la clave y el destino.")
        mainHandler.postDelayed({ stopSceneAfterFailure() }, 500)
    }

    override fun onDisconnect() {
        if (!terminalFailure && reconnectAllowed) {
            publishStatus("Desconectado del servidor.")
            mainHandler.postDelayed({ stopSceneAfterFailure() }, 500)
        }
    }

    override fun onAuthError() {
        terminalFailure = true
        reconnectAllowed = false
        publishStatus("El servidor rechazó la clave de transmisión.")
        mainHandler.postDelayed({ stopSceneAfterFailure() }, 500)
    }

    override fun onAuthSuccess() {
        publishStatus("Autenticación RTMP aceptada…")
    }

    override fun onNewBitrate(bitrate: Long) {
        publishStatus("EN DIRECTO · " + (bitrate / 1000L).coerceAtLeast(0L) + " kbps")
    }

    override fun onDestroy() {
        stopPipelineOnly()
        stopForegroundSession()
        markInactive()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.streamstudio.lab.scene.START"
        const val ACTION_STOP = "com.streamstudio.lab.scene.STOP"
        const val ACTION_SET_VOLUME = "com.streamstudio.lab.scene.SET_VOLUME"
        const val ACTION_ATTACH_PREVIEW = "com.streamstudio.lab.scene.ATTACH_PREVIEW"
        const val ACTION_DETACH_PREVIEW = "com.streamstudio.lab.scene.DETACH_PREVIEW"
        const val ACTION_UPDATE_LAYER = "com.streamstudio.lab.scene.UPDATE_LAYER"
        const val ACTION_STATUS = "com.streamstudio.lab.scene.STATUS"
        const val ACTION_PREVIEW_READY = "com.streamstudio.lab.scene.PREVIEW_READY"
        const val ACTION_PREVIEW_FAILED = "com.streamstudio.lab.scene.PREVIEW_FAILED"
        const val EXTRA_STATUS_MESSAGE = "scene.status.message"
        const val EXTRA_ENDPOINT = "scene.rtmp.endpoint"
        const val EXTRA_DESTINATIONS_JSON = "scene.destinations.json"
        const val EXTRA_SCENE_CONFIG = "scene.config.json"
        const val EXTRA_SOURCE_KIND = "scene.audio.kind"
        const val EXTRA_VOLUME = "scene.audio.volume"
        const val EXTRA_PREVIEW_SURFACE = "scene.preview.surface"
        const val EXTRA_PREVIEW_WIDTH = "scene.preview.width"
        const val EXTRA_PREVIEW_HEIGHT = "scene.preview.height"
        const val EXTRA_LAYER_SOURCE_ID = "scene.layer.source_id"
        const val EXTRA_LAYER_X = "scene.layer.x"
        const val EXTRA_LAYER_Y = "scene.layer.y"
        const val EXTRA_LAYER_WIDTH = "scene.layer.width"
        const val EXTRA_LAYER_VISIBLE = "scene.layer.visible"
        const val EXTRA_LAYER_OPACITY = "scene.layer.opacity"
        const val EXTRA_LAYER_ROTATION = "scene.layer.rotation"
        const val EXTRA_LAYER_CROP_ZOOM = "scene.layer.crop.zoom"
        const val EXTRA_LAYER_CROP_PAN_X = "scene.layer.crop.pan_x"
        const val EXTRA_LAYER_CROP_PAN_Y = "scene.layer.crop.pan_y"

        private const val STATUS_PREFS = "scene-broadcast"
        private const val STATUS_TEXT = "status"
        private const val STATUS_ACTIVE = "active"
        private const val STATUS_LIVE = "live"
        private const val CHANNEL_ID = "multilike_scene"
        private const val NOTIFICATION_ID = 7311
        private const val STOP_REQUEST_CODE = 7312
        private const val OPEN_REQUEST_CODE = 7313
    }
}
