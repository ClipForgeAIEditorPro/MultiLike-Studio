package com.streamstudio.lab

import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmMixAudioBusTest {
    @Test
    fun sendsIdenticalPcmAndTimestampToBothEncoderSinks() {
        val bus = PcmMixAudioBus(
            initialDelayMs = 250,
            timestampProvider = { 1_234_567L }
        )
        val firstSource = PcmFanOutAudioSource(bus)
        val secondSource = PcmFanOutAudioSource(bus)
        val firstFrames = LinkedBlockingQueue<Frame>()
        val secondFrames = LinkedBlockingQueue<Frame>()

        try {
            assertTrue(firstSource.validateOutputFormat(48_000, true))
            assertTrue(secondSource.validateOutputFormat(48_000, true))
            firstSource.start(collector(firstFrames))
            secondSource.start(collector(secondFrames))
            bus.offerPcm("microphone", pcmValue(12_000))

            val first = firstFrames.poll(2, TimeUnit.SECONDS)
            val second = secondFrames.poll(2, TimeUnit.SECONDS)

            assertNotNull("First encoder did not receive PCM.", first)
            assertNotNull("Second encoder did not receive PCM.", second)
            assertEquals(first!!.timeStamp, second!!.timeStamp)
            assertArrayEquals(first.buffer, second.buffer)
            assertEquals(12_000, firstSample(first.buffer))
        } finally {
            firstSource.release()
            secondSource.release()
            bus.close()
        }
    }

    @Test
    fun stoppingOneEncoderKeepsTheOtherAudioFeedRunning() {
        val bus = PcmMixAudioBus(
            initialDelayMs = 50,
            timestampProvider = { 1_234_567L }
        )
        val firstSource = PcmFanOutAudioSource(bus)
        val secondSource = PcmFanOutAudioSource(bus)
        val firstFrames = LinkedBlockingQueue<Frame>()
        val secondFrames = LinkedBlockingQueue<Frame>()

        try {
            firstSource.validateOutputFormat(48_000, true)
            secondSource.validateOutputFormat(48_000, true)
            firstSource.start(collector(firstFrames))
            secondSource.start(collector(secondFrames))

            assertNotNull(firstFrames.poll(2, TimeUnit.SECONDS))
            assertNotNull(secondFrames.poll(2, TimeUnit.SECONDS))

            firstSource.stop()
            firstFrames.clear()
            secondFrames.clear()

            assertFalse(firstSource.isRunning())
            assertTrue(secondSource.isRunning())
            assertNotNull(
                "The second encoder stopped receiving audio when the first detached.",
                secondFrames.poll(1, TimeUnit.SECONDS)
            )
            assertNull(
                "The detached encoder received PCM after stop returned.",
                firstFrames.poll(100, TimeUnit.MILLISECONDS)
            )
        } finally {
            firstSource.release()
            secondSource.release()
            bus.close()
        }
    }

    @Test
    fun eachOutputReceivesAnIndependentPcmBufferCopy() {
        val bus = PcmMixAudioBus(
            initialDelayMs = 200,
            timestampProvider = { 1_234_567L }
        )
        val firstSource = PcmFanOutAudioSource(bus)
        val secondSource = PcmFanOutAudioSource(bus)
        val firstFrames = LinkedBlockingQueue<Frame>()
        val secondFrames = LinkedBlockingQueue<Frame>()

        try {
            firstSource.start(collector(firstFrames))
            secondSource.start(collector(secondFrames))
            bus.offerPcm("system_audio", pcmValue(7_000))

            val first = firstFrames.poll(2, TimeUnit.SECONDS)!!
            val second = secondFrames.poll(2, TimeUnit.SECONDS)!!
            first.buffer[0] = 0
            assertEquals(7_000, firstSample(second.buffer))
        } finally {
            firstSource.release()
            secondSource.release()
            bus.close()
        }
    }

    private fun collector(queue: LinkedBlockingQueue<Frame>) = object : GetMicrophoneData {
        override fun inputPCMData(frame: Frame) {
            queue.offer(frame)
        }
    }

    private fun pcmValue(value: Int, sampleFrames: Int = 480): ByteArray {
        val bounded = value.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        val low = (bounded and 0xff).toByte()
        val high = ((bounded ushr 8) and 0xff).toByte()
        return ByteArray(sampleFrames * 4).also { bytes ->
            for (index in bytes.indices step 2) {
                bytes[index] = low
                bytes[index + 1] = high
            }
        }
    }

    private fun firstSample(data: ByteArray): Int {
        val raw = (data[0].toInt() and 0xff) or ((data[1].toInt() and 0xff) shl 8)
        return if (raw >= 0x8000) raw - 0x10000 else raw
    }
}
