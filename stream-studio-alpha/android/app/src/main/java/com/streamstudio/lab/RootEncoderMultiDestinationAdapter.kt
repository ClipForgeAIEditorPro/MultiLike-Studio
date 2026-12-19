package com.streamstudio.lab

import android.content.Context
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.audio.AudioSource
import com.pedro.encoder.input.sources.video.VideoSource
import com.pedro.library.multiple.MultiStream
import com.pedro.library.multiple.MultiType
import com.pedro.library.util.streamclient.RtmpStreamClient

/**
 * Opt-in RTMP fan-out adapter for one compatible encoded program output.
 *
 * Integrated into SceneBroadcastService for two to four destinations that share one output group.
 * RootEncoder 2.8.2 labels MultiStream experimental; validate connection lifecycle, independent
 * failures/retries, stop/restart, and device thermals before treating this path as production-ready.
 */
internal class RootEncoderMultiDestinationAdapter(
    context: Context,
    private val destinations: List<BroadcastDestination>,
    videoSource: VideoSource,
    audioSource: AudioSource,
    private val listener: Listener
) {
    interface Listener {
        fun onDestinationStatus(status: DestinationStatus)
        fun onDestinationBitrate(destinationId: String, bitrateKbps: Long)
    }

    private val lock = Any()
    private val registry = BroadcastDestinationRegistry(destinations)
    private val indexById = destinations.mapIndexed { index, destination -> destination.id to index }.toMap()
    private val activeIds = LinkedHashSet<String>()
    private val retryAttempts = destinations.associate { it.id to 0 }.toMutableMap()
    private var videoPrepared = false
    private var audioPrepared = false
    private val engine: MultiStream
    val streamBase: MultiStream get() = engine

    init {
        require(BroadcastDestinationPolicy.outputGroupCount(destinations) == 1) {
            "A MultiStream adapter can only contain destinations from one output group."
        }

        val checkers: Array<ConnectChecker> = destinations.map<BroadcastDestination, ConnectChecker> { destination ->
            object : ConnectChecker {
                override fun onConnectionStarted(url: String) {
                    // URL may contain a private stream key; never forward or log it.
                    updateStatus(destination.id, DestinationState.CONNECTING, "Conectando…")
                }

                override fun onConnectionSuccess() {
                    synchronized(lock) {
                        retryAttempts[destination.id] = 0
                        val index = indexById.getValue(destination.id)
                        runCatching {
                            (engine.getStreamClient(MultiType.RTMP, index) as RtmpStreamClient)
                                .setReTries(RtmpRetryPolicy.MAX_ATTEMPTS)
                        }
                    }
                    updateStatus(destination.id, DestinationState.LIVE, "En directo")
                }

                override fun onConnectionFailed(reason: String) {
                    handleConnectionFailure(destination.id, reason)
                }

                override fun onDisconnect() {
                    val current = registry.status(destination.id)
                    if (current.state != DestinationState.STOPPED &&
                        current.state != DestinationState.FAILED) {
                        failDestination(destination.id, "Conexión interrumpida.")
                    }
                }

                override fun onAuthError() {
                    failDestination(destination.id, "Autenticación rechazada. Revisa la clave.")
                }

                override fun onAuthSuccess() = Unit

                override fun onNewBitrate(bitrate: Long) {
                    runCatching {
                        listener.onDestinationBitrate(
                            destination.id,
                            (bitrate / 1000L).coerceAtLeast(0L)
                        )
                    }
                }
            }
        }.toTypedArray()

        engine = MultiStream(context, checkers, null, null, null, videoSource, audioSource)
        destinations.forEachIndexed { index, _ ->
            val client = engine.getStreamClient(MultiType.RTMP, index) as RtmpStreamClient
            client.setReTries(RtmpRetryPolicy.MAX_ATTEMPTS)
            client.setLogs(false)
            client.shouldFailOnRead(true)
            client.shouldSendPings(true)
        }
    }

    fun prepareVideo(width: Int, height: Int, bitrate: Int, fps: Int): Boolean {
        val prepared = engine.prepareVideo(width, height, bitrate, fps)
        synchronized(lock) { videoPrepared = prepared }
        return prepared
    }

    fun prepareAudio(
        sampleRate: Int,
        stereo: Boolean,
        bitrate: Int,
        echoCanceler: Boolean = false,
        noiseSuppressor: Boolean = false
    ): Boolean {
        val prepared = engine.prepareAudio(sampleRate, stereo, bitrate, echoCanceler, noiseSuppressor)
        synchronized(lock) { audioPrepared = prepared }
        return prepared
    }

    fun startDestination(destinationId: String) {
        val index = indexById[destinationId] ?: throw IllegalArgumentException("Unknown destination.")
        synchronized(lock) {
            check(videoPrepared && audioPrepared) { "Video and audio must be prepared before starting." }
            check(destinationId !in activeIds) { "Destination is already active." }
            registry.markConnecting(destinationId)
            activeIds.add(destinationId)
            retryAttempts[destinationId] = 0
        }
        publish(destinationId)
        try {
            engine.startStream(MultiType.RTMP, index, destinations[index].endpoint)
        } catch (_: Exception) {
            failDestination(destinationId, "No se pudo iniciar este destino.")
            throw IllegalStateException("Destination start failed.")
        }
    }

    fun stopDestination(destinationId: String) {
        val index = indexById[destinationId] ?: throw IllegalArgumentException("Unknown destination.")
        val wasActive = synchronized(lock) {
            if (destinationId !in activeIds) {
                val current = registry.status(destinationId)
                if (current.state != DestinationState.STOPPED) registry.markStopped(destinationId)
                false
            } else {
                // Mark stopped before disconnect: RootEncoder may dispatch onDisconnect synchronously.
                registry.markStopped(destinationId)
                activeIds.remove(destinationId)
                true
            }
        }
        publish(destinationId)
        if (!wasActive) return
        try {
            engine.stopStream(MultiType.RTMP, index)
        } finally {
            // RootEncoder 2.8.2 checks client activity before disconnecting it. When stopping
            // the final active client that check prevents its internal encoder stop. Stop the
            // shared encoder explicitly after the final client has been disconnected.
            stopSharedEncoderIfIdle()
        }
    }

    fun snapshot(): List<DestinationStatus> = registry.snapshot()

    fun release() {
        destinations.forEach { destination ->
            runCatching { stopDestination(destination.id) }
        }
        runCatching { engine.release() }
    }

    private fun handleConnectionFailure(destinationId: String, reason: String) {
        val index = indexById[destinationId] ?: return
        val shouldRetry = synchronized(lock) {
            val current = registry.status(destinationId)
            if (current.state != DestinationState.CONNECTING &&
                current.state != DestinationState.LIVE &&
                current.state != DestinationState.RETRYING) {
                false
            } else {
                val attempt = retryAttempts[destinationId] ?: 0
                if (!RtmpRetryPolicy.isRetryable(reason) || attempt >= RtmpRetryPolicy.MAX_ATTEMPTS) {
                    false
                } else {
                    val delay = RtmpRetryPolicy.delayMs(attempt)
                    registry.markRetrying(
                        destinationId,
                        "Reintentando (${attempt + 1}/${RtmpRetryPolicy.MAX_ATTEMPTS})…"
                    )
                    retryAttempts[destinationId] = attempt + 1
                    retryDelays[destinationId] = delay
                    true
                }
            }
        }
        if (!shouldRetry) {
            val current = registry.status(destinationId)
            if (current.state == DestinationState.CONNECTING ||
                current.state == DestinationState.LIVE ||
                current.state == DestinationState.RETRYING) {
                failDestination(destinationId, "No se pudo conectar. Revisa la red o las credenciales.")
            }
            return
        }

        publish(destinationId)
        val delay = synchronized(lock) { retryDelays[destinationId] ?: RtmpRetryPolicy.delayMs(0) }
        val canRetry = runCatching {
            engine.getStreamClient(MultiType.RTMP, index).reTry(delay, reason)
        }.getOrDefault(false)
        if (!canRetry) {
            failDestination(destinationId, "No se pudo conectar. Revisa la red o las credenciales.")
        }
    }

    private fun failDestination(destinationId: String, message: String) {
        synchronized(lock) {
            val current = registry.status(destinationId)
            if (current.state == DestinationState.STOPPED || current.state == DestinationState.FAILED) return
            registry.markFailed(destinationId, message)
            activeIds.remove(destinationId)
        }
        publish(destinationId)
        stopSharedEncoderIfIdle()
    }

    private fun updateStatus(destinationId: String, state: DestinationState, message: String) {
        synchronized(lock) {
            val current = registry.status(destinationId)
            if (current.state == state || current.state == DestinationState.STOPPED ||
                current.state == DestinationState.FAILED) return
            when (state) {
                DestinationState.CONNECTING -> registry.markConnecting(destinationId)
                DestinationState.LIVE -> registry.markLive(destinationId)
                DestinationState.FAILED -> registry.markFailed(destinationId, message)
                DestinationState.STOPPED -> registry.markStopped(destinationId)
                DestinationState.RETRYING -> registry.markRetrying(destinationId, message)
                DestinationState.IDLE -> return
            }
        }
        publish(destinationId)
    }

    private fun publish(destinationId: String) {
        runCatching { listener.onDestinationStatus(registry.status(destinationId)) }
    }

    private fun stopSharedEncoderIfIdle() {
        val shouldStop = synchronized(lock) { activeIds.isEmpty() && engine.isStreaming }
        if (shouldStop) runCatching { engine.stopStream() }
    }

    private val retryDelays = destinations.associate { it.id to 0L }.toMutableMap()
}
