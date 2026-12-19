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
        val original = ScenePresetStore.completeCanvasCompositions(preset())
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

    @Test
    fun portraitAndLandscapeCompositionsHaveIndependentGeometry() {
        val saved = ScenePresetStore.upsert(emptyList(), preset()).single()
        val landscape = saved.canvasCompositions.single {
            it.profile == SceneCanvasProfile.LANDSCAPE_16_9
        }
        val portrait = saved.canvasCompositions.single {
            it.profile == SceneCanvasProfile.PORTRAIT_9_16
        }
        val landscapeGame = landscape.layers.single { it.sourceId == "window-1" }
        val portraitGame = portrait.layers.single { it.sourceId == "window-1" }
        val portraitCamera = portrait.layers.single { it.sourceId == "camera-1" }

        assertEquals(0.72f, landscapeGame.width, 0.0001f)
        assertEquals(1f, portraitGame.width, 0f)
        assertEquals(1f, portraitGame.height, 0f)
        assertTrue(portraitGame.x != landscapeGame.x || portraitGame.width != landscapeGame.width)
        assertEquals(
            SceneCanvasCompositionPolicy.PORTRAIT_OVERLAY_WIDTH,
            portraitCamera.width,
            0.0001f
        )
        assertEquals(
            portraitCamera.width * SceneCanvasProfile.PORTRAIT_9_16.aspectRatio /
                SceneCanvasCompositionPolicy.DEFAULT_SOURCE_ASPECT,
            portraitCamera.height,
            0.0001f
        )
    }

    @Test
    fun updatingHorizontalLayoutPreservesSavedPortraitComposition() {
        val initial = ScenePresetStore.upsert(emptyList(), preset()).single()
        val portraitBefore = initial.canvasCompositions.single {
            it.profile == SceneCanvasProfile.PORTRAIT_9_16
        }
        val changedLayout = gameLayout.copy(x = 0.22f, width = 0.64f)
        val candidate = preset(layers = listOf(
            ScenePresetLayer("window-1", "window", "Juego", changedLayout),
            ScenePresetLayer("camera-1", "camera", "Webcam", cameraLayout)
        ))
        val updated = ScenePresetStore.upsert(listOf(initial), candidate).single()
        val portraitAfter = updated.canvasCompositions.single {
            it.profile == SceneCanvasProfile.PORTRAIT_9_16
        }
        val landscapeAfter = updated.canvasCompositions.single {
            it.profile == SceneCanvasProfile.LANDSCAPE_16_9
        }

        assertEquals(portraitBefore, portraitAfter)
        assertEquals(0.22f, landscapeAfter.layers.single { it.sourceId == "window-1" }.x, 0.0001f)
    }

    @Test
    fun replacingAUniqueSourceKindRebindsPortraitLayoutWithoutStaleIds() {
        val original = ScenePresetStore.upsert(emptyList(), preset()).single()
        val oldPortrait = original.canvasCompositions.single {
            it.profile == SceneCanvasProfile.PORTRAIT_9_16
        }
        val customCamera = oldPortrait.layers.single { it.sourceId == "camera-1" }
            .copy(x = 0.51f, y = 0.22f, width = 0.34f)

        val changedSources = preset(layers = listOf(
            ScenePresetLayer("window-1", "window", "Juego", gameLayout),
            ScenePresetLayer("camera-new", "camera", "Webcam nueva", cameraLayout)
        ))
        val updated = ScenePresetStore.upsert(
            listOf(original),
            changedSources.copy(
                canvasCompositions = listOf(
                    original.canvasCompositions.single {
                        it.profile == SceneCanvasProfile.LANDSCAPE_16_9
                    },
                    oldPortrait.copy(layers = listOf(
                        oldPortrait.layers.single { it.sourceId == "window-1" },
                        customCamera
                    ))
                )
            )
        ).single()
        val portrait = updated.canvasCompositions.single {
            it.profile == SceneCanvasProfile.PORTRAIT_9_16
        }

        assertEquals(setOf("window-1", "camera-new"), portrait.layers.map { it.sourceId }.toSet())
        val reboundCamera = portrait.layers.single { it.sourceId == "camera-new" }
        assertEquals("Webcam nueva", reboundCamera.displayName)
        assertEquals(0.51f, reboundCamera.x, 0.0001f)
        assertEquals(0.22f, reboundCamera.y, 0.0001f)
    }

    @Test
    fun ambiguousReplacementDoesNotGuessBetweenSameKindSources() {
        val original = ScenePresetStore.upsert(emptyList(), preset()).single()
        val savedPortrait = original.canvasCompositions.single {
            it.profile == SceneCanvasProfile.PORTRAIT_9_16
        }
        val twoWindows = preset(layers = listOf(
            ScenePresetLayer("window-new-1", "window", "Juego 1", gameLayout),
            ScenePresetLayer("window-new-2", "window", "Juego 2", cameraLayout)
        ))
        val updated = ScenePresetStore.upsert(
            listOf(original),
            twoWindows.copy(canvasCompositions = listOf(
                original.canvasCompositions.single {
                    it.profile == SceneCanvasProfile.LANDSCAPE_16_9
                },
                savedPortrait
            ))
        ).single()
        val portrait = updated.canvasCompositions.single {
            it.profile == SceneCanvasProfile.PORTRAIT_9_16
        }

        assertEquals(setOf("window-new-1", "window-new-2"), portrait.layers.map { it.sourceId }.toSet())
        assertFalse(portrait.layers.any { it.sourceId == "window-1" || it.sourceId == "camera-1" })
    }

    @Test
    fun rotatedLayerAspectUsesItsAlreadyRotatedCanvasBounds() {
        val layout = SceneLayoutPolicy.clamp(
            SceneLayerLayout(x = 0.3f, y = 0.2f, width = 0.3f, z = 0, rotationDegrees = 90)
        )
        val bounds = SceneLayoutPolicy.bounds(layout)
        val rotatedLayer = SceneCanvasLayerLayout(
            sourceId = "window-1",
            kind = "window",
            displayName = "Juego",
            x = layout.x,
            y = layout.y,
            width = bounds.width,
            height = bounds.height,
            z = 0,
            rotationDegrees = 90
        )
        assertEquals(
            9f / 16f,
            SceneCanvasCompositionPolicy.frameAspectRatio(
                SceneCanvasProfile.LANDSCAPE_16_9,
                rotatedLayer
            ),
            0.0001f
        )
    }

    @Test
    fun schemaV1LibraryMigratesToBothCanvasFormats() {
        val legacy = """{"schemaVersion":1,"presets":[{"id":"scene-1","name":"Gameplay","updatedAtEpochMillis":1765000000000,"layers":[{"sourceId":"window-1","kind":"window","displayName":"Juego","x":0.08,"y":0.12,"width":0.72,"z":0,"locked":true,"visible":true,"opacity":0.84,"rotationDegrees":0,"cropZoom":1.0,"cropPanX":0.0,"cropPanY":0.0},{"sourceId":"camera-1","kind":"camera","displayName":"Webcam","x":0.65,"y":0.50,"width":0.25,"z":1,"locked":false,"visible":false,"opacity":0.42,"rotationDegrees":90,"cropZoom":1.0,"cropPanX":0.0,"cropPanY":0.0}]}]}"""
        val migrated = ScenePresetStore.decode(legacy).single()

        assertEquals(2, migrated.canvasCompositions.size)
        assertTrue(migrated.canvasCompositions.any { it.profile == SceneCanvasProfile.LANDSCAPE_16_9 })
        assertTrue(migrated.canvasCompositions.any { it.profile == SceneCanvasProfile.PORTRAIT_9_16 })
        assertEquals(1f, migrated.canvasCompositions.single {
            it.profile == SceneCanvasProfile.PORTRAIT_9_16
        }.layers.first { it.sourceId == "window-1" }.width, 0f)
    }

    @Test
    fun portraitFillCropUsesAspectRatioAndAllowsUserPanInsideSafeWindow() {
        val fill = SceneCanvasCropPolicy.geometry(
            sourceAspectRatio = 16f / 9f,
            frameAspectRatio = 9f / 16f
        )
        assertEquals(256f / 81f, fill.scaleX, 0.0001f)
        assertEquals(1f, fill.scaleY, 0f)
        assertEquals(0f, fill.centerX, 0f)

        val panned = SceneCanvasCropPolicy.geometry(
            sourceAspectRatio = 16f / 9f,
            frameAspectRatio = 9f / 16f,
            crop = SceneCropState(zoom = 2f, panX = 1f)
        )
        assertTrue(panned.scaleX > fill.scaleX)
        assertTrue(panned.centerX > 0f)
        assertTrue(panned.centerX < 1f / fill.scaleX)
    }

    @Test
    fun cropGeometryAccountsForRotationBeforeFillingTheCanvasFrame() {
        val unrotated = SceneCanvasCropPolicy.geometry(
            sourceAspectRatio = 16f / 9f,
            frameAspectRatio = 9f / 16f
        )
        val rotated = SceneCanvasCropPolicy.geometry(
            sourceAspectRatio = 16f / 9f,
            frameAspectRatio = 9f / 16f,
            rotationDegrees = 90
        )
        assertEquals(256f / 81f, unrotated.scaleX, 0.0001f)
        assertEquals(1f, unrotated.scaleY, 0f)
        assertEquals(1f, rotated.scaleX, 0f)
        assertEquals(1f, rotated.scaleY, 0f)
    }

    @Test
    fun canvasCompositionCodecRoundTripsBothProfiles() {
        val preset = ScenePresetStore.upsert(emptyList(), preset()).single()
        val encoded = ScenePresetStore.encodeCanvasCompositionsJson(preset.canvasCompositions)
        val decoded = ScenePresetStore.decodeCanvasCompositionsJson(encoded)
        assertEquals(preset.canvasCompositions, decoded)
    }

    @Test
    fun resolveCanvasLayoutsPrefersExactSourceAndUsesOnlyUniqueKindFallback() {
        val stored = ScenePresetStore.upsert(emptyList(), preset()).single()
        val portrait = stored.canvasCompositions.single {
            it.profile == SceneCanvasProfile.PORTRAIT_9_16
        }
        val resolved = ScenePresetStore.resolveCanvasLayouts(
            portrait,
            listOf(
                ScenePresetActiveLayer("new-window", "window"),
                ScenePresetActiveLayer("camera-1", "camera")
            )
        )
        assertEquals(2, resolved.size)
        assertTrue(resolved.containsKey("new-window"))
        assertTrue(resolved.containsKey("camera-1"))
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
