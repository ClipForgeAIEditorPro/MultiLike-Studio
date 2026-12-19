package com.streamstudio.lab

import com.pedro.common.TimeUtils
import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.audio.AudioSource
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * One mixed PCM timeline fanned out to independent encoder callbacks.
 *
 * The mixer is drained once per tick. Every active encoder receives an identical
 * sample block and timestamp, with a private byte array so one consumer cannot
 * mutate another consumer's input.
 */
internal class PcmMixAudioBus(
    private val mixer: PcmStreamMixer = PcmStreamMixer(),
    private val chunkDurationMs: Int = 10,
    private val initialDelayMs: Long = PcmMixAudioSource.OUTPUT_LATENCY_MS.toLong(),
    private val timestampProvider: () -> Long = {
        TimeUtils.getCurrentTimeMicro() - PcmMixAudioSource.OUTPUT_LATENCY_MICROS
    }
) : LaptopAudioPcmInput, Closeable {

    private class Subscriber(val output: GetMicrophoneData) {
        val monitor = Any()
        var active = true
    }

    private val lock = Any()
    private val nextSubscriberId = AtomicLong(1L)
    private val subscribers = linkedMapOf<Long, Subscriber>()
    private val executor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "MultiLike-Pcm-FanOut").apply { isDaemon = true }
        }
    private var task: ScheduledFuture<*>? = null
    private var closed = false

    init {
        require(chunkDurationMs in 5..40) { "PCM output chunks must be 5–40 ms." }
        require(initialDelayMs >= 0L) { "Initial audio delay cannot be negative." }
    }

    override fun offerPcm(sourceKind: String, pcm16: ByteArray) {
        checkOpen()
        mixer.offer(sourceKind, pcm16)
    }

    override fun setSourceVolume(sourceKind: String, volume: Float) {
        checkOpen()
        mixer.setVolume(sourceKind, volume)
    }

    fun attach(output: GetMicrophoneData): Long {
        synchronized(lock) {
            check(!closed) { "PCM audio bus is closed." }
            if (subscribers.isEmpty()) mixer.clear()
            val id = nextSubscriberId.getAndIncrement()
            subscribers[id] = Subscriber(output)
            if (task == null) {
                task = executor.scheduleAtFixedRate(
                    { dispatchPcmChunk() },
                    initialDelayMs,
                    chunkDurationMs.toLong(),
                    TimeUnit.MILLISECONDS
                )
            }
            return id
        }
    }

    /**
     * Detaching one encoder never stops the shared mixer while other subscribers remain.
     * It also waits for an in-flight callback so no frames are delivered after this returns.
     */
    fun detach(subscriberId: Long) {
        val removed = synchronized(lock) {
            val current = subscribers.remove(subscriberId) ?: return
            if (subscribers.isEmpty()) {
                task?.cancel(false)
                task = null
                mixer.clear()
            }
            current
        }
        synchronized(removed.monitor) {
            removed.active = false
        }
    }

    fun isAttached(subscriberId: Long): Boolean = synchronized(lock) {
        !closed && subscribers.containsKey(subscriberId)
    }

    private fun dispatchPcmChunk() {
        val snapshot = synchronized(lock) {
            if (closed || subscribers.isEmpty()) emptyList()
            else subscribers.toList()
        }
        if (snapshot.isEmpty()) return

        val mixedPcm = mixer.mixChunk(chunkDurationMs)
        val timestampUs = timestampProvider()

        snapshot.forEach { (id, subscriber) ->
            val failed = synchronized(subscriber.monitor) {
                if (!subscriber.active) {
                    false
                } else {
                    runCatching {
                        subscriber.output.inputPCMData(
                            Frame(mixedPcm.copyOf(), 0, mixedPcm.size, timestampUs)
                        )
                    }.isFailure
                }
            }
            if (failed) detach(id)
        }
    }

    private fun checkOpen() {
        synchronized(lock) {
            check(!closed) { "PCM audio bus is closed." }
        }
    }

    override fun close() {
        val remaining = synchronized(lock) {
            if (closed) return
            closed = true
            task?.cancel(false)
            task = null
            val current = subscribers.values.toList()
            subscribers.clear()
            current
        }
        remaining.forEach { subscriber ->
            synchronized(subscriber.monitor) {
                subscriber.active = false
            }
        }
        executor.shutdownNow()
    }
}

/** Independent RootEncoder AudioSource handle for one output encoder. */
internal class PcmFanOutAudioSource(
    private val bus: PcmMixAudioBus
) : AudioSource() {

    @Volatile
    private var subscriberId: Long? = null

    /**
     * Applies the same format gate RootEncoder uses when preparing this source,
     * exposed internally so policy tests do not call AudioSource's protected hook.
     */
    internal fun validateOutputFormat(sampleRate: Int, isStereo: Boolean): Boolean {
        require(sampleRate == 48_000 && isStereo) {
            "Shared laptop audio requires 48 kHz stereo PCM."
        }
        return true
    }

    override fun create(
        sampleRate: Int,
        isStereo: Boolean,
        echoCanceler: Boolean,
        noiseSuppressor: Boolean
    ): Boolean = validateOutputFormat(sampleRate, isStereo)

    override fun start(getMicrophoneData: GetMicrophoneData) {
        stop()
        subscriberId = bus.attach(getMicrophoneData)
    }

    override fun stop() {
        val current = subscriberId ?: return
        subscriberId = null
        bus.detach(current)
    }

    override fun isRunning(): Boolean =
        subscriberId?.let(bus::isAttached) == true

    override fun release() {
        stop()
    }
}
