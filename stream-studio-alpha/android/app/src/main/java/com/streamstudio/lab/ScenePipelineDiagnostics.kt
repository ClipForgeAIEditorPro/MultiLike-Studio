package com.streamstudio.lab

import java.util.Locale

internal data class SceneInputPerformanceSample(
    val displayName: String,
    val decoderName: String?,
    val width: Int,
    val height: Int,
    val droppedFrames: Long,
    val droppedFramesLastWindow: Long = 0L,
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



/**
 * Produces advisory actions only. It never changes output profiles while a
 * broadcast is active, because doing so would require rebuilding encoders.
 */
internal object ScenePerformanceRecommendationPolicy {
    fun recommend(
        device: SceneDevicePerformanceSample,
        canvases: List<SceneCanvasPerformanceSample>
    ): String {
        val thermal = device.thermalStatus
        if (thermal != null && thermal >= 5) {
            return "ALTO RIESGO: detén la prueba ahora; Android informa temperatura de emergencia."
        }
        if (thermal != null && thermal >= 4) {
            return "DETENER PRUEBA: temperatura crítica. Deja enfriar el teléfono antes de continuar."
        }
        if (thermal != null && thermal >= 3) {
            return "REDUCIR CARGA: temperatura severa. Detén el directo de prueba o usa un solo lienzo."
        }
        if (device.lowMemory == true) {
            return "REDUCIR CARGA: Android informa poca memoria disponible. Cierra otras apps y reduce fuentes."
        }
        if (canvases.isEmpty()) {
            return "SIN EMISIÓN ACTIVA: no hay salidas para evaluar todavía."
        }

        val weakOutput = canvases.any { canvas ->
            val fps = canvas.actualOutputFps
            fps != null && canvas.targetFps > 0 && fps < canvas.targetFps * 0.8
        }
        if (weakOutput) {
            return "REVISAR ENCODER: los FPS de salida están por debajo del 80% del objetivo. Prueba el siguiente perfil inferior."
        }

        val droppedBurst = canvases.any { canvas ->
            canvas.inputs.any { it.droppedFramesLastWindow >= 8L }
        }
        if (droppedBurst) {
            return "REVISAR DECODIFICACIÓN: se descartaron muchos cuadros en los últimos 3 segundos. Reduce fuentes o resolución de entrada."
        }

        val highCpu = device.appCpuPercent != null && device.appCpuPercent >= 70.0
        if (highCpu) {
            return "REVISAR CPU: MultiLike está usando mucha capacidad de proceso. Reduce fuentes o evita tareas en segundo plano."
        }

        return "CARGA SIN ALERTAS: continúa midiendo FPS, temperatura y sincronización."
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

        if (canvases.isEmpty()) return "Diagnóstico de emisión · " + deviceLine + "\nSin lienzos activos.\n" +
            ScenePerformanceRecommendationPolicy.recommend(device, canvases)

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
                    " · drops " + input.droppedFramesLastWindow + "/3s (total " +
                    input.droppedFrames + ")" + startup + init + offset + error +
                    if (input.codecErrors > 0) " · codec errors " + input.codecErrors else ""
            }
            (listOf(header) + inputLines).joinToString("\n")
        }

        return (listOf(
            "DIAGNÓSTICO DE EMISIÓN · " + deviceLine,
            ScenePerformanceRecommendationPolicy.recommend(device, canvases)
        ) + canvasLines).joinToString("\n")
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