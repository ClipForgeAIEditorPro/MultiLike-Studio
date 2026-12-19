package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmStreamMixerTest {
    @Test
    fun sumsIndependentSourcesWithoutClippingAtNormalLevels() {
        val mixer = PcmStreamMixer()
        mixer.offer("microphone", pcmMonoValue(4_000))
        mixer.offer("system_audio", pcmMonoValue(6_000))

        val output = mixer.mixChunk()

        assertEquals(10_000, firstPcmSample(output))
        assertEquals(1_920, output.size)
    }

    @Test
    fun appliesSeparateVolumeControls() {
        val mixer = PcmStreamMixer()
        mixer.setVolume("microphone", 0.25f)
        mixer.setVolume("system_audio", 0f)
        mixer.offer("microphone", pcmMonoValue(8_000))
        mixer.offer("system_audio", pcmMonoValue(12_000))

        val output = mixer.mixChunk()

        assertEquals(2_000, firstPcmSample(output))
    }

    @Test
    fun clipsPositiveAndNegativeSamplesToPcm16Range() {
        val mixer = PcmStreamMixer()
        mixer.offer("microphone", pcmMonoValue(30_000))
        mixer.offer("system_audio", pcmMonoValue(20_000))
        assertEquals(Short.MAX_VALUE.toInt(), firstPcmSample(mixer.mixChunk()))

        val negative = PcmStreamMixer()
        negative.offer("microphone", pcmMonoValue(-30_000))
        negative.offer("system_audio", pcmMonoValue(-20_000))
        assertEquals(Short.MIN_VALUE.toInt(), firstPcmSample(negative.mixChunk()))
    }

    @Test
    fun capsInputBuffersAndDropsOldestAudioToKeepLatencyBounded() {
        val mixer = PcmStreamMixer(bufferMillis = 100)
        val tooMuch = pcmMonoValue(1234, sampleFrames = 9_600)
        mixer.offer("microphone", tooMuch)

        assertEquals(19_200, mixer.queuedBytes("microphone"))
        assertTrue(mixer.queuedBytes("microphone") <= 19_200)
    }

    @Test
    fun emptySourcesProduceSilenceAndOddPcmFramesAreRejected() {
        val mixer = PcmStreamMixer()
        assertTrue(mixer.mixChunk().all { it == 0.toByte() })

        var rejected = false
        try {
            mixer.offer("microphone", byteArrayOf(1, 2, 3))
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    private fun pcmMonoValue(value: Int, sampleFrames: Int = 480): ByteArray {
        val pcm = ByteArray(sampleFrames * 4)
        val bounded = value.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        val low = (bounded and 0xff).toByte()
        val high = ((bounded ushr 8) and 0xff).toByte()
        for (index in pcm.indices step 2) {
            pcm[index] = low
            pcm[index + 1] = high
        }
        return pcm
    }

    private fun firstPcmSample(data: ByteArray): Int {
        val raw = (data[0].toInt() and 0xff) or ((data[1].toInt() and 0xff) shl 8)
        return if (raw >= 0x8000) raw - 0x10000 else raw
    }
}
