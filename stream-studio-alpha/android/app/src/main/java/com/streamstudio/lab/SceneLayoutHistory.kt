package com.streamstudio.lab

import java.util.ArrayDeque

/**
 * Bounded undo/redo history for scene transforms.
 * Snapshots are immutable maps keyed by stable source ID.
 */
internal class SceneLayoutHistory(
    private val maxEntries: Int = 40
) {
    private val undoEntries = ArrayDeque<Map<String, SceneLayerLayout>>()
    private val redoEntries = ArrayDeque<Map<String, SceneLayerLayout>>()

    val canUndo: Boolean
        get() = undoEntries.isNotEmpty()

    val canRedo: Boolean
        get() = redoEntries.isNotEmpty()

    fun clear() {
        undoEntries.clear()
        redoEntries.clear()
    }

    fun record(
        before: Map<String, SceneLayerLayout>,
        after: Map<String, SceneLayerLayout>
    ) {
        if (before == after || maxEntries <= 0) return
        undoEntries.addLast(LinkedHashMap(before))
        while (undoEntries.size > maxEntries) {
            undoEntries.removeFirst()
        }
        redoEntries.clear()
    }

    fun undo(current: Map<String, SceneLayerLayout>): Map<String, SceneLayerLayout>? {
        if (undoEntries.isEmpty()) return null
        redoEntries.addLast(LinkedHashMap(current))
        return undoEntries.removeLast()
    }

    fun redo(current: Map<String, SceneLayerLayout>): Map<String, SceneLayerLayout>? {
        if (redoEntries.isEmpty()) return null
        undoEntries.addLast(LinkedHashMap(current))
        while (undoEntries.size > maxEntries) {
            undoEntries.removeFirst()
        }
        return redoEntries.removeLast()
    }
}
