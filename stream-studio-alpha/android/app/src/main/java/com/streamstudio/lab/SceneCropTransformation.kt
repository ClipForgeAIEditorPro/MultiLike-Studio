package com.streamstudio.lab

import android.graphics.Matrix
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation

/**
 * Per-source GPU crop applied by that source's Media3 decoder before it enters the
 * RootEncoder composition. Matrices are replaced atomically; the GL thread never
 * observes a matrix being mutated while a frame is being rendered.
 */
@UnstableApi
internal class SceneCropTransformation(
    initial: SceneCropState = SceneCropPolicy.DEFAULT
) : MatrixTransformation {

    private data class Snapshot(
        val crop: SceneCropState,
        val matrix: Matrix
    )

    @Volatile
    private var snapshot: Snapshot = createSnapshot(initial)

    fun update(crop: SceneCropState) {
        snapshot = createSnapshot(crop)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        require(inputWidth > 0 && inputHeight > 0) {
            "Video dimensions must be positive."
        }
        // Keep the decoder/output surface dimensions stable for RootEncoder.
        return Size(inputWidth, inputHeight)
    }

    override fun getMatrix(presentationTimeUs: Long): Matrix = snapshot.matrix

    // Keep the effect in the graph even at 1x: the crop state can change live
    // without rebuilding ExoPlayer's effect pipeline or interrupting the source.
    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    private fun createSnapshot(input: SceneCropState): Snapshot {
        val crop = SceneCropPolicy.clamp(input)
        val window = SceneCropPolicy.window(crop)
        val centerX = (window.left + window.right) / 2f
        val centerY = (window.bottom + window.top) / 2f
        val matrix = Matrix().apply {
            postTranslate(-centerX, -centerY)
            postScale(crop.zoom, crop.zoom)
        }
        return Snapshot(crop, matrix)
    }
}
