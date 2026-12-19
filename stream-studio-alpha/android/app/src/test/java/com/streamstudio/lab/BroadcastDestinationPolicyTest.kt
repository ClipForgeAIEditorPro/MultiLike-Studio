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
        group: String = "horizontal",
        canvas: SceneCanvasProfile = SceneCanvasProfile.LANDSCAPE_16_9
    ) = BroadcastDestination(id, id.replaceFirstChar { it.uppercase() }, endpoint, group, canvas.id)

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
    fun rejectsUnsupportedCanvasProfileIdentifiers() {
        assertThrows(IllegalArgumentException::class.java) {
            BroadcastDestinationPolicy.validate(
                listOf(destination().copy(canvasProfileId = "square-1x1"))
            )
        }
    }

    @Test
    fun retryEligibilityIsTrackedPerDestinationState() {
        assertTrue(BroadcastDestinationPolicy.canRetry(DestinationStatus("yt", DestinationState.FAILED)))
        assertTrue(BroadcastDestinationPolicy.canRetry(DestinationStatus("yt", DestinationState.RETRYING)))
        assertFalse(BroadcastDestinationPolicy.canRetry(DestinationStatus("yt", DestinationState.LIVE)))
        assertFalse(BroadcastDestinationPolicy.canRetry(DestinationStatus("yt", DestinationState.STOPPED)))
    }
}


class SceneOutputRoutingPolicyTest {

    @Test
    fun parsesHumanReadableDestinationCanvasLabels() {
        assertEquals(
            SceneCanvasProfile.LANDSCAPE_16_9,
            SceneCanvasProfile.fromDestinationLabel("horizontal")
        )
        assertEquals(
            SceneCanvasProfile.LANDSCAPE_16_9,
            SceneCanvasProfile.fromDestinationLabel("16:9")
        )
        assertEquals(
            SceneCanvasProfile.PORTRAIT_9_16,
            SceneCanvasProfile.fromDestinationLabel("vertical")
        )
        assertEquals(
            SceneCanvasProfile.PORTRAIT_9_16,
            SceneCanvasProfile.fromDestinationLabel("9:16")
        )
    }

    @Test
    fun rejectsUnknownDestinationCanvasLabels() {
        assertThrows(IllegalArgumentException::class.java) {
            SceneCanvasProfile.fromDestinationLabel("square")
        }
    }

    private fun destination(
        id: String,
        profile: SceneCanvasProfile,
        group: String = "program-${profile.id}"
    ) = BroadcastDestination(
        id = id,
        displayName = id,
        endpoint = "rtmp://${id}.example.com/live/key",
        outputGroupId = group,
        canvasProfileId = profile.id
    )

    @Test
    fun partitionsDestinationsByCanvasProfile() {
        val destinations = listOf(
            destination("youtube", SceneCanvasProfile.LANDSCAPE_16_9),
            destination("twitch", SceneCanvasProfile.LANDSCAPE_16_9),
            destination("tiktok", SceneCanvasProfile.PORTRAIT_9_16)
        )

        val groups = SceneOutputRoutingPolicy.groupDestinations(destinations)

        assertEquals(2, groups.size)
        assertEquals(SceneCanvasProfile.LANDSCAPE_16_9, groups[0].profile)
        assertEquals(listOf("youtube", "twitch"), groups[0].destinations.map { it.id })
        assertEquals(SceneCanvasProfile.PORTRAIT_9_16, groups[1].profile)
        assertEquals(listOf("tiktok"), groups[1].destinations.map { it.id })
    }

    @Test
    fun rejectsMultipleEncoderGroupsForOneCanvasProfile() {
        val destinations = listOf(
            destination("youtube", SceneCanvasProfile.LANDSCAPE_16_9, "landscape-a"),
            destination("twitch", SceneCanvasProfile.LANDSCAPE_16_9, "landscape-b")
        )
        assertThrows(IllegalArgumentException::class.java) {
            SceneOutputRoutingPolicy.groupDestinations(destinations)
        }
    }

    @Test
    fun keepsPrimaryDestinationCanvasFirstForOutputPreview() {
        val groups = SceneOutputRoutingPolicy.groupDestinations(
            listOf(
                destination("tiktok", SceneCanvasProfile.PORTRAIT_9_16),
                destination("youtube", SceneCanvasProfile.LANDSCAPE_16_9)
            )
        )

        assertEquals(SceneCanvasProfile.PORTRAIT_9_16, groups.first().profile)
        assertEquals(listOf("tiktok"), groups.first().destinations.map { it.id })
    }

    @Test
    fun independentLandscapeAndPortraitGroupsAreBothAccepted() {
        val destinations = listOf(
            destination("youtube", SceneCanvasProfile.LANDSCAPE_16_9),
            destination("twitch", SceneCanvasProfile.LANDSCAPE_16_9),
            destination("tiktok", SceneCanvasProfile.PORTRAIT_9_16)
        )

        val groups = SceneOutputRoutingPolicy.groupDestinations(destinations)

        assertEquals(2, groups.size)
        assertEquals(SceneCanvasProfile.LANDSCAPE_16_9, groups[0].profile)
        assertEquals(SceneCanvasProfile.PORTRAIT_9_16, groups[1].profile)
        assertEquals(listOf("youtube", "twitch"), groups[0].destinations.map { it.id })
        assertEquals(listOf("tiktok"), groups[1].destinations.map { it.id })
    }
}
