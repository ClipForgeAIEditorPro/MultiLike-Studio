package com.streamstudio.lab

internal data class SceneCropState(
    val zoom: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f
)

internal data class SceneCropWindow(
    val left: Float,
    val right: Float,
    val bottom: Float,
    val top: Float
)

/**
 * Per-source crop geometry in normalized device coordinates.
 * Positive panY moves the sampled window down the source image.
 */
internal object SceneCropPolicy {
    val DEFAULT = SceneCropState()
    const val MIN_ZOOM = 1f
    const val MAX_ZOOM = 3f

    fun clamp(input: SceneCropState): SceneCropState {
        val zoom = (if (input.zoom.isFinite()) input.zoom else MIN_ZOOM)
            .coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (zoom <= MIN_ZOOM) return DEFAULT
        return SceneCropState(
            zoom = zoom,
            panX = (if (input.panX.isFinite()) input.panX else 0f).coerceIn(-1f, 1f),
            panY = (if (input.panY.isFinite()) input.panY else 0f).coerceIn(-1f, 1f)
        )
    }

    fun window(input: SceneCropState): SceneCropWindow {
        val safe = clamp(input)
        val halfExtent = 1f / safe.zoom
        val panTravel = 1f - halfExtent
        val centerX = safe.panX * panTravel
        val centerY = -safe.panY * panTravel
        return SceneCropWindow(
            left = centerX - halfExtent,
            right = centerX + halfExtent,
            bottom = centerY - halfExtent,
            top = centerY + halfExtent
        )
    }
}

internal data class SceneLayerLayout(
    val x: Float,
    val y: Float,
    val width: Float,
    val z: Int,
    val locked: Boolean = false,
    val visible: Boolean = true,
    val opacity: Float = 1f,
    val rotationDegrees: Int = 0,
    val crop: SceneCropState = SceneCropPolicy.DEFAULT
)

internal data class SceneLayerBounds(val width: Float, val height: Float)

internal data class SceneLayerSpriteTransform(
    val scaleX: Float,
    val scaleY: Float,
    val positionX: Float,
    val positionY: Float,
    val rotationDegrees: Int
)

internal object SceneLayoutPolicy {
    private const val MIN_WIDTH = 0.18f
    private const val PORTRAIT_WIDTH_LIMIT = 9f / 16f

    fun normalizeRotation(degrees: Int): Int {
        val normalized = ((degrees % 360) + 360) % 360
        return (((normalized + 45) / 90) * 90) % 360
    }

    fun bounds(layout: SceneLayerLayout): SceneLayerBounds =
        bounds(layout.width, normalizeRotation(layout.rotationDegrees))

    private fun bounds(width: Float, rotation: Int): SceneLayerBounds {
        return if (rotation == 90 || rotation == 270) {
            SceneLayerBounds(width * 9f / 16f, width * 16f / 9f)
        } else {
            // Equal normalized X/Y percentages preserve 16:9 on a 16:9 canvas.
            SceneLayerBounds(width, width)
        }
    }

    fun clamp(layout: SceneLayerLayout): SceneLayerLayout {
        val rotation = normalizeRotation(layout.rotationDegrees)
        val maxWidth = if (rotation == 90 || rotation == 270) PORTRAIT_WIDTH_LIMIT else 1f
        val requestedWidth = if (layout.width.isFinite()) layout.width else 0.30f
        val width = requestedWidth.coerceIn(MIN_WIDTH, maxWidth)
        val box = bounds(width, rotation)
        val x = if (layout.x.isFinite()) layout.x else 0f
        val y = if (layout.y.isFinite()) layout.y else 0f
        return layout.copy(
            x = x.coerceIn(0f, 1f - box.width),
            y = y.coerceIn(0f, 1f - box.height),
            width = width,
            z = layout.z.coerceAtLeast(0),
            opacity = if (layout.opacity.isFinite()) layout.opacity.coerceIn(0f, 1f) else 1f,
            rotationDegrees = rotation,
            crop = SceneCropPolicy.clamp(layout.crop)
        )
    }

    fun spriteTransform(layout: SceneLayerLayout): SceneLayerSpriteTransform {
        val safe = clamp(layout)
        val box = bounds(safe)
        return SceneLayerSpriteTransform(
            scaleX = box.width,
            scaleY = box.height,
            positionX = safe.x,
            positionY = safe.y,
            rotationDegrees = safe.rotationDegrees
        )
    }

    fun rotateAroundCenter(layout: SceneLayerLayout, newDegrees: Int): SceneLayerLayout {
        val current = clamp(layout)
        val oldBox = bounds(current)
        val centerX = current.x + oldBox.width / 2f
        val centerY = current.y + oldBox.height / 2f
        val rotation = normalizeRotation(newDegrees)
        val maxWidth = if (rotation == 90 || rotation == 270) PORTRAIT_WIDTH_LIMIT else 1f
        val width = current.width.coerceAtMost(maxWidth)
        val newBox = bounds(width, rotation)
        return clamp(current.copy(
            x = centerX - newBox.width / 2f,
            y = centerY - newBox.height / 2f,
            width = width,
            rotationDegrees = rotation
        ))
    }

    fun resizeAroundCenter(layout: SceneLayerLayout, requestedWidth: Float): SceneLayerLayout {
        val current = clamp(layout)
        val oldBox = bounds(current)
        val centerX = current.x + oldBox.width / 2f
        val centerY = current.y + oldBox.height / 2f
        val rotation = current.rotationDegrees
        val maxWidth = if (rotation == 90 || rotation == 270) PORTRAIT_WIDTH_LIMIT else 1f
        val width = (if (requestedWidth.isFinite()) requestedWidth else MIN_WIDTH)
            .coerceIn(MIN_WIDTH, maxWidth)
        val newBox = bounds(width, rotation)
        return clamp(current.copy(
            x = centerX - newBox.width / 2f,
            y = centerY - newBox.height / 2f,
            width = width
        ))
    }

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
}

internal object SceneLayerVisibilityPolicy {
    fun alpha(visible: Boolean, opacity: Float = 1f): Float {
        if (!visible) return 0f
        return if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f
    }
}
