package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TikTokOutputPolicyTest {
    private fun stream(
        id: String,
        kind: String,
        state: String = "active"
    ) = PcActiveStream(
        sourceId = id,
        kind = kind,
        displayName = id,
        state = state,
        streamUrl = "rtsp://127.0.0.1:8554/$id",
        exitCode = null,
        captureProfile = if (kind == "window" || kind == "camera") "balanced" else "audio"
    )

    private fun savedPreset(): ScenePreset {
        val layers = listOf(
            ScenePresetLayer(
                "src-11111111111111111111",
                "window",
                "Juego",
                SceneLayerLayout(0f, 0f, 1f, 0)
            ),
            ScenePresetLayer(
                "src-22222222222222222222",
                "camera",
                "Webcam",
                SceneLayerLayout(0.6f, 0.6f, 0.3f, 1)
            )
        )
        return ScenePresetStore.upsert(
            emptyList(),
            ScenePreset(
                id = "preset-1",
                name = "TikTok",
                updatedAtEpochMillis = 1_765_000_000_000L,
                layers = layers,
                microphoneVolumePercent = 65,
                systemAudioVolumePercent = 55
            )
        ).single()
    }

    @Test
    fun planUsesSavedPortraitCompositionAndIndependentAudioLevels() {
        val preset = savedPreset()
        val portrait = preset.canvasCompositions.single {
            it.profile == SceneCanvasProfile.PORTRAIT_9_16
        }
        val editedPortrait = portrait.copy(
            layers = portrait.layers.map { layer ->
                if (layer.kind == "window") layer.copy(x = 0.12f, width = 0.86f)
                else layer
            }
        )
        val stored = preset.canvasCompositions.map {
            if (it.profile == SceneCanvasProfile.PORTRAIT_9_16) editedPortrait else it
        }
        val streams = listOf(
            stream("src-11111111111111111111", "window"),
            stream("src-22222222222222222222", "camera"),
            stream("src-33333333333333333333", "microphone"),
            stream("src-44444444444444444444", "system_audio"),
            stream("src-55555555555555555555", "microphone", "stalled")
        )

        val plan = TikTokOutputPolicy.buildPlan(
            streams = streams,
            storedCompositions = stored,
            activePreset = preset,
            microphoneVolumePercent = 40,
            systemAudioVolumePercent = 75
        )

        assertNotNull(plan)
        assertEquals(
            setOf("window", "camera"),
            plan!!.videoLayers.map { it.stream.kind }.toSet()
        )
        assertEquals(0.12f, plan.videoLayers.single { it.stream.kind == "window" }.layout.x, 0.0001f)
        assertEquals(listOf("microphone", "system_audio"), plan.audioSources.map { it.kind })
        assertEquals(0.40f, plan.microphoneVolume, 0.0001f)
        assertEquals(0.75f, plan.systemAudioVolume, 0.0001f)
    }

    @Test
    fun planCapsVideoLayersAtTwoAndIgnoresInactiveSources() {
        val streams = listOf(
            stream("src-11111111111111111111", "window"),
            stream("src-22222222222222222222", "window"),
            stream("src-33333333333333333333", "camera"),
            stream("src-44444444444444444444", "system_audio", "stalled")
        )

        val plan = TikTokOutputPolicy.buildPlan(
            streams = streams,
            storedCompositions = null,
            activePreset = null,
            microphoneVolumePercent = 100,
            systemAudioVolumePercent = 100
        )

        assertNotNull(plan)
        assertEquals(2, plan!!.videoLayers.size)
        assertTrue(plan.audioSources.isEmpty())
    }

    @Test
    fun planRequiresAtLeastOneActiveVideoSource() {
        val plan = TikTokOutputPolicy.buildPlan(
            streams = listOf(
                stream("src-11111111111111111111", "window", "stalled"),
                stream("src-22222222222222222222", "microphone")
            ),
            storedCompositions = null,
            activePreset = null,
            microphoneVolumePercent = 100,
            systemAudioVolumePercent = 100
        )
        assertNull(plan)
    }
}
