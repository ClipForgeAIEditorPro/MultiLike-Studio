package com.streamstudio.lab

import android.graphics.Matrix
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation

/**
 * Canvas-aware Media3 crop. It fills each independent output frame before the
 * RootEncoder GL layer positions/rotates that source on the canvas.
 */
@UnstableApi
internal class SceneCanvasCropTransformation(
    private val profile: SceneCanvasProfile,
    initial: SceneCanvasLayerLayout
) : MatrixTransformation {

    private data class Snapshot(
        val sourceAspectRatio: Float,
        val crop: SceneCropState,
        val matrix: Matrix
    )

    @Volatile
    private var snapshot = createSnapshot(
        initial.sourceAspectRatio,
        initial.crop,
        initial.rotationDegrees,
        initial.width,
        initial.height
    )

    @Volatile
    private var frameWidth = initial.width

    @Volatile
    private var frameHeight = initial.height

    @Volatile
    private var rotationDegrees = initial.rotationDegrees

    fun update(layout: SceneCanvasLayerLayout) {
        frameWidth = layout.width
        frameHeight = layout.height
        rotationDegrees = layout.rotationDegrees
        snapshot = createSnapshot(
            layout.sourceAspectRatio,
            layout.crop,
            layout.rotationDegrees,
            layout.width,
            layout.height
        )
    }

    fun updateSourceAspectRatio(sourceAspectRatio: Float) {
        val current = snapshot
        val safeAspect = sourceAspectRatio.takeIf { it.isFinite() && it in 0.25f..4f }
            ?: current.sourceAspectRatio
        snapshot = createSnapshot(
            safeAspect,
            current.crop,
            rotationDegrees,
            frameWidth,
            frameHeight
        )
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        require(inputWidth > 0 && inputHeight > 0) {
            "Video dimensions must be positive."
        }
        // The output dimensions remain stable for the SurfaceTexture consumed by RootEncoder.
        return Size(inputWidth, inputHeight)
    }

    override fun getMatrix(presentationTimeUs: Long): Matrix = snapshot.matrix

    // The matrix can be updated live without rebuilding the ExoPlayer effect graph.
    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    private fun createSnapshot(
        sourceAspectRatio: Float,
        crop: SceneCropState,
        rotation: Int,
        width: Float,
        height: Float
    ): Snapshot {
        val safeAspect = sourceAspectRatio.takeIf { it.isFinite() && it in 0.25f..4f }
            ?: SceneCanvasCompositionPolicy.DEFAULT_SOURCE_ASPECT
        val safeWidth = width.takeIf { it.isFinite() && it > 0f } ?: 1f
        val safeHeight = height.takeIf { it.isFinite() && it > 0f } ?: 1f
        val safeCrop = SceneCropPolicy.clamp(crop)
        val frameAspect = SceneCanvasCompositionPolicy.frameAspectRatio(
            profile,
            SceneCanvasLayerLayout(
                sourceId = "crop",
                kind = "window",
                displayName = "crop",
                x = 0f,
                y = 0f,
                width = safeWidth,
                height = safeHeight,
                z = 0,
                rotationDegrees = rotation,
                sourceAspectRatio = safeAspect,
                crop = safeCrop
            )
        )
        val geometry = SceneCanvasCropPolicy.geometry(
            sourceAspectRatio = safeAspect,
            frameAspectRatio = frameAspect,
            crop = safeCrop,
            rotationDegrees = rotation
        )
        val matrix = Matrix().apply {
            postTranslate(-geometry.centerX, -geometry.centerY)
            postScale(geometry.scaleX, geometry.scaleY)
        }
        return Snapshot(safeAspect, safeCrop, matrix)
    }
}
