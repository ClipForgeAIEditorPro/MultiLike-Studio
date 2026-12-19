package com.streamstudio.lab

internal data class SceneLayerLayout(
    val x: Float,
    val y: Float,
    val width: Float,
    val z: Int,
    val locked: Boolean = false,
    val visible: Boolean = true
)

internal object SceneLayoutPolicy {
    fun defaultFor(kind: String, index: Int): SceneLayerLayout {
        return if (kind == "window" && index == 0) {
            SceneLayerLayout(x = 0f, y = 0f, width = 1f, z = 0)
        } else {
            val offset = (index.coerceAtLeast(1) - 1) * 0.06f
            SceneLayerLayout(
                x = (0.66f - offset).coerceIn(0f, 0.70f),
                y = (0.64f - offset).coerceIn(0f, 0.70f),
                width = 0.30f,
                z = index
            )
        }
    }

    fun clamp(layout: SceneLayerLayout): SceneLayerLayout {
        val width = layout.width.coerceIn(0.18f, 1f)
        val height = if (width >= 0.999f) 1f else width * 9f / 16f
        return layout.copy(
            x = layout.x.coerceIn(0f, 1f - width),
            y = layout.y.coerceIn(0f, 1f - height),
            width = width,
            z = layout.z.coerceAtLeast(0)
        )
    }
}


internal object SceneLayerVisibilityPolicy {
    fun alpha(visible: Boolean): Float = if (visible) 1f else 0f
}
