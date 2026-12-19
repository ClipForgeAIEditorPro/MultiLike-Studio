package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScenePresetStoreTest {
    private val gameLayout = SceneLayerLayout(
        x = 0.08f,
        y = 0.12f,
        width = 0.72f,
        z = 0,
        locked = true,
        visible = true,
        opacity = 0.84f,
        crop = SceneCropState(zoom = 2.2f, panX = 0.3f, panY = -0.25f)
    )
    private val cameraLayout = SceneLayerLayout(
        x = 0.65f,
        y = 0.50f,
        width = 0.25f,
        z = 1,
        visible = false,
        opacity = 0.42f,
        rotationDegrees = 90
    )

    private fun preset(
        id: String = "scene-1",
        name: String = "Gameplay",
        layers: List<ScenePresetLayer> = listOf(
            ScenePresetLayer("window-1", "window", "Juego", gameLayout),
            ScenePresetLayer("camera-1", "camera", "Webcam", cameraLayout)
        )
    ) = ScenePreset(
        id = id,
        name = name,
        updatedAtEpochMillis = 1_765_000_000_000L,
        layers = layers,
        microphoneVolumePercent = 73,
        systemAudioVolumePercent = 61
    )

    @Test
    fun encodeDecodeRoundTripPreservesEveryLayerPropertyAndAudioLevel() {
        val original = preset()
        val decoded = ScenePresetStore.decode(ScenePresetStore.encode(listOf(original)))
        assertEquals(listOf(original), decoded)
    }

    @Test
    fun decodeClampsOutOfRangeGeometryBeforeItCanReachTheEditor() {
        val raw = ScenePresetStore.encode(listOf(preset()))
            .replace("\"x\":0.08", "\"x\":9.0")
            .replace("\"opacity\":0.84", "\"opacity\":5.0")
            .replace("\"cropZoom\":2.2", "\"cropZoom\":9.0")
        val game = ScenePresetStore.decode(raw).single().layers.first().layout
        assertEquals(0.28f, game.x, 0.0001f)
        assertEquals(1f, game.opacity, 0f)
        assertEquals(SceneCropPolicy.MAX_ZOOM, game.crop.zoom, 0f)
    }

    @Test
    fun namesAreTrimmedCollapsedAndBounded() {
        assertEquals("Escena de juego", ScenePresetStore.normalizeName("  Escena   de juego  "))
        assertFails { ScenePresetStore.normalizeName("   ") }
        assertFails { ScenePresetStore.normalizeName("x".repeat(ScenePresetStore.MAX_NAME_LENGTH + 1)) }
    }

    @Test
    fun upsertUsesCaseInsensitiveNameAndPreservesExistingId() {
        val updated = ScenePresetStore.upsert(
            listOf(preset()),
            preset(id = "new-id", name = " gameplay ")
        )
        assertEquals(1, updated.size)
        assertEquals("scene-1", updated.single().id)
        assertEquals("gameplay", updated.single().name)
    }

    @Test
    fun upsertRejectsNameCollisionAcrossDifferentIds() {
        val existing = listOf(preset(), preset(id = "scene-2", name = "Just chatting"))
        assertFails {
            ScenePresetStore.upsert(existing, preset(id = "scene-1", name = "Just chatting"))
        }
    }

    @Test
    fun presetLimitIsEnforcedButExistingPresetCanStillBeUpdated() {
        val full = (0 until ScenePresetStore.MAX_PRESETS).map { index ->
            preset(id = "scene-$index", name = "Scene $index")
        }
        val updated = ScenePresetStore.upsert(full, full.first().copy(name = "Scene 0 updated"))
        assertEquals(ScenePresetStore.MAX_PRESETS, updated.size)
        assertFails { ScenePresetStore.upsert(full, preset(id = "new", name = "Another scene")) }
    }

    @Test
    fun corruptOrUnknownSchemaIsRejectedInsteadOfOverwritingTheLibrary() {
        assertFails { ScenePresetStore.decode("not-json") }
        assertFails { ScenePresetStore.decode("""{"schemaVersion":99,"presets":[]}""") }
    }

    @Test
    fun layoutResolutionPrefersExactIdsThenFallsBackOnlyForUniqueKinds() {
        val saved = listOf(
            ScenePresetLayer("old-window", "window", "Juego", gameLayout),
            ScenePresetLayer("camera-1", "camera", "Webcam", cameraLayout)
        )
        val active = listOf(
            ScenePresetActiveLayer("new-window", "window"),
            ScenePresetActiveLayer("camera-1", "camera")
        )
        val resolved = ScenePresetStore.resolveLayouts(saved, active)
        assertEquals(2, resolved.size)
        assertEquals(gameLayout, resolved["new-window"])
        assertEquals(cameraLayout, resolved["camera-1"])
    }

    @Test
    fun ambiguousKindDoesNotGuessWhichSavedLayerToApply() {
        val saved = listOf(
            ScenePresetLayer("old-window-1", "window", "Juego 1", gameLayout),
            ScenePresetLayer("old-window-2", "window", "Juego 2", cameraLayout)
        )
        val resolved = ScenePresetStore.resolveLayouts(
            saved,
            listOf(ScenePresetActiveLayer("new-window", "window"))
        )
        assertTrue(resolved.isEmpty())
    }

    @Test
    fun deleteOnlyRemovesTheRequestedPreset() {
        val list = listOf(preset(), preset(id = "scene-2", name = "Just chatting"))
        val remaining = ScenePresetStore.delete(list, "scene-1")
        assertEquals(listOf("scene-2"), remaining.map { it.id })
        assertFalse(remaining.any { it.name == "Gameplay" })
    }

    private fun assertFails(block: () -> Unit) {
        var failed = false
        try {
            block()
        } catch (_: IllegalArgumentException) {
            failed = true
        } catch (_: org.json.JSONException) {
            failed = true
        }
        assertTrue("Expected operation to reject invalid input", failed)
    }
}
