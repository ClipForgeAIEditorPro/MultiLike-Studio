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


class PortraitRtmpVideoProfilePolicyTest {
    @Test
    fun portraitProfilesUseVerticalDimensionsAndDescendByPixelCount() {
        val profiles = RtmpVideoProfilePolicy.candidates(SceneCanvasProfile.PORTRAIT_9_16)
        assertEquals(720, profiles.first().width)
        assertEquals(1280, profiles.first().height)
        assertTrue(profiles.all { it.height > it.width })
        assertTrue(profiles.zipWithNext().all { (first, second) ->
            first.pixels > second.pixels
        })
    }

    @Test
    fun portraitProfilesKeepEvenDimensionsAndLowerBitrateOnFallback() {
        val profiles = RtmpVideoProfilePolicy.candidates(SceneCanvasProfile.PORTRAIT_9_16)
        profiles.forEach {
            assertEquals(0, it.width % 2)
            assertEquals(0, it.height % 2)
        }
        assertTrue(profiles.zipWithNext().all { (first, second) ->
            first.videoBitrate > second.videoBitrate
        })
    }

    @Test
    fun landscapeCandidatesRemainBackwardCompatible() {
        assertEquals(
            RtmpVideoProfilePolicy.candidates(SceneCanvasProfile.LANDSCAPE_16_9),
            RtmpVideoProfilePolicy.candidates()
        )
    }
}
