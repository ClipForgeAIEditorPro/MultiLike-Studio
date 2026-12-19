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
    fun tinyLayerIsClampedToMinimumWidth() {
        val value = SceneLayoutPolicy.clamp(
            SceneLayerLayout(x = 0.9f, y = 0.9f, width = 0.01f, z = 3)
        )

        assertEquals(0.18f, value.width, 0.0001f)
        assertTrue(value.x <= 0.82f)
        assertTrue(value.y <= 0.82f)
    }
}
