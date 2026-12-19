package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneLayoutHistoryTest {
    private val original = mapOf(
        "game" to SceneLayerLayout(x = 0f, y = 0f, width = 1f, z = 0),
        "camera" to SceneLayerLayout(x = 0.68f, y = 0.62f, width = 0.30f, z = 1)
    )
    private val moved = mapOf(
        "game" to SceneLayerLayout(x = 0f, y = 0f, width = 1f, z = 0),
        "camera" to SceneLayerLayout(x = 0.40f, y = 0.50f, width = 0.35f, z = 1)
    )

    @Test
    fun undoRestoresPreviousSnapshotAndRedoRestoresLatest() {
        val history = SceneLayoutHistory()
        history.record(original, moved)

        assertTrue(history.canUndo)
        assertFalse(history.canRedo)
        assertEquals(original, history.undo(moved))
        assertTrue(history.canRedo)
        assertEquals(moved, history.redo(original))
        assertTrue(history.canUndo)
    }

    @Test
    fun newEditAfterUndoClearsRedoBranch() {
        val history = SceneLayoutHistory()
        val alternate = moved.toMutableMap().apply {
            put("camera", SceneLayerLayout(x = 0.12f, y = 0.20f, width = 0.28f, z = 1))
        }
        history.record(original, moved)
        assertEquals(original, history.undo(moved))

        history.record(original, alternate)

        assertFalse(history.canRedo)
        assertEquals(original, history.undo(alternate))
    }

    @Test
    fun ignoresNoOpSnapshotsAndEmptyUndoRedo() {
        val history = SceneLayoutHistory()
        history.record(original, original)

        assertFalse(history.canUndo)
        assertFalse(history.canRedo)
        assertNull(history.undo(original))
        assertNull(history.redo(original))
    }

    @Test
    fun lockChangesAreUndoableAndRedoable() {
        val history = SceneLayoutHistory()
        val locked = original.toMutableMap().apply {
            put("camera", getValue("camera").copy(locked = true))
        }

        history.record(original, locked)

        assertEquals(original, history.undo(locked))
        assertEquals(locked, history.redo(original))
    }

    @Test
    fun visibilityChangesAreUndoableAndRedoable() {
        val history = SceneLayoutHistory()
        val hidden = original.toMutableMap().apply {
            put("camera", getValue("camera").copy(visible = false))
        }

        history.record(original, hidden)

        assertEquals(original, history.undo(hidden))
        assertEquals(hidden, history.redo(original))
    }

    @Test
    fun opacityChangesAreUndoableAndRedoable() {
        val history = SceneLayoutHistory()
        val translucent = original.toMutableMap().apply {
            put("camera", getValue("camera").copy(opacity = 0.42f))
        }

        history.record(original, translucent)

        assertEquals(original, history.undo(translucent))
        assertEquals(translucent, history.redo(original))
    }

    @Test
    fun rotationChangesAreUndoableAndRedoable() {
        val history = SceneLayoutHistory()
        val rotated = original.toMutableMap().apply {
            put("camera", getValue("camera").copy(rotationDegrees = 90))
        }

        history.record(original, rotated)

        assertEquals(original, history.undo(rotated))
        assertEquals(rotated, history.redo(original))
    }

    @Test
    fun cropChangesAreUndoableAndRedoable() {
        val history = SceneLayoutHistory()
        val cropped = original.toMutableMap().apply {
            put(
                "camera",
                getValue("camera").copy(
                    crop = SceneCropState(zoom = 2.4f, panX = 0.35f, panY = -0.6f)
                )
            )
        }

        history.record(original, cropped)

        assertEquals(original, history.undo(cropped))
        assertEquals(cropped, history.redo(original))
    }

    @Test
    fun boundsUndoHistory() {
        val history = SceneLayoutHistory(maxEntries = 2)
        val second = mapOf("game" to SceneLayerLayout(0.1f, 0f, 1f, 0))
        val third = mapOf("game" to SceneLayerLayout(0.2f, 0f, 1f, 0))
        val fourth = mapOf("game" to SceneLayerLayout(0.3f, 0f, 1f, 0))

        history.record(original, second)
        history.record(second, third)
        history.record(third, fourth)

        assertEquals(third, history.undo(fourth))
        assertEquals(second, history.undo(third))
        assertNull(history.undo(second))
    }
}
