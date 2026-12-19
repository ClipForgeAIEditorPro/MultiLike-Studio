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
    fun tinyLayerIsClampedToMinimumWidth() {
        val value = SceneLayoutPolicy.clamp(
            SceneLayerLayout(x = 0.9f, y = 0.9f, width = 0.01f, z = 3)
        )

        assertEquals(0.18f, value.width, 0.0001f)
        assertTrue(value.x <= 0.82f)
        assertTrue(value.y + 0.18f <= 1.0001f)
    }
}
