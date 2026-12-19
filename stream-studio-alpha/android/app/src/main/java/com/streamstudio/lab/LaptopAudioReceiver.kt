package com.streamstudio.lab

import android.content.Context
import android.media.AudioFormat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.io.Closeable
import java.nio.ByteBuffer

@UnstableApi
internal class LaptopPcmCaptureProcessor(
    private val sourceKind: String,
    private val mixer: LaptopAudioPcmInput,
    private val onFormatRejected: (String) -> Unit
) : BaseAudioProcessor() {

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (
            inputAudioFormat.encoding != AudioFormat.ENCODING_PCM_16BIT ||
            inputAudioFormat.sampleRate != 48_000 ||
            inputAudioFormat.channelCount != 2
        ) {
            onFormatRejected(
                "Formato de audio no compatible: \${inputAudioFormat.sampleRate} Hz, " +
                    "\${inputAudioFormat.channelCount} canal(es), encoding=\${inputAudioFormat.encoding}."
            )
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size <= 0) return
        val pcm = ByteArray(size)
        inputBuffer.get(pcm)
        mixer.offerPcm(sourceKind, pcm)
        replaceOutputBuffer(size).put(pcm).flip()
    }
}

@UnstableApi
internal class LaptopPcmRenderersFactory(
    context: Context,
    private val processor: AudioProcessor
) : DefaultRenderersFactory(context) {

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: android.os.Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>
    ) {
        val captureSink = DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(processor))
            .build()
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            captureSink,
            eventHandler,
            eventListener,
            out
        )
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: android.os.Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>
    ) {
        // Audio source RTSP paths are audio-only. Do not allocate a video decoder.
    }
}

@UnstableApi
internal class LaptopRtspAudioReceiver(
    context: Context,
    val sourceKind: String,
    streamUrl: String,
    mixer: LaptopAudioPcmInput,
    onFormatRejected: (String) -> Unit = {}
) : Closeable {

    private val player: ExoPlayer

    init {
        require(sourceKind == "microphone" || sourceKind == "system_audio") {
            "Only laptop microphone and system audio are supported."
        }
        val processor = LaptopPcmCaptureProcessor(sourceKind, mixer, onFormatRejected)
        player = ExoPlayer.Builder(
            context.applicationContext,
            LaptopPcmRenderersFactory(context.applicationContext, processor)
        )
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(300, 1_000, 100, 250)
                    .build()
            )
            .build()
            .apply {
                // The decoded PCM is consumed by the mixer's callback before AudioTrack.
                // Mute phone monitoring so it is never played through the phone speaker.
                volume = 0f
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        onFormatRejected(error.message ?: error.errorCodeName)
                    }
                })
                setMediaItem(MediaItem.fromUri(streamUrl))
                prepare()
                playWhenReady = true
            }
    }

    override fun close() {
        player.stop()
        player.release()
    }
}
