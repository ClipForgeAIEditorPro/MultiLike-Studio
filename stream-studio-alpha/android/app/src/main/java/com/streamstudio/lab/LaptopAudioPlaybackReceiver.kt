package com.streamstudio.lab

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import java.io.Closeable

/**
 * Plays one laptop audio track on the phone. Android screen-sharing apps can
 * capture this USAGE_MEDIA output when their screen-share implementation supports
 * device audio capture and the user grants the required system permission.
 */
@UnstableApi
internal class LaptopRtspAudioPlaybackReceiver(
    context: Context,
    val sourceKind: String,
    private val streamUrl: String,
    initialVolume: Float,
    onError: (String) -> Unit = {}
) : Closeable {
    private val player: ExoPlayer
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var retryCount = 0
    private var retryRunnable: Runnable? = null

    init {
        require(sourceKind == "microphone" || sourceKind == "system_audio") {
            "Only laptop microphone and system audio are supported."
        }
        require(streamUrl.startsWith("rtsp://127.0.0.1:8554/src-")) {
            "The audio source must use the local USB RTSP tunnel."
        }
        val contentType = if (sourceKind == "microphone") {
            C.AUDIO_CONTENT_TYPE_SPEECH
        } else {
            C.AUDIO_CONTENT_TYPE_MUSIC
        }
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(contentType)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_ALL)
            .build()

        player = ExoPlayer.Builder(context.applicationContext)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(250, 900, 100, 200)
                    .build()
            )
            .build()
            .apply {
                setAudioAttributes(audioAttributes, false)
                volume = initialVolume.coerceIn(0f, 1f)
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            retryCount = 0
                            retryRunnable?.let(handler::removeCallbacks)
                            retryRunnable = null
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        onError(error.message ?: error.errorCodeName)
                        scheduleReconnect()
                    }
                })
                setMediaSource(
                    RtspMediaSource.Factory()
                        .setForceUseRtpTcp(true)
                        .createMediaSource(MediaItem.fromUri(streamUrl))
                )
                prepare()
                playWhenReady = true
            }
    }

    private fun scheduleReconnect() {
        if (closed) return
        retryRunnable?.let(handler::removeCallbacks)
        val attempt = (retryCount + 1).coerceAtMost(8)
        retryCount = attempt
        val delayMs = minOf(15_000L, 1_000L shl (attempt - 1).coerceAtMost(4))
        val retry = Runnable {
            if (closed) return@Runnable
            runCatching {
                player.stop()
                player.setMediaSource(
                    RtspMediaSource.Factory()
                        .setForceUseRtpTcp(true)
                        .createMediaSource(MediaItem.fromUri(streamUrl))
                )
                player.prepare()
                player.playWhenReady = true
            }.onFailure {
                scheduleReconnect()
            }
        }
        retryRunnable = retry
        handler.postDelayed(retry, delayMs)
    }

    fun setVolume(value: Float) {
        player.volume = value.coerceIn(0f, 1f)
    }

    override fun close() {
        closed = true
        retryRunnable?.let(handler::removeCallbacks)
        retryRunnable = null
        runCatching { player.stop() }
        player.release()
    }
}
