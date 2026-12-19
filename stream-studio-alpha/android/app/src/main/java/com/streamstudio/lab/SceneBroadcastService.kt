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
import java.io.File
import java.util.concurrent.Executors
import androidx.media3.common.util.UnstableApi
import com.pedro.library.base.StreamBase
import org.json.JSONObject

@UnstableApi
class SceneBroadcastService : Service() {

    private data class VideoInput(
        val sourceId: String,
        val kind: String,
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
        val systemVolume: Float,
        val canvasCompositions: List<SceneCanvasComposition>
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    // Preview alias only; pipelineSet owns every independent output StreamBase.
    private var stream: StreamBase? = null
    private var pipelineSet: SceneOutputPipelineSet? = null
    private var audioBus: PcmMixAudioBus? = null
    private val audioReceivers = mutableListOf<LaptopRtspAudioReceiver>()
    private var outputPreviewSurface: Surface? = null
    private val diagnosticsHistory by lazy {
        SceneDiagnosticsHistoryStore(File(filesDir, SceneDiagnosticsHistoryStore.FILE_RELATIVE_PATH))
    }
    private val diagnosticsWriter = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MultiLike-Diagnostics-IO").apply {
            priority = Thread.MIN_PRIORITY
        }
    }
    @Volatile private var diagnosticsSessionActive = false
    // Prevent a failed reset from an older queued session disabling a newer one.
    @Volatile private var diagnosticsSessionGeneration = 0L

    private val diagnosticsPoll = object : Runnable {
        override fun run() {
            val current = pipelineSet ?: return
            val snapshot = runCatching { current.diagnosticsSnapshot() }
                .getOrElse { "Diagnóstico de emisión no disponible temporalmente." }
            queueDiagnosticsSnapshot(System.currentTimeMillis(), snapshot)
            sendBroadcast(
                Intent(ACTION_DIAGNOSTICS).apply {
                    setPackage(packageName)
                    putExtra(EXTRA_DIAGNOSTICS, snapshot)
                }
            )
            if (pipelineSet === current) {
                mainHandler.postDelayed(this, DIAGNOSTICS_INTERVAL_MS)
            }
        }
    }
    private var outputPreviewAttached = false
    private var previewAttachGeneration = 0
    private var previewAttachRunnable: Runnable? = null
    private var foreground = false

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
                runCatching { audioBus?.setSourceVolume(kind, volume) }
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
        // Validate routing before allocating codec, GL or decoder resources.
        val destinations = parseBroadcastDestinations(destinationsJson, endpoint)
        val outputGroups = SceneOutputRoutingPolicy.groupDestinations(destinations)
        stopPipelineOnly()
        beginDiagnosticsSession()

        val request = parseSceneRequest(configJson)
        val compositionsByProfile = request.canvasCompositions.associateBy { it.profile }
        val videoInputsByProfile = outputGroups.associate { group ->
            val composition = compositionsByProfile[group.profile]
                ?: throw IllegalStateException("No composition exists for ${group.profile.label}.")
            val inputs = composition.layers.mapNotNull { layer ->
                val input = request.videos.firstOrNull { it.sourceId == layer.sourceId }
                    ?: return@mapNotNull null
                ScenePipelineVideoInput(input.sourceId, input.displayName, input.streamUrl, layer)
            }
            require(inputs.isNotEmpty()) { "The ${group.profile.label} canvas has no video inputs." }
            group.profile to inputs
        }

        val bus = PcmMixAudioBus()
        audioBus = bus
        bus.setSourceVolume("microphone", request.microphoneVolume)
        bus.setSourceVolume("system_audio", request.systemVolume)

        lateinit var coordinator: SceneOutputPipelineSet
        coordinator = SceneOutputPipelineSet(
            applicationContext,
            outputGroups,
            videoInputsByProfile,
            bus
        ) { message ->
            mainHandler.post {
                if (pipelineSet !== coordinator) return@post
                publishStatus(message)
                if (coordinator.allFailed) {
                    mainHandler.postDelayed({
                        if (pipelineSet === coordinator && coordinator.allFailed) stopSceneAfterFailure()
                    }, 500L)
                }
            }
        }

        coordinator.prepare()
        pipelineSet = coordinator
        stream = coordinator.previewStream
        getSharedPreferences(STATUS_PREFS, MODE_PRIVATE)
            .edit()
            .putString(STATUS_PREVIEW_PROFILE, coordinator.previewProfile.id)
            .apply()

        request.audios.forEach { input ->
            audioReceivers += LaptopRtspAudioReceiver(
                applicationContext,
                input.kind,
                input.streamUrl,
                bus
            ) { error ->
                mainHandler.post {
                    publishStatus("Audio de laptop no disponible: " + error.take(90))
                }
            }
        }

        coordinator.start()
        mainHandler.removeCallbacks(diagnosticsPoll)
        mainHandler.post(diagnosticsPoll)
        if (previewSurface != null) attachOutputPreview(previewSurface, previewWidth, previewHeight)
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
            Intent(ACTION_PREVIEW_READY).apply {
                putExtra(EXTRA_PREVIEW_PROFILE, pipelineSet?.previewProfile?.id)
                setPackage(packageName)
            }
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
        require(array.length() in 1..BroadcastDestinationPolicy.MAX_DESTINATIONS) {
            "La emisión admite entre uno y cuatro destinos."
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
            val kind = item.optString("kind", "window")
            require(kind == "window" || kind == "camera")
            videos += VideoInput(
                sourceId,
                kind,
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

        val defaultLayers = videos.map { input ->
            ScenePresetLayer(input.sourceId, input.kind, input.displayName, input.layout)
        }
        val defaultCompositions = SceneCanvasCompositionPolicy.defaultCompositions(defaultLayers)
        val suppliedCompositions = root.optString("canvasCompositions", "")
            .takeIf { it.isNotBlank() }
            ?.let(ScenePresetStore::decodeCanvasCompositionsJson)
            ?: defaultCompositions
        val suppliedByProfile = suppliedCompositions.associateBy { it.profile }

        // Exact source IDs win. A kind fallback is allowed only when unambiguous.
        val resolvedCompositions = defaultCompositions.map { defaults ->
            val saved = suppliedByProfile[defaults.profile] ?: defaults
            val resolvedLayers = videos.map { video ->
                val exact = saved.layers.firstOrNull { it.sourceId == video.sourceId }
                val fallback = saved.layers.filter { it.kind == video.kind }.singleOrNull()
                val defaultLayer = defaults.layers.first { it.sourceId == video.sourceId }
                (exact ?: fallback ?: defaultLayer).copy(
                    sourceId = video.sourceId,
                    kind = video.kind,
                    displayName = video.displayName
                )
            }
            SceneCanvasCompositionPolicy.clamp(defaults.copy(layers = resolvedLayers))
        }

        return SceneRequest(
            videos,
            audios,
            root.optDouble("microphoneVolume", 1.0).toFloat().coerceIn(0f, 1f),
            root.optDouble("systemVolume", 1.0).toFloat().coerceIn(0f, 1f),
            resolvedCompositions
        )
    }

    private fun updateLiveVideoLayer(intent: Intent) {
        if (pipelineSet == null) return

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

        val layout = SceneLayoutPolicy.clamp(
            SceneLayerLayout(
                x = x, y = y, width = width, z = 0,
                visible = visible, opacity = opacity,
                rotationDegrees = rotationDegrees, crop = crop
            )
        )
        val profile = intent.getStringExtra(EXTRA_LAYER_CANVAS_PROFILE)
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { SceneCanvasProfile.fromId(it) }.getOrNull() }
            ?: SceneCanvasProfile.LANDSCAPE_16_9
        pipelineSet?.updateLayer(sourceId, layout, profile)
    }

    private fun beginDiagnosticsSession() {
        val sessionGeneration = diagnosticsSessionGeneration + 1L
        diagnosticsSessionGeneration = sessionGeneration
        diagnosticsSessionActive = true
        val queued = runCatching {
            diagnosticsWriter.execute {
                // The single writer preserves file-operation order. The generation
                // guard prevents an old reset failure from disabling a newer session.
                sendBroadcast(Intent(ACTION_DIAGNOSTICS_HISTORY_STARTED).apply {
                    setPackage(packageName)
                })
                runCatching { diagnosticsHistory.reset() }.onFailure {
                    if (diagnosticsSessionGeneration == sessionGeneration) {
                        diagnosticsSessionActive = false
                        sendBroadcast(Intent(ACTION_DIAGNOSTICS).apply {
                            setPackage(packageName)
                            putExtra(
                                EXTRA_DIAGNOSTICS,
                                "No se pudo preparar el registro local de rendimiento."
                            )
                        })
                        sendBroadcast(Intent(ACTION_DIAGNOSTICS_HISTORY_READY).apply {
                            setPackage(packageName)
                        })
                    }
                }
            }
        }.isSuccess
        if (!queued) {
            diagnosticsSessionActive = false
            sendBroadcast(Intent(ACTION_DIAGNOSTICS_HISTORY_READY).apply {
                setPackage(packageName)
            })
        }
    }

    private fun queueDiagnosticsSnapshot(timestampMs: Long, snapshot: String) {
        if (!diagnosticsSessionActive) return
        runCatching {
            diagnosticsWriter.execute {
                runCatching { diagnosticsHistory.append(timestampMs, snapshot) }
            }
        }
    }

    /**
     * Runs after the final queued sample. The pending file is promoted only
     * after all writes complete, so the share button never exposes a partial log.
     */
    private fun finishDiagnosticsSession() {
        if (!diagnosticsSessionActive) return
        diagnosticsSessionActive = false
        runCatching {
            diagnosticsWriter.execute {
                runCatching { diagnosticsHistory.complete() }
                sendBroadcast(Intent(ACTION_DIAGNOSTICS_HISTORY_READY).apply {
                    setPackage(packageName)
                })
            }
        }.onFailure {
            sendBroadcast(Intent(ACTION_DIAGNOSTICS_HISTORY_READY).apply {
                setPackage(packageName)
            })
        }
    }

    private fun stopPipelineOnly() {
        mainHandler.removeCallbacks(diagnosticsPoll)
        sendBroadcast(
            Intent(ACTION_DIAGNOSTICS).apply {
                setPackage(packageName)
                putExtra(EXTRA_DIAGNOSTICS, "Diagnóstico de emisión · detenido.")
            }
        )
        detachOutputPreview()
        pipelineSet?.close()
        pipelineSet = null
        stream = null
        getSharedPreferences(STATUS_PREFS, MODE_PRIVATE)
            .edit()
            .remove(STATUS_PREVIEW_PROFILE)
            .apply()

        audioReceivers.forEach { runCatching { it.close() } }
        audioReceivers.clear()
        audioBus?.let { runCatching { it.close() } }
        audioBus = null
        finishDiagnosticsSession()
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

    override fun onDestroy() {
        stopPipelineOnly()
        diagnosticsWriter.shutdown()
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
        const val ACTION_DIAGNOSTICS = "com.streamstudio.lab.scene.DIAGNOSTICS"
        const val ACTION_DIAGNOSTICS_HISTORY_STARTED = "com.streamstudio.lab.scene.DIAGNOSTICS_HISTORY_STARTED"
        const val ACTION_DIAGNOSTICS_HISTORY_READY = "com.streamstudio.lab.scene.DIAGNOSTICS_HISTORY_READY"
        const val EXTRA_DIAGNOSTICS = "scene.diagnostics"
        const val EXTRA_STATUS_MESSAGE = "scene.status.message"
        const val EXTRA_ENDPOINT = "scene.rtmp.endpoint"
        const val EXTRA_DESTINATIONS_JSON = "scene.destinations.json"
        const val EXTRA_SCENE_CONFIG = "scene.config.json"
        const val EXTRA_SOURCE_KIND = "scene.audio.kind"
        const val EXTRA_VOLUME = "scene.audio.volume"
        const val EXTRA_PREVIEW_SURFACE = "scene.preview.surface"
        const val EXTRA_PREVIEW_WIDTH = "scene.preview.width"
        const val EXTRA_PREVIEW_HEIGHT = "scene.preview.height"
        const val EXTRA_PREVIEW_PROFILE = "scene.preview.profile"
        const val PREF_PREVIEW_PROFILE = "preview_profile"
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
        const val EXTRA_LAYER_CANVAS_PROFILE = "scene.layer.canvas_profile"

        private const val STATUS_PREFS = "scene-broadcast"
        private const val STATUS_TEXT = "status"
        private const val STATUS_ACTIVE = "active"
        private const val STATUS_LIVE = "live"
        private const val STATUS_PREVIEW_PROFILE = PREF_PREVIEW_PROFILE
        private const val DIAGNOSTICS_INTERVAL_MS = 3_000L
        private const val CHANNEL_ID = "multilike_scene"
        private const val NOTIFICATION_ID = 7311
        private const val STOP_REQUEST_CODE = 7312
        private const val OPEN_REQUEST_CODE = 7313
    }
}
