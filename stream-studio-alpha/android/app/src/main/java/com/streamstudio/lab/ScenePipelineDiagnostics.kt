package com.streamstudio.lab

import java.util.Locale

internal data class SceneInputPerformanceSample(
    val displayName: String,
    val decoderName: String?,
    val width: Int,
    val height: Int,
    val droppedFrames: Long,
    val decoderInitMs: Long?,
    val firstFrameMs: Long?,
    val averageProcessingOffsetMs: Double?,
    val codecErrors: Int,
    val lastPlayerError: String?
)

internal data class SceneCanvasPerformanceSample(
    val label: String,
    val width: Int,
    val height: Int,
    val targetFps: Int,
    val targetBitrateKbps: Int,
    val currentOutputBitrateKbps: Long?,
    val rtspPlayerCount: Int,
    val inputs: List<SceneInputPerformanceSample>,
    val actualOutputFps: Int? = null
)

internal data class SceneDevicePerformanceSample(
    val availableMemoryMb: Long?,
    val lowMemory: Boolean?,
    val thermalStatus: Int?,
    val appPssMb: Long? = null,
    val appCpuPercent: Double? = null
)

/**
 * Formats diagnostics without presenting encoder targets as measured FPS.
 * Source URLs, RTMP endpoints and stream keys are intentionally not accepted
 * by this formatter, so they cannot leak into UI status text.
 */


/** Normalizes this process' CPU time to total available CPU capacity. */
internal object SceneProcessCpuPolicy {
    fun percent(cpuDeltaMs: Long, elapsedDeltaMs: Long, processorCount: Int): Double? {
        if (cpuDeltaMs < 0L || elapsedDeltaMs <= 0L || processorCount <= 0) return null
        return (cpuDeltaMs.toDouble() * 100.0 /
            (elapsedDeltaMs.toDouble() * processorCount.toDouble())).coerceIn(0.0, 100.0)
    }
}

internal object ScenePipelineDiagnosticsFormatter {
    fun format(
        device: SceneDevicePerformanceSample,
        canvases: List<SceneCanvasPerformanceSample>
    ): String {
        val memoryParts = mutableListOf<String>()
        device.appPssMb?.let { memoryParts += "RAM app PSS " + it + "MB" }
        memoryParts += device.availableMemoryMb?.let { "RAM libre " + it + "MB" } ?: "RAM libre N/D"
        device.appCpuPercent?.let {
            memoryParts += "CPU app ~" + String.format(Locale.US, "%.1f", it) + "%"
        }
        memoryParts += "térmica " + thermalLabel(device.thermalStatus)
        if (device.lowMemory == true) memoryParts += "memoria baja"
        val deviceLine = memoryParts.joinToString(" · ")

        if (canvases.isEmpty()) return "Diagnóstico de emisión · " + deviceLine + "\nSin lienzos activos."

        val canvasLines = canvases.map { canvas ->
            val currentBitrate = canvas.currentOutputBitrateKbps
                ?.let { " · bitrate salida " + it + "kb/s" }
                ?: ""
            val outputFps = canvas.actualOutputFps
                ?.let { " · FPS salida RootEncoder " + it }
                ?: " · FPS salida RootEncoder N/D"
            val header = canvas.label + " " + canvas.width + "x" + canvas.height +
                " · " + canvas.targetFps + "fps objetivo · " +
                canvas.targetBitrateKbps + "kb/s objetivo" + currentBitrate + outputFps +
                " · " + canvas.rtspPlayerCount + " decodificadores RTSP"

            val inputLines = canvas.inputs.map { input ->
                val name = safeLabel(input.displayName)
                val decoder = input.decoderName?.let { safeLabel(it) } ?: "decodificador pendiente"
                val size = if (input.width > 0 && input.height > 0) {
                    input.width.toString() + "x" + input.height
                } else {
                    "tamaño N/D"
                }
                val startup = input.firstFrameMs?.let { " · primer frame " + it + "ms" } ?: ""
                val init = input.decoderInitMs?.let { " · init " + it + "ms" } ?: ""
                val offset = input.averageProcessingOffsetMs?.let {
                    " · proc " + String.format(Locale.US, "%+.1f", it) + "ms"
                } ?: ""
                val error = input.lastPlayerError?.let { " · error " + safeLabel(it) } ?: ""
                "  " + name + ": " + decoder + " · " + size +
                    " · drops " + input.droppedFrames + startup + init + offset + error +
                    if (input.codecErrors > 0) " · codec errors " + input.codecErrors else ""
            }
            (listOf(header) + inputLines).joinToString("\n")
        }

        return (listOf("DIAGNÓSTICO DE EMISIÓN · " + deviceLine) + canvasLines)
            .joinToString("\n")
    }

    fun thermalLabel(status: Int?): String = when (status) {
        null -> "N/D"
        0 -> "normal"
        1 -> "ligera"
        2 -> "moderada"
        3 -> "severa"
        4 -> "crítica"
        5 -> "emergencia"
        6 -> "apagado"
        else -> "desconocida"
    }

    private fun safeLabel(value: String): String =
        value.replace(Regex("[^\\p{L}\\p{N} _.-]"), "").trim().take(20).ifBlank { "fuente" }
}