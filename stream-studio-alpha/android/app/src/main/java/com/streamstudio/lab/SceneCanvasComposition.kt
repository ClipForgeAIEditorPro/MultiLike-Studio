package com.streamstudio.lab

import kotlin.math.max

/**
 * A frame in one specific output canvas. Coordinates are normalized to that
 * canvas; they are deliberately independent from SceneLayerLayout, which is
 * the legacy editor's single horizontal composition.
 */
internal data class SceneCanvasLayerLayout(
    val sourceId: String,
    val kind: String,
    val displayName: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val z: Int,
    val locked: Boolean = false,
    val visible: Boolean = true,
    val opacity: Float = 1f,
    val rotationDegrees: Int = 0,
    val sourceAspectRatio: Float = SceneCanvasCompositionPolicy.DEFAULT_SOURCE_ASPECT,
    val crop: SceneCropState = SceneCropPolicy.DEFAULT
)

internal data class SceneCanvasComposition(
    val profile: SceneCanvasProfile,
    val layers: List<SceneCanvasLayerLayout>
)

internal data class SceneCanvasCropGeometry(
    val scaleX: Float,
    val scaleY: Float,
    val centerX: Float,
    val centerY: Float
)

/**
 * Computes fill-crop plus user zoom/pan for an individual layer's frame.
 * scaleX/scaleY are in normalized device coordinates (NDC).
 */
internal object SceneCanvasCropPolicy {
    fun geometry(
        sourceAspectRatio: Float,
        frameAspectRatio: Float,
        crop: SceneCropState = SceneCropPolicy.DEFAULT,
        rotationDegrees: Int = 0
    ): SceneCanvasCropGeometry {
        require(sourceAspectRatio.isFinite() && sourceAspectRatio in 0.25f..4f) {
            "Source aspect ratio is not supported."
        }
        require(frameAspectRatio.isFinite() && frameAspectRatio in 0.25f..4f) {
            "Canvas frame aspect ratio is not supported."
        }
        val rotation = SceneLayoutPolicy.normalizeRotation(rotationDegrees)
        val sourceFrameAspectRatio = if (rotation == 90 || rotation == 270) {
            1f / frameAspectRatio
        } else {
            frameAspectRatio
        }
        val safeCrop = SceneCropPolicy.clamp(crop)
        val baseScaleX = max(1f, sourceAspectRatio / sourceFrameAspectRatio)
        val baseScaleY = max(1f, sourceFrameAspectRatio / sourceAspectRatio)
        val scaleX = baseScaleX * safeCrop.zoom
        val scaleY = baseScaleY * safeCrop.zoom
        val remainingPanX = (1f / baseScaleX) - (1f / scaleX)
        val remainingPanY = (1f / baseScaleY) - (1f / scaleY)
        return SceneCanvasCropGeometry(
            scaleX = scaleX,
            scaleY = scaleY,
            centerX = safeCrop.panX * remainingPanX,
            centerY = -safeCrop.panY * remainingPanY
        )
    }
}

/** Creates and validates independent default compositions for both output formats. */
internal object SceneCanvasCompositionPolicy {
    const val DEFAULT_SOURCE_ASPECT = 16f / 9f
    const val PORTRAIT_OVERLAY_WIDTH = 0.38f
    const val PORTRAIT_OVERLAY_X = 0.58f
    const val PORTRAIT_OVERLAY_Y = 0.04f

    fun defaultCompositions(
        layers: List<ScenePresetLayer>
    ): List<SceneCanvasComposition> = listOf(
        createDefault(SceneCanvasProfile.LANDSCAPE_16_9, layers),
        createDefault(SceneCanvasProfile.PORTRAIT_9_16, layers)
    )

    fun createDefault(
        profile: SceneCanvasProfile,
        sourceLayers: List<ScenePresetLayer>
    ): SceneCanvasComposition {
        require(sourceLayers.size in 1..2) { "A canvas must contain one or two video layers." }
        require(sourceLayers.map { it.sourceId }.distinct().size == sourceLayers.size) {
            "A canvas cannot contain duplicate source identifiers."
        }
        val ordered = sourceLayers.sortedWith(compareBy<ScenePresetLayer> { it.layout.z }.thenBy { it.sourceId })
        val result = when (profile) {
            SceneCanvasProfile.LANDSCAPE_16_9 -> ordered.mapIndexed { index, layer ->
                val safe = SceneLayoutPolicy.clamp(layer.layout)
                val bounds = SceneLayoutPolicy.bounds(safe)
                SceneCanvasLayerLayout(
                    sourceId = layer.sourceId,
                    kind = layer.kind,
                    displayName = layer.displayName,
                    x = safe.x,
                    y = safe.y,
                    width = bounds.width,
                    height = bounds.height,
                    z = safe.z.coerceAtLeast(0),
                    locked = safe.locked,
                    visible = safe.visible,
                    opacity = safe.opacity,
                    rotationDegrees = safe.rotationDegrees,
                    sourceAspectRatio = DEFAULT_SOURCE_ASPECT,
                    crop = safe.crop
                )
            }
            SceneCanvasProfile.PORTRAIT_9_16 -> createPortraitDefaults(profile, ordered)
        }
        return clamp(SceneCanvasComposition(profile, result))
    }

    fun clamp(composition: SceneCanvasComposition): SceneCanvasComposition {
        require(composition.layers.size in 1..2) { "A canvas must contain one or two video layers." }
        require(composition.layers.map { it.sourceId }.distinct().size == composition.layers.size) {
            "A canvas cannot contain duplicate source identifiers."
        }
        return composition.copy(
            layers = composition.layers.map { layer ->
                require(layer.sourceId.isNotBlank() && layer.sourceId.length <= 256)
                require(layer.kind == "window" || layer.kind == "camera")
                require(layer.displayName.isNotBlank() && layer.displayName.length <= 128)
                val width = finiteOr(layer.width, 0.30f).coerceIn(0.06f, 1f)
                val height = finiteOr(layer.height, 0.20f).coerceIn(0.06f, 1f)
                val x = finiteOr(layer.x, 0f).coerceIn(0f, 1f - width)
                val y = finiteOr(layer.y, 0f).coerceIn(0f, 1f - height)
                val sourceAspect = finiteOr(
                    layer.sourceAspectRatio,
                    DEFAULT_SOURCE_ASPECT
                ).coerceIn(0.25f, 4f)
                layer.copy(
                    x = x,
                    y = y,
                    width = width,
                    height = height,
                    z = layer.z.coerceAtLeast(0),
                    opacity = finiteOr(layer.opacity, 1f).coerceIn(0f, 1f),
                    rotationDegrees = SceneLayoutPolicy.normalizeRotation(layer.rotationDegrees),
                    sourceAspectRatio = sourceAspect,
                    crop = SceneCropPolicy.clamp(layer.crop)
                )
            }
        )
    }

    fun frameAspectRatio(
        profile: SceneCanvasProfile,
        layer: SceneCanvasLayerLayout
    ): Float {
        // width/height are the visible bounds after rotation, already expressed
        // in normalized canvas coordinates. Multiplying by the canvas ratio yields
        // the physical frame aspect; inverting again would undo the rotation twice.
        return layer.width / layer.height * profile.aspectRatio
    }

    private fun createPortraitDefaults(
        profile: SceneCanvasProfile,
        ordered: List<ScenePresetLayer>
    ): List<SceneCanvasLayerLayout> {
        val primary = ordered.firstOrNull { it.kind == "window" } ?: ordered.first()
        val secondary = ordered.firstOrNull { it.sourceId != primary.sourceId }
        val main = SceneCanvasLayerLayout(
            sourceId = primary.sourceId,
            kind = primary.kind,
            displayName = primary.displayName,
            x = 0f,
            y = 0f,
            width = 1f,
            height = 1f,
            z = 0,
            locked = primary.layout.locked,
            visible = primary.layout.visible,
            opacity = primary.layout.opacity,
            rotationDegrees = primary.layout.rotationDegrees,
            crop = primary.layout.crop
        )
        if (secondary == null) return listOf(main)

        val safeOverlayLayout = SceneLayoutPolicy.clamp(secondary.layout)
        val width = PORTRAIT_OVERLAY_WIDTH
        val height = width * profile.aspectRatio / DEFAULT_SOURCE_ASPECT
        val overlay = SceneCanvasLayerLayout(
            sourceId = secondary.sourceId,
            kind = secondary.kind,
            displayName = secondary.displayName,
            x = PORTRAIT_OVERLAY_X,
            y = PORTRAIT_OVERLAY_Y,
            width = width,
            height = height,
            z = 1,
            locked = safeOverlayLayout.locked,
            visible = safeOverlayLayout.visible,
            opacity = safeOverlayLayout.opacity,
            rotationDegrees = 0,
            crop = safeOverlayLayout.crop
        )
        return listOf(main, overlay)
    }

    private fun finiteOr(value: Float, fallback: Float): Float =
        if (value.isFinite()) value else fallback
}
