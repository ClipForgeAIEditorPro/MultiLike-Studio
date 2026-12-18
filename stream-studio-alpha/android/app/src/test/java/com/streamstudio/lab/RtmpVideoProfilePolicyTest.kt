package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RtmpVideoProfilePolicyTest {
    @Test
    fun prefersHdBeforeLowerProfiles() {
        val profiles = RtmpVideoProfilePolicy.candidates()
        assertEquals("HD", profiles.first().label)
        assertEquals(1280, profiles.first().width)
        assertEquals(720, profiles.first().height)
    }

    @Test
    fun fallbackProfilesAreOrderedFromHigherToLowerResolution() {
        val profiles = RtmpVideoProfilePolicy.candidates()
        assertEquals(listOf("HD", "qHD", "SD", "Low"), profiles.map { it.label })
        assertTrue(profiles.zipWithNext().all { (first, second) -> first.pixels > second.pixels })
    }

    @Test
    fun everyProfileUsesEvenDimensionsAndValidEncoderSettings() {
        RtmpVideoProfilePolicy.candidates().forEach { profile ->
            assertEquals(0, profile.width % 2)
            assertEquals(0, profile.height % 2)
            assertTrue(profile.fps > 0)
            assertTrue(profile.videoBitrate > 0)
        }
    }

    @Test
    fun fallbackLowersBitrateAsResolutionDrops() {
        val profiles = RtmpVideoProfilePolicy.candidates()
        assertTrue(profiles.zipWithNext().all { (first, second) ->
            first.videoBitrate > second.videoBitrate
        })
    }
}
