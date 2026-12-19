package com.streamstudio.lab

import com.pedro.common.TimeUtils
import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.audio.AudioSource
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal interface LaptopAudioPcmInput {
    fun offerPcm(sourceKind: String, pcm16: ByteArray)
    fun setSourceVolume(sourceKind: String, volume: Float)
}

internal class PcmStreamMixer(
    private val sampleRate: Int = 48_000,
    private val channels: Int = 2,
    private val bufferMillis: Int = 500
) {
    private val bytesPerSampleFrame = channels * 2
    private val capacityBytes = sampleRate * bytesPerSampleFrame * bufferMillis / 1000
    private val microphone = PcmByteRingBuffer(capacityBytes)
    private val systemAudio = PcmByteRingBuffer(capacityBytes)
    @Volatile private var microphoneVolume = 1f
    @Volatile private var systemVolume = 1f

    fun setVolume(sourceKind: String, volume: Float) {
        val bounded = volume.coerceIn(0f, 1f)
        when (sourceKind) {
            "microphone" -> microphoneVolume = bounded
            "system_audio" -> systemVolume = bounded
            else -> throw IllegalArgumentException("Unsupported audio source kind.")
        }
    }

    fun offer(sourceKind: String, pcm16: ByteArray) {
        require(pcm16.size % bytesPerSampleFrame == 0) {
            "PCM buffer must contain complete interleaved sample frames."
        }
        when (sourceKind) {
            "microphone" -> microphone.offer(pcm16)
            "system_audio" -> systemAudio.offer(pcm16)
            else -> throw IllegalArgumentException("Unsupported audio source kind.")
        }
    }

    fun mixChunk(durationMs: Int = 10): ByteArray {
        require(durationMs in 5..40)
        val frames = sampleRate * durationMs / 1000
        val output = ByteArray(frames * bytesPerSampleFrame)
        val micBytes = ByteArray(output.size)
        val systemBytes = ByteArray(output.size)
        microphone.read(micBytes)
        systemAudio.read(systemBytes)

        val micGain = microphoneVolume
        val systemGain = systemVolume
        var index = 0
        while (index < output.size) {
            val micSample = readSignedPcm16(micBytes, index)
            val systemSample = readSignedPcm16(systemBytes, index)
            val mixed = (micSample * micGain + systemSample * systemGain)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            output[index] = (mixed and 0xff).toByte()
            output[index + 1] = ((mixed ushr 8) and 0xff).toByte()
            index += 2
        }
        return output
    }

    fun clear() {
        microphone.clear()
        systemAudio.clear()
    }

    fun queuedBytes(sourceKind: String): Int = when (sourceKind) {
        "microphone" -> microphone.size()
        "system_audio" -> systemAudio.size()
        else -> throw IllegalArgumentException("Unsupported audio source kind.")
    }

    private fun readSignedPcm16(bytes: ByteArray, offset: Int): Int {
        val value = (bytes[offset].toInt() and 0xff) or (bytes[offset + 1].toInt() shl 8)
        return if (value >= 0x8000) value - 0x10000 else value
    }

    private class PcmByteRingBuffer(capacity: Int) {
        private val data = ByteArray(capacity)
        private var readIndex = 0
        private var writeIndex = 0
        private var queued = 0

        @Synchronized
        fun offer(source: ByteArray) {
            if (source.isEmpty()) return
            var sourceOffset = 0
            var count = source.size
            if (count >= data.size) {
                sourceOffset = count - data.size
                count = data.size
                readIndex = 0
                writeIndex = 0
                queued = 0
            }
            val overflow = (queued + count - data.size).coerceAtLeast(0)
            if (overflow > 0) {
                readIndex = (readIndex + overflow) % data.size
                queued -= overflow
            }

            var copied = 0
            while (copied < count) {
                val chunk = minOf(count - copied, data.size - writeIndex)
                source.copyInto(data, writeIndex, sourceOffset + copied, sourceOffset + copied + chunk)
                writeIndex = (writeIndex + chunk) % data.size
                copied += chunk
            }
            queued += count
        }

        @Synchronized
        fun read(target: ByteArray): Int {
            val count = minOf(target.size, queued)
            var copied = 0
            while (copied < count) {
                val chunk = minOf(count - copied, data.size - readIndex)
                data.copyInto(target, copied, readIndex, readIndex + chunk)
                readIndex = (readIndex + chunk) % data.size
                copied += chunk
            }
            queued -= count
            return count
        }

        @Synchronized
        fun clear() {
            readIndex = 0
            writeIndex = 0
            queued = 0
        }

        @Synchronized
        fun size(): Int = queued
    }
}

internal class PcmMixAudioSource(
    internal val mixer: PcmStreamMixer = PcmStreamMixer(),
    private val chunkDurationMs: Int = 10
) : AudioSource(), LaptopAudioPcmInput {
    @Volatile private var running = false
    @Volatile private var output: GetMicrophoneData? = null
    private var scheduler: ScheduledExecutorService? = null
    private var task: ScheduledFuture<*>? = null

    override fun create(
        sampleRate: Int,
        isStereo: Boolean,
        echoCanceler: Boolean,
        noiseSuppressor: Boolean
    ): Boolean {
        require(sampleRate == 48_000 && isStereo) {
            "Laptop audio mixer requires 48 kHz stereo PCM."
        }
        return true
    }

    override fun offerPcm(sourceKind: String, pcm16: ByteArray) {
        mixer.offer(sourceKind, pcm16)
    }

    override fun setSourceVolume(sourceKind: String, volume: Float) {
        mixer.setVolume(sourceKind, volume)
    }

    override fun start(getMicrophoneData: GetMicrophoneData) {
        output = getMicrophoneData
        if (running) return
        val executor = scheduler ?: Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "MultiLike-Pcm-Mixer").apply { isDaemon = true }
        }.also { scheduler = it }

        running = true
        task = executor.scheduleAtFixedRate(
            {
                if (running) {
                    val data = mixer.mixChunk(chunkDurationMs)
                    output?.inputPCMData(
                        Frame(data, 0, data.size, TimeUtils.getCurrentTimeMicro() - OUTPUT_LATENCY_MICROS)
                    )
                }
            },
            OUTPUT_LATENCY_MS.toLong(),
            chunkDurationMs.toLong(),
            TimeUnit.MILLISECONDS
        )
    }

    override fun stop() {
        running = false
        output = null
        task?.cancel(false)
        task = null
    }

    override fun isRunning(): Boolean = running

    override fun release() {
        stop()
        scheduler?.shutdownNow()
        scheduler = null
    }

    internal companion object {
        const val OUTPUT_LATENCY_MS = 80
        const val OUTPUT_LATENCY_MICROS = OUTPUT_LATENCY_MS * 1_000L
    }
}
