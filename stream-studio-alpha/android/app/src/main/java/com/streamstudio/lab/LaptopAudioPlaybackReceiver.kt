package com.streamstudio.lab

import android.content.Context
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
    streamUrl: String,
    initialVolume: Float,
    onError: (String) -> Unit = {}
) : Closeable {
    private val player: ExoPlayer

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
                    override fun onPlayerError(error: PlaybackException) {
                        onError(error.message ?: error.errorCodeName)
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

    fun setVolume(value: Float) {
        player.volume = value.coerceIn(0f, 1f)
    }

    override fun close() {
        runCatching { player.stop() }
        player.release()
    }
}
