package com.streamstudio.lab

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.SurfaceView
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.audio.MixAudioSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.input.sources.video.ScreenSource
import com.pedro.library.rtmp.RtmpStream
import com.pedro.library.util.streamclient.RtmpStreamClient

/**
 * Owns the camera, microphone and RTMP encoder independently of the Activity.
 * The service is promoted to foreground only after the user explicitly starts a stream.
 */
class RtmpCameraStreamService : Service(), ConnectChecker {

    enum class UiState { READY, CONNECTING, LIVE, WARNING, ERROR, STOPPED }

    interface Listener {
        fun onStatus(message: String, state: UiState)
        fun onBitrate(kbps: Long)
        fun onStreamStateChanged(ready: Boolean, streaming: Boolean)
        fun onCaptureSourceChanged(screenCapture: Boolean, mixedAudio: Boolean)
    }

    inner class LocalBinder : Binder() {
        fun getService(): RtmpCameraStreamService = this@RtmpCameraStreamService
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var listener: Listener? = null
    private var stream: RtmpStream? = null
    private var rtmpStreamClient: RtmpStreamClient? = null
    private var reconnectAllowed = false
    private var terminalConnectionFailure = false
    private var terminalFailureMessage: String? = null
    private var reconnectAttempts = 0
    private var activeVideoProfile: RtmpVideoProfile? = null
    private var cameraSource: Camera2Source? = null
    private var screenSource: ScreenSource? = null
    private var mixAudioSource: MixAudioSource? = null
    private var activeProjection: MediaProjection? = null
    private var serviceProjectionCallback: MediaProjection.Callback? = null
    private var projectionStoppedHandled = false
    private var usingScreenCapture = false
    private var usingMixedAudio = false
    private var studioVisible = false
    private var prepared = false
    private var foreground = false
    private var lastStatus = "Preparando cámara…"
    private var lastUiState = UiState.WARNING
    private var lastBitrateKbps = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAndRelease()
                return START_NOT_STICKY
            }
            ACTION_ENABLE_SCREEN_CAPTURE -> {
                val resultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, 0)
                val resultData = intent.projectionResultData()
                if (resultData == null || resultCode != android.app.Activity.RESULT_OK) {
                    publishStatus("No se recibió el permiso de captura de pantalla.", UiState.ERROR)
                    return START_NOT_STICKY
                }
                startScreenCapture(resultCode, resultData)
            }
            ACTION_START -> {
                val endpoint = intent.getStringExtra(EXTRA_ENDPOINT)?.trim().orEmpty()
                if (endpoint.isBlank()) {
                    publishStatus("No se recibió un destino RTMP válido.", UiState.ERROR)
                    stopForegroundSession()
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (!promoteToForeground(screenCapture = usingScreenCapture)) {
                    publishStatus("Android no permitió iniciar el servicio de emisión.", UiState.ERROR)
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (!initializeStream()) {
                    updateNotification("No se pudo preparar la cámara o el micrófono.")
                    stopForegroundSession()
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                startStreamInternal(endpoint)
            }
        }
        return START_NOT_STICKY
    }

    fun setListener(value: Listener?) {
        listener = value
        value?.let { target ->
            mainHandler.post {
                if (listener === target) {
                    target.onStatus(lastStatus, lastUiState)
                    target.onBitrate(lastBitrateKbps)
                    target.onStreamStateChanged(prepared, stream?.isStreaming == true)
                    target.onCaptureSourceChanged(usingScreenCapture, usingMixedAudio)
                }
            }
        }
    }

    fun isReady(): Boolean = prepared

    fun isStreaming(): Boolean = stream?.isStreaming == true

    fun setStudioVisible(visible: Boolean) {
        studioVisible = visible
    }

    fun attachPreview(surfaceView: SurfaceView) {
        if (!initializeStream()) return
        val current = stream ?: return
        if (current.isOnPreview) return
        try {
            current.startPreview(surfaceView, true)
            publishStatus("Cámara lista. Configura el servidor para emitir.", UiState.READY)
            publishStreamState()
        } catch (_: SecurityException) {
            publishStatus("No hay permiso para acceder a la cámara.", UiState.ERROR)
        } catch (_: Exception) {
            publishStatus("No se pudo iniciar la vista previa de la cámara.", UiState.ERROR)
        }
    }

    fun switchCamera() {
        if (usingScreenCapture) {
            switchToCamera()
            return
        }
        try {
            cameraSource?.switchCamera()
        } catch (_: Exception) {
            publishStatus("No se pudo cambiar de cámara.", UiState.ERROR)
        }
    }

    fun switchToCamera() {
        val current = stream ?: return
        if (!usingScreenCapture) return
        try {
            if (usingMixedAudio) {
                current.changeAudioSource(MicrophoneSource())
                mixAudioSource = null
                usingMixedAudio = false
            }
            val source = Camera2Source(applicationContext)
            current.changeVideoSource(source)
            cameraSource = source
            clearProjectionState(stopProjection = true)
            if (current.isStreaming) promoteToForeground(screenCapture = false)
            else stopForegroundSession()
            publishStatus("Volviste a la cámara del teléfono.", UiState.READY)
            publishStreamState()
        } catch (_: SecurityException) {
            publishStatus("Android bloqueó el acceso a la cámara.", UiState.ERROR)
        } catch (_: Exception) {
            publishStatus("No se pudo volver a la cámara. Detén y reinicia la emisión.", UiState.ERROR)
        }
    }

    private fun clearProjectionState(stopProjection: Boolean) {
        projectionStoppedHandled = true
        val projection = activeProjection
        val callback = serviceProjectionCallback
        activeProjection = null
        serviceProjectionCallback = null
        if (projection != null && callback != null) {
            try {
                projection.unregisterCallback(callback)
            } catch (_: Exception) {
                // The projection may already be stopped by Android.
            }
        }
        screenSource = null
        mixAudioSource = null
        usingScreenCapture = false
        usingMixedAudio = false
        if (stopProjection) {
            try {
                projection?.stop()
            } catch (_: Exception) {
                // Android may have already stopped the projection.
            }
        }
        publishCaptureSourceChanged()
    }

    private fun startScreenCapture(resultCode: Int, resultData: Intent) {
        if (Build.VERSION.SDK_INT < 21) {
            publishStatus("La captura de pantalla requiere Android 5 o superior.", UiState.ERROR)
            return
        }
        if (usingScreenCapture || activeProjection != null) {
            publishStatus("La captura de pantalla ya está activa.", UiState.WARNING)
            return
        }
        val wasForeground = foreground
        if (!promoteToForeground(screenCapture = true, cameraAlsoActive = true)) {
            publishStatus("Android no permitió iniciar el servicio de captura.", UiState.ERROR)
            return
        }
        var projection: MediaProjection? = null
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val acquiredProjection = manager.getMediaProjection(resultCode, resultData)
            projection = acquiredProjection
            activeProjection = acquiredProjection
            val serviceCallback = object : MediaProjection.Callback() {
                override fun onStop() {
                    mainHandler.post { handleProjectionStopped() }
                }
            }
            acquiredProjection.registerCallback(serviceCallback, mainHandler)
            serviceProjectionCallback = serviceCallback
            val sourceCallback = object : MediaProjection.Callback() {
                override fun onStop() {
                    mainHandler.post { handleProjectionStopped() }
                }
            }
            val audioProjectionCallback = object : MediaProjection.Callback() {
                override fun onStop() {
                    mainHandler.post { handleProjectionStopped() }
                }
            }
            val source = ScreenSource(applicationContext, acquiredProjection, sourceCallback)
            val current = stream ?: run {
                if (!initializeStream()) throw IllegalStateException("No se pudo preparar el motor de emisión.")
                stream ?: throw IllegalStateException("El motor de emisión no está disponible.")
            }
            activeProjection = acquiredProjection
            screenSource = source
            usingScreenCapture = true
            projectionStoppedHandled = false
            current.changeVideoSource(source)

            var audioMessage = "Audio desde micrófono"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    val mixedSource = MixAudioSource(acquiredProjection, audioProjectionCallback)
                    current.changeAudioSource(mixedSource)
                    mixAudioSource = mixedSource
                    usingMixedAudio = true
                    audioMessage = "Audio de juego compatible + micrófono"
                } catch (_: Exception) {
                    // Keep screen video available and retain the existing mic input when
                    // Android or the source app blocks playback capture.
                    mixAudioSource = null
                    usingMixedAudio = false
                }
            }

            // The camera is no longer the active video source after the hand-off.
            promoteToForeground(screenCapture = true, cameraAlsoActive = false)
            publishStatus("Captura de pantalla activa. $audioMessage.", UiState.READY)
            publishCaptureSourceChanged()
            publishStreamState()
        } catch (_: SecurityException) {
            cleanupFailedScreenCapture(projection, wasForeground)
            publishStatus("Android rechazó el permiso o la sesión de captura.", UiState.ERROR)
        } catch (_: Exception) {
            cleanupFailedScreenCapture(projection, wasForeground)
            publishStatus("No se pudo iniciar la captura de pantalla. Vuelve a intentarlo.", UiState.ERROR)
        }
    }

    private fun cleanupFailedScreenCapture(projection: MediaProjection?, wasForeground: Boolean) {
        val current = stream
        try {
            if (usingMixedAudio) current?.changeAudioSource(MicrophoneSource())
            if (usingScreenCapture && current != null) {
                val camera = Camera2Source(applicationContext)
                current.changeVideoSource(camera)
                cameraSource = camera
            }
        } catch (_: Exception) {
            try {
                current?.release()
            } catch (_: Exception) {
                // Keep failed capture setup cleanup best-effort.
            }
            stream = null
            rtmpStreamClient = null
            cameraSource = null
            prepared = false
        } finally {
            if (activeProjection != null || serviceProjectionCallback != null) {
                clearProjectionState(stopProjection = true)
            } else {
                try {
                    projection?.stop()
                } catch (_: Exception) {
                    // The token may already have been revoked.
                }
                screenSource = null
                mixAudioSource = null
                usingScreenCapture = false
                usingMixedAudio = false
                publishCaptureSourceChanged()
            }
            if (wasForeground) promoteToForeground(screenCapture = false)
            else stopForegroundSession()
        }
    }

    private fun handleProjectionStopped() {
        if (projectionStoppedHandled || !usingScreenCapture) return
        projectionStoppedHandled = true
        serviceProjectionCallback = null // This callback is currently being dispatched by Android.
        reconnectAllowed = false
        terminalConnectionFailure = false
        terminalFailureMessage = null
        reconnectAttempts = 0
        val current = stream
        val previewWasAttached = studioVisible && current?.isOnPreview == true
        try {
            // Stop the network output first. A system-revoked screen share must never
            // switch to camera while the RTMP destination is still receiving frames.
            if (current?.isStreaming == true) current.stopStream()
            if (current != null && previewWasAttached) {
                if (usingMixedAudio) current.changeAudioSource(MicrophoneSource())
                val source = Camera2Source(applicationContext)
                current.changeVideoSource(source)
                cameraSource = source
                screenSource = null
                mixAudioSource = null
                usingMixedAudio = false
                activeProjection = null // Android already stopped this projection.
                usingScreenCapture = false
                prepared = true
                lastBitrateKbps = 0L
                publishBitrate()
                stopForegroundSession()
                publishStatus("La captura terminó. Emisión detenida; cámara lista para continuar.", UiState.WARNING)
                publishCaptureSourceChanged()
                publishStreamState()
                stopSelf()
                return
            }
            current?.release()
        } catch (_: Exception) {
            try {
                current?.release()
            } catch (_: Exception) {
                // Keep shutdown best-effort after system revocation.
            }
            stream = null
            cameraSource = null
            prepared = false
        }
        stream = null
        rtmpStreamClient = null
        reconnectAllowed = false
        reconnectAttempts = 0
        cameraSource = null
        screenSource = null
        mixAudioSource = null
        activeProjection = null
        usingScreenCapture = false
        usingMixedAudio = false
        prepared = false
        lastBitrateKbps = 0L
        publishBitrate()
        publishCaptureSourceChanged()
        publishStreamState()
        stopForegroundSession()
        publishStatus("La captura de pantalla terminó y se liberaron los recursos.", UiState.STOPPED)
        stopSelf()
    }

    private fun publishCaptureSourceChanged() {
        val active = usingScreenCapture
        val mixedAudio = usingMixedAudio
        mainHandler.post { listener?.onCaptureSourceChanged(active, mixedAudio) }
    }

    private fun Intent.projectionResultData(): Intent? {
        return if (Build.VERSION.SDK_INT >= 33) {
            getParcelableExtra(EXTRA_PROJECTION_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(EXTRA_PROJECTION_RESULT_DATA)
        }
    }

    fun stopStreamFromActivity() {
        reconnectAllowed = false
        terminalConnectionFailure = false
        terminalFailureMessage = null
        reconnectAttempts = 0
        val current = stream
        val previewWasAttached = studioVisible && current?.isOnPreview == true
        try {
            if (current?.isStreaming == true) current.stopStream()
            if (usingScreenCapture) {
                if (current != null && previewWasAttached) {
                    if (usingMixedAudio) current.changeAudioSource(MicrophoneSource())
                    val source = Camera2Source(applicationContext)
                    current.changeVideoSource(source)
                    cameraSource = source
                } else {
                    current?.release()
                    stream = null
                    cameraSource = null
                    prepared = false
                }
                clearProjectionState(stopProjection = true)
            }
            publishStatus("Emisión detenida", UiState.STOPPED)
        } catch (_: Exception) {
            try {
                current?.release()
            } catch (_: Exception) {
                // Keep shutdown best-effort if the encoder is already in an error state.
            }
            stream = null
            cameraSource = null
            prepared = false
            if (usingScreenCapture) clearProjectionState(stopProjection = true)
            publishStatus("No se pudo detener limpiamente la emisión. Se liberó el motor.", UiState.ERROR)
        } finally {
            lastBitrateKbps = 0L
            publishBitrate()
            publishStreamState()
            stopForegroundSession()
            stopSelf()
        }
    }

    private fun initializeStream(): Boolean {
        if (prepared && stream != null) return true
        if (
            checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            publishStatus("Se necesitan permisos de cámara y micrófono.", UiState.ERROR)
            return false
        }

        var preparedCandidate: RtmpStream? = null
        var preparedSource: Camera2Source? = null
        var preparedClient: RtmpStreamClient? = null
        var selectedProfile: RtmpVideoProfile? = null

        for (profile in RtmpVideoProfilePolicy.candidates()) {
            var candidate: RtmpStream? = null
            try {
                val source = Camera2Source(applicationContext)
                candidate = RtmpStream(applicationContext, this, source, MicrophoneSource())
                val videoReady = candidate.prepareVideo(
                    profile.width,
                    profile.height,
                    profile.videoBitrate,
                    profile.fps
                )
                if (!videoReady) {
                    candidate.release()
                    continue
                }

                if (!candidate.prepareAudio(
                        AUDIO_SAMPLE_RATE,
                        true,
                        AUDIO_BITRATE,
                        echoCanceler = true,
                        noiseSuppressor = true
                    )) {
                    candidate.release()
                    publishStatus("No se pudo preparar el codificador de audio.", UiState.ERROR)
                    return false
                }

                val streamClient = candidate.getStreamClient() as? RtmpStreamClient
                    ?: throw IllegalStateException("El cliente RTMP no está disponible.")
                streamClient.setLogs(false)
                streamClient.setReTries(RtmpRetryPolicy.MAX_ATTEMPTS)
                streamClient.shouldFailOnRead(true)
                streamClient.shouldSendPings(true)
                streamClient.setSocketTimeout(RTMP_SOCKET_TIMEOUT_MS)

                preparedCandidate = candidate
                preparedSource = source
                preparedClient = streamClient
                selectedProfile = profile
                break
            } catch (_: SecurityException) {
                candidate?.release()
                publishStatus("Permiso de cámara o micrófono denegado.", UiState.ERROR)
                return false
            } catch (_: Exception) {
                try {
                    candidate?.release()
                } catch (_: Exception) {
                    // Release a failed encoder attempt before trying a lighter profile.
                }
            }
        }

        val finalCandidate = preparedCandidate
        val finalSource = preparedSource
        val finalClient = preparedClient
        val finalProfile = selectedProfile
        if (finalCandidate == null || finalSource == null || finalClient == null || finalProfile == null) {
            activeVideoProfile = null
            publishStatus(
                "No se pudo preparar video. Se probaron 720p, 540p, 480p y 360p.",
                UiState.ERROR
            )
            publishStreamState()
            return false
        }

        stream = finalCandidate
        rtmpStreamClient = finalClient
        cameraSource = finalSource
        activeVideoProfile = finalProfile
        prepared = true
        publishStatus(
            "Cámara lista · ${finalProfile.label} (${finalProfile.width}×${finalProfile.height} a ${finalProfile.fps} fps).",
            UiState.READY
        )
        publishStreamState()
        return true
    }


    private fun startStreamInternal(endpoint: String) {
        val current = stream ?: return
        if (current.isStreaming) {
            publishStatus("Ya hay una conexión en curso. Deténla antes de volver a iniciar.", UiState.WARNING)
            publishStreamState()
            return
        }
        try {
            reconnectAllowed = true
            terminalConnectionFailure = false
            terminalFailureMessage = null
            reconnectAttempts = 0
            rtmpStreamClient?.setReTries(RtmpRetryPolicy.MAX_ATTEMPTS)
            lastBitrateKbps = 0L
            publishBitrate()
            val profileLabel = activeVideoProfile?.let { " · ${it.label}" }.orEmpty()
            publishStatus("Conectando al servidor$profileLabel…", UiState.CONNECTING)
            updateNotification("Conectando al servidor$profileLabel…")
            current.startStream(endpoint)
            publishStreamState()
        } catch (_: SecurityException) {
            finishAfterReconnectFailure("Android bloqueó el acceso a cámara o micrófono.")
        } catch (_: Exception) {
            finishAfterReconnectFailure("No se pudo iniciar la emisión. Revisa el destino y el perfil.")
        }
    }

    private fun promoteToForeground(
        screenCapture: Boolean = false,
        cameraAlsoActive: Boolean = false
    ): Boolean {
        return try {
            val notification = buildNotification(
                if (screenCapture) "Preparando captura de pantalla…" else "Preparando emisión…"
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                if (screenCapture) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                if (!screenCapture || cameraAlsoActive) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                startForeground(NOTIFICATION_ID, notification, types)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // API 29 supports MediaProjection FGS, but camera/microphone types are API 30+.
                // Pass an explicit type so the manifest's full union is not selected implicitly.
                val types = if (screenCapture) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                } else {
                    0
                }
                startForeground(NOTIFICATION_ID, notification, types)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            foreground = true
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Emisión en directo",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Estado de la transmisión de MultiLike Studio."
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val stopIntent = Intent(this, RtmpCameraStreamService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            STOP_REQUEST_CODE,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = Intent(this, RtmpStudioActivity::class.java).apply {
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
            .setContentText(message)
            .setContentIntent(openPendingIntent)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, "Detener", stopPendingIntent)
            .build()
    }

    private fun updateNotification(message: String) {
        if (!foreground) return
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(message))
    }

    private fun stopForegroundSession() {
        if (!foreground) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
    }

    private fun stopAndRelease() {
        reconnectAllowed = false
        terminalConnectionFailure = false
        terminalFailureMessage = null
        reconnectAttempts = 0
        val current = stream
        val previewWasAttached = studioVisible && current?.isOnPreview == true
        try {
            if (current?.isStreaming == true) current.stopStream()
            if (usingScreenCapture && current != null && previewWasAttached) {
                if (usingMixedAudio) current.changeAudioSource(MicrophoneSource())
                val source = Camera2Source(applicationContext)
                current.changeVideoSource(source)
                cameraSource = source
                clearProjectionState(stopProjection = true)
            } else if (!previewWasAttached) {
                current?.release()
                stream = null
                cameraSource = null
                prepared = false
                if (usingScreenCapture) clearProjectionState(stopProjection = true)
            }
            // If the studio is visible, leave a camera preview ready; never leave a screen
            // projection running after an explicit Stop action.
        } catch (_: Exception) {
            try {
                current?.release()
            } catch (_: Exception) {
                // Best-effort release during an explicit stop request.
            }
            stream = null
            cameraSource = null
            prepared = false
            if (usingScreenCapture) clearProjectionState(stopProjection = true)
        } finally {
            publishStatus("Emisión detenida", UiState.STOPPED)
            lastBitrateKbps = 0L
            publishBitrate()
            publishStreamState()
            stopForegroundSession()
            stopSelf()
        }
    }

    private fun publishStatus(message: String, state: UiState) {
        lastStatus = message
        lastUiState = state
        mainHandler.post { listener?.onStatus(message, state) }
        if (foreground) updateNotification(notificationMessage(message, state))
    }

    private fun notificationMessage(message: String, state: UiState): String =
        when (state) {
            UiState.LIVE -> if (usingScreenCapture) {
                if (usingMixedAudio) "En directo · Pantalla, juego y micrófono"
                else "En directo · Pantalla y micrófono"
            } else {
                "En directo · Cámara y micrófono activos"
            }
            UiState.CONNECTING -> message
            UiState.ERROR -> "Problema de emisión · Abre la app para revisar"
            UiState.WARNING -> message
            UiState.READY -> if (usingScreenCapture) {
                if (usingMixedAudio) "Compartiendo pantalla · juego + micrófono"
                else "Compartiendo pantalla · micrófono"
            } else "Cámara preparada"
            UiState.STOPPED -> "Emisión detenida"
        }

    private fun publishBitrate() {
        val value = lastBitrateKbps
        mainHandler.post { listener?.onBitrate(value) }
    }

    private fun publishStreamState() {
        val ready = prepared
        val active = stream?.isStreaming == true
        mainHandler.post { listener?.onStreamStateChanged(ready, active) }
    }

    override fun onConnectionStarted(url: String) {
        // Never expose or log the URL because it may contain the private stream key.
        val message = if (reconnectAttempts > 0) {
            "Reconectando al servidor (${reconnectAttempts}/${RtmpRetryPolicy.MAX_ATTEMPTS})…"
        } else {
            "Conectando al servidor…"
        }
        publishStatus(message, UiState.CONNECTING)
    }

    override fun onConnectionSuccess() {
        reconnectAttempts = 0
        terminalConnectionFailure = false
        terminalFailureMessage = null
        rtmpStreamClient?.setReTries(RtmpRetryPolicy.MAX_ATTEMPTS)
        publishStatus("Conexión RTMP activa", UiState.LIVE)
        publishStreamState()
    }

    override fun onConnectionFailed(reason: String) {
        // Never pass provider messages to UI or logs; they can contain server details.
        if (!reconnectAllowed) return
        if (RtmpRetryPolicy.isRetryable(reason)) {
            val delayMs = RtmpRetryPolicy.delayMs(reconnectAttempts)
            val retryScheduled = try {
                rtmpStreamClient?.reTry(delayMs, reason) == true
            } catch (_: Exception) {
                false
            }
            if (retryScheduled) {
                reconnectAttempts = (reconnectAttempts + 1).coerceAtMost(RtmpRetryPolicy.MAX_ATTEMPTS)
                publishStatus(
                    "Conexión interrumpida. Reintento ${reconnectAttempts}/${RtmpRetryPolicy.MAX_ATTEMPTS} en ${delayMs / 1000}s…",
                    UiState.CONNECTING
                )
                publishStreamState()
                return
            }
        }
        finishAfterReconnectFailure()
    }

    private fun finishAfterReconnectFailure(
        message: String = "No se pudo restablecer la conexión. Revisa tu red y vuelve a iniciar."
    ) {
        reconnectAllowed = false
        terminalConnectionFailure = true
        terminalFailureMessage = message
        val current = stream
        try {
            if (usingScreenCapture) {
                val previewWasAttached = studioVisible && current?.isOnPreview == true
                if (previewWasAttached && current != null) {
                    if (usingMixedAudio) current.changeAudioSource(MicrophoneSource())
                    val camera = Camera2Source(applicationContext)
                    current.changeVideoSource(camera)
                    cameraSource = camera
                    clearProjectionState(stopProjection = true)
                } else {
                    current?.release()
                    stream = null
                    rtmpStreamClient = null
                    cameraSource = null
                    prepared = false
                    clearProjectionState(stopProjection = true)
                }
            }
            if (current?.isStreaming == true) current.stopStream()
        } catch (_: Exception) {
            try {
                current?.release()
            } catch (_: Exception) {
                // Best-effort cleanup after retries are exhausted.
            }
            stream = null
            rtmpStreamClient = null
            cameraSource = null
            prepared = false
            if (usingScreenCapture) clearProjectionState(stopProjection = true)
        }
        stopForegroundSession()
        publishStatus(message, UiState.ERROR)
        publishBitrate()
        publishStreamState()
        stopSelf()
    }

    override fun onDisconnect() {
        if (terminalConnectionFailure) {
            publishStatus(
                terminalFailureMessage ?: "No se pudo restablecer la conexión. Revisa tu red y vuelve a iniciar.",
                UiState.ERROR
            )
        } else {
            publishStatus("Desconectado del servidor", UiState.STOPPED)
        }
        publishStreamState()
    }

    override fun onAuthError() {
        finishAfterReconnectFailure("Autenticación rechazada. Revisa la clave y el destino.")
    }

    override fun onAuthSuccess() {
        publishStatus("Autenticación aceptada", UiState.CONNECTING)
    }

    override fun onNewBitrate(bitrate: Long) {
        lastBitrateKbps = (bitrate / 1000L).coerceAtLeast(0L)
        publishBitrate()
    }

    override fun onDestroy() {
        stopForegroundSession()
        try {
            stream?.release()
        } catch (_: Exception) {
            // The system may destroy the process while an encoder is shutting down.
        }
        stream = null
        rtmpStreamClient = null
        reconnectAllowed = false
        reconnectAttempts = 0
        terminalConnectionFailure = false
        terminalFailureMessage = null
        cameraSource = null
        screenSource = null
        mixAudioSource = null
        usingMixedAudio = false
        val projection = activeProjection
        val callback = serviceProjectionCallback
        serviceProjectionCallback = null
        if (projection != null && callback != null) {
            try {
                projection.unregisterCallback(callback)
            } catch (_: Exception) {
                // The projection may already be stopped by Android.
            }
        }
        try {
            projection?.stop()
        } catch (_: Exception) {
            // Projection may already have been stopped by Android.
        }
        activeProjection = null
        usingScreenCapture = false
        prepared = false
        listener = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.streamstudio.lab.action.START_RTMP"
        const val ACTION_STOP = "com.streamstudio.lab.action.STOP_RTMP"
        const val ACTION_ENABLE_SCREEN_CAPTURE = "com.streamstudio.lab.action.ENABLE_SCREEN_CAPTURE"
        const val EXTRA_ENDPOINT = "com.streamstudio.lab.extra.RTMP_ENDPOINT"
        const val EXTRA_PROJECTION_RESULT_CODE = "com.streamstudio.lab.extra.PROJECTION_RESULT_CODE"
        const val EXTRA_PROJECTION_RESULT_DATA = "com.streamstudio.lab.extra.PROJECTION_RESULT_DATA"

        private const val CHANNEL_ID = "multilike_stream"
        private const val NOTIFICATION_ID = 7301
        private const val OPEN_REQUEST_CODE = 7302
        private const val STOP_REQUEST_CODE = 7303

        private const val AUDIO_SAMPLE_RATE = 44_100
        private const val AUDIO_BITRATE = 128_000
        private const val RTMP_SOCKET_TIMEOUT_MS = 5_000L
    }
}
