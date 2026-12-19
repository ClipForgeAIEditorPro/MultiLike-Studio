package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneLayoutPolicyTest {
    @Test
    fun windowStartsAsFullCanvasAndCameraAsPictureInPicture() {
        val game = SceneLayoutPolicy.defaultFor("window", 0)
        val camera = SceneLayoutPolicy.defaultFor("camera", 1)

        assertEquals(1f, game.width, 0.0001f)
        assertEquals(0f, game.x, 0.0001f)
        assertEquals(0f, game.y, 0.0001f)
        assertEquals(0.30f, camera.width, 0.0001f)
        assertTrue(camera.x > 0.5f)
        assertTrue(camera.y > 0.5f)
    }

    @Test
    fun clampKeepsLayerInsideCanvasAndAtUsableSize() {
        val value = SceneLayoutPolicy.clamp(
            SceneLayerLayout(x = 0.95f, y = 0.95f, width = 1.4f, z = -2)
        )

        assertEquals(1f, value.width, 0.0001f)
        assertEquals(0f, value.x, 0.0001f)
        assertEquals(0f, value.y, 0.0001f)
        assertEquals(0, value.z)
    }

    @Test
    fun clampUsesCanvasNormalizedHeightForSixteenByNinePictureInPicture() {
        val value = SceneLayoutPolicy.clamp(
            SceneLayerLayout(x = 0.6f, y = 0.95f, width = 0.4f, z = 1)
        )

        assertEquals(0.4f, value.width, 0.0001f)
        assertEquals(0.6f, value.y, 0.0001f)
        assertTrue(value.y + value.width <= 1.0001f)
    }

    @Test
    fun portraitRotationSwapsDestinationAspectAndStaysInsideCanvas() {
        val value = SceneLayoutPolicy.clamp(
            SceneLayerLayout(x = 0.9f, y = 0.9f, width = 0.4f, z = 1, rotationDegrees = 90)
        )
        val bounds = SceneLayoutPolicy.bounds(value)

        assertEquals(0.225f, bounds.width, 0.0001f)
        assertEquals(0.7111111f, bounds.height, 0.0001f)
        assertTrue(value.x + bounds.width <= 1.0001f)
        assertTrue(value.y + bounds.height <= 1.0001f)
    }

    @Test
    fun portraitRotationLimitsLandscapeSourceWidthToFitCanvas() {
        val value = SceneLayoutPolicy.clamp(
            SceneLayerLayout(x = 0f, y = 0f, width = 1f, z = 0, rotationDegrees = 270)
        )
        assertEquals(9f / 16f, value.width, 0.0001f)
        assertEquals(1f, SceneLayoutPolicy.bounds(value).height, 0.0001f)
    }

    @Test
    fun spriteTransformMatchesRotatedDestinationBounds() {
        val layout = SceneLayoutPolicy.clamp(
            SceneLayerLayout(x = 0.2f, y = 0.1f, width = 0.3f, z = 0, rotationDegrees = 90)
        )
        val transform = SceneLayoutPolicy.spriteTransform(layout)
        val bounds = SceneLayoutPolicy.bounds(layout)

        assertEquals(bounds.width, transform.scaleX, 0.0001f)
        assertEquals(bounds.height, transform.scaleY, 0.0001f)
        assertEquals(layout.x, transform.positionX, 0.0001f)
        assertEquals(layout.y, transform.positionY, 0.0001f)
        assertEquals(90, transform.rotationDegrees)
    }

    @Test
    fun rotateAroundCenterPreservesVisualCenterWhenCanvasAllows() {
        val start = SceneLayoutPolicy.clamp(
            SceneLayerLayout(x = 0.35f, y = 0.30f, width = 0.3f, z = 0)
        )
        val oldBounds = SceneLayoutPolicy.bounds(start)
        val oldCenterX = start.x + oldBounds.width / 2f
        val oldCenterY = start.y + oldBounds.height / 2f

        val rotated = SceneLayoutPolicy.rotateAroundCenter(start, 90)
        val newBounds = SceneLayoutPolicy.bounds(rotated)

        assertEquals(oldCenterX, rotated.x + newBounds.width / 2f, 0.0001f)
        assertEquals(oldCenterY, rotated.y + newBounds.height / 2f, 0.0001f)
        assertEquals(90, rotated.rotationDegrees)
    }

    @Test
    fun rotationNormalizationRoundsToQuarterTurns() {
        assertEquals(270, SceneLayoutPolicy.normalizeRotation(-90))
        assertEquals(90, SceneLayoutPolicy.normalizeRotation(88))
        assertEquals(0, SceneLayoutPolicy.normalizeRotation(361))
    }

    @Test
    fun clampPreservesLayerLockState() {
        val value = SceneLayoutPolicy.clamp(
            SceneLayerLayout(x = 0.4f, y = 0.3f, width = 0.3f, z = 1, locked = true)
        )

        assertTrue(value.locked)
        assertEquals(0.3f, value.width, 0.0001f)
    }

    @Test
    fun clampPreservesVisibilityAndLockState() {
        val hidden = SceneLayoutPolicy.clamp(
            SceneLayerLayout(
                x = 0.4f, y = 0.3f, width = 0.3f, z = 1,
                locked = true, visible = false
            )
        )

        assertTrue(hidden.locked)
        assertEquals(false, hidden.visible)
        assertEquals(0f, SceneLayerVisibilityPolicy.alpha(hidden.visible), 0f)
        assertEquals(1f, SceneLayerVisibilityPolicy.alpha(true), 0f)
    }

    @Test
    fun clampConstrainsOpacityAndVisibilityPolicyCombinesBoth() {
        val value = SceneLayoutPolicy.clamp(
            SceneLayerLayout(
                x = 0f, y = 0f, width = 0.3f, z = 0,
                visible = true, opacity = 1.8f
            )
        )
        assertEquals(1f, value.opacity, 0f)
        assertEquals(0.35f, SceneLayerVisibilityPolicy.alpha(true, 0.35f), 0f)
        assertEquals(0f, SceneLayerVisibilityPolicy.alpha(false, 0.35f), 0f)
        assertEquals(0f, SceneLayerVisibilityPolicy.alpha(true, 0f), 0f)
    }

    @Test
    fun nonFiniteOpacityFallsBackToFullyOpaque() {
        val value = SceneLayoutPolicy.clamp(
            SceneLayerLayout(
                x = 0f, y = 0f, width = 0.3f, z = 0,
                opacity = Float.NaN
            )
        )
        assertEquals(1f, value.opacity, 0f)
    }

    @Test
    fun defaultCropKeepsTheEntireSourceFrame() {
        val window = SceneCropPolicy.window(SceneCropPolicy.DEFAULT)
        assertEquals(-1f, window.left, 0.0001f)
        assertEquals(1f, window.right, 0.0001f)
        assertEquals(-1f, window.bottom, 0.0001f)
        assertEquals(1f, window.top, 0.0001f)
    }

    @Test
    fun centeredTwoTimesCropUsesTheMiddleHalfOfTheSource() {
        val window = SceneCropPolicy.window(SceneCropState(zoom = 2f))
        assertEquals(-0.5f, window.left, 0.0001f)
        assertEquals(0.5f, window.right, 0.0001f)
        assertEquals(-0.5f, window.bottom, 0.0001f)
        assertEquals(0.5f, window.top, 0.0001f)
    }

    @Test
    fun cropPanMovesTheSampleWindowWithinSourceBounds() {
        val right = SceneCropPolicy.window(SceneCropState(zoom = 2f, panX = 1f))
        val down = SceneCropPolicy.window(SceneCropState(zoom = 2f, panY = 1f))
        assertEquals(0f, right.left, 0.0001f)
        assertEquals(1f, right.right, 0.0001f)
        assertEquals(-1f, down.bottom, 0.0001f)
        assertEquals(0f, down.top, 0.0001f)
    }

    @Test
    fun cropClampBoundsZoomAndPanAndRejectsNonFiniteValues() {
        val high = SceneCropPolicy.clamp(SceneCropState(zoom = 9f, panX = 5f, panY = -5f))
        assertEquals(3f, high.zoom, 0f)
        assertEquals(1f, high.panX, 0f)
        assertEquals(-1f, high.panY, 0f)

        val invalid = SceneCropPolicy.clamp(
            SceneCropState(zoom = Float.NaN, panX = Float.POSITIVE_INFINITY, panY = Float.NaN)
        )
        assertEquals(SceneCropPolicy.DEFAULT, invalid)
    }

    @Test
    fun cropPanResetsWhenZoomReturnsToOne() {
        val value = SceneCropPolicy.clamp(SceneCropState(zoom = 1f, panX = 0.8f, panY = -0.7f))
        assertEquals(SceneCropPolicy.DEFAULT, value)
    }

    @Test
    fun layerClampPreservesOnlyAValidCropState() {
        val value = SceneLayoutPolicy.clamp(
            SceneLayerLayout(
                x = 0f, y = 0f, width = 0.3f, z = 0,
                crop = SceneCropState(zoom = 2.5f, panX = 2f, panY = -0.5f)
            )
        )
        assertEquals(2.5f, value.crop.zoom, 0f)
        assertEquals(1f, value.crop.panX, 0f)
        assertEquals(-0.5f, value.crop.panY, 0f)
    }

    @Test
    fun tinyLayerIsClampedToMinimumWidth() {
        val value = SceneLayoutPolicy.clamp(
            SceneLayerLayout(x = 0.9f, y = 0.9f, width = 0.01f, z = 3)
        )

        assertEquals(0.18f, value.width, 0.0001f)
        assertTrue(value.x <= 0.82f)
        assertTrue(value.y + 0.18f <= 1.0001f)
    }
}
