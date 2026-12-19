package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BroadcastDestinationPolicyTest {
    private fun destination(
        id: String = "youtube",
        endpoint: String = "rtmps://a.rtmp.youtube.com/live2/secret-key",
        group: String = "horizontal"
    ) = BroadcastDestination(id, id.replaceFirstChar { it.uppercase() }, endpoint, group)

    @Test
    fun acceptsSecureAndStandardRtmpEndpoints() {
        assertTrue(BroadcastDestinationPolicy.isValidRtmpEndpoint("rtmps://live.example.com/app/key"))
        assertTrue(BroadcastDestinationPolicy.isValidRtmpEndpoint("rtmp://live.example.com:1935/app/key"))
    }

    @Test
    fun rejectsMalformedOrUnsafeEndpoints() {
        listOf(
            "https://live.example.com/key",
            "rtmp:///missing-host",
            "rtmp://user:password@live.example.com/key",
            "rtmp://live.example.com/key?token=x",
            "rtmp://live.example.com/key#fragment",
            "rtmp://live.example.com:70000/key",
            "rtmp://live.example.com/key with spaces"
        ).forEach { assertFalse(it, BroadcastDestinationPolicy.isValidRtmpEndpoint(it)) }
    }

    @Test
    fun rejectsDuplicateIdsAndEndpoints() {
        assertThrows(IllegalArgumentException::class.java) {
            BroadcastDestinationPolicy.validate(listOf(destination(), destination(id = "youtube", endpoint = "rtmp://twitch.example/live/key")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            BroadcastDestinationPolicy.validate(
                listOf(destination(), destination(id = "twitch", endpoint = "rtmps://a.rtmp.youtube.com/live2/secret-key"))
            )
        }
    }

    @Test
    fun capsDestinationCountAndRequiresAtLeastOne() {
        assertThrows(IllegalArgumentException::class.java) {
            BroadcastDestinationPolicy.validate(emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            BroadcastDestinationPolicy.validate((1..5).map {
                destination(id = "dest$it", endpoint = "rtmp://host$it.example.com/live/key")
            })
        }
    }

    @Test
    fun groupsDestinationsByCompatibleProgramOutput() {
        val destinations = listOf(
            destination(id = "youtube", endpoint = "rtmp://yt.example/live/a", group = "landscape"),
            destination(id = "twitch", endpoint = "rtmp://tw.example/live/b", group = "landscape"),
            destination(id = "tiktok", endpoint = "rtmp://tt.example/live/c", group = "portrait")
        )
        assertEquals(2, BroadcastDestinationPolicy.outputGroupCount(destinations))
    }

    @Test
    fun retryEligibilityIsTrackedPerDestinationState() {
        assertTrue(BroadcastDestinationPolicy.canRetry(DestinationStatus("yt", DestinationState.FAILED)))
        assertTrue(BroadcastDestinationPolicy.canRetry(DestinationStatus("yt", DestinationState.RETRYING)))
        assertFalse(BroadcastDestinationPolicy.canRetry(DestinationStatus("yt", DestinationState.LIVE)))
        assertFalse(BroadcastDestinationPolicy.canRetry(DestinationStatus("yt", DestinationState.STOPPED)))
    }
}
