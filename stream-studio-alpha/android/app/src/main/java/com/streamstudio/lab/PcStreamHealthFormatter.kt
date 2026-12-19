package com.streamstudio.lab

internal data class PcStreamHealthSummary(
    val text: String,
    val warning: Boolean
)

internal object PcStreamHealthFormatter {
    fun summarize(streams: List<PcActiveStream>): PcStreamHealthSummary {
        val activeVideo = streams.filter {
            it.state == "active" && (it.kind == "window" || it.kind == "camera")
        }
        if (activeVideo.isEmpty()) {
            return PcStreamHealthSummary(
                text = "Captura de laptop: no hay vídeo activo",
                warning = false
            )
        }

        var hasWarning = false
        val details = activeVideo.map { stream ->
            val name = stream.displayName.take(18)
            val progress = stream.progress
            when {
                progress == null -> "$name: esperando métricas"
                progress.ageSeconds?.let { it > 8 } == true -> {
                    hasWarning = true
                    "$name: métricas desactualizadas"
                }
                else -> {
                    val targetFps = PcCaptureProfile.find(stream.captureProfile)?.fps ?: 30
                    val slow = progress.speed?.let { it < 0.95 } == true
                    val lowFps = progress.fps?.let { it < targetFps * 0.9 } == true
                    val lowCaptureFps = progress.captureFps?.let { it < targetFps * 0.9 } == true
                    val staleCapture = progress.captureFps != null &&
                        progress.captureFpsAgeSeconds?.let { it > 8 } == true
                    if (slow || lowFps || lowCaptureFps || staleCapture) hasWarning = true

                    buildString {
                        append(name)
                        progress.fps?.let {
                            append(" ")
                            append(String.format(java.util.Locale.US, "%.1f FPS salida", it))
                        }
                        progress.captureFps?.let {
                            append(" · ventana ")
                            append(String.format(java.util.Locale.US, "%.1f FPS", it))
                        }
                        if (staleCapture) append(" · métrica de ventana desactualizada")
                        progress.speed?.let {
                            append(" · ")
                            append(String.format(java.util.Locale.US, "%.2fx", it))
                        }
                        progress.bitrateKbps?.let {
                            append(" · ")
                            append(String.format(java.util.Locale.US, "%.0f kb/s", it))
                        }
                        progress.dropFrames?.takeIf { it > 0 }?.let {
                            append(" · descartes ")
                            append(it)
                        }
                        when {
                            slow -> append(" · lento (codificación)")
                            lowCaptureFps -> append(" · captura de ventana lenta")
                            lowFps -> append(" · FPS de salida bajos")
                        }
                    }
                }
            }
        }

        return PcStreamHealthSummary(
            text = "Captura laptop: " + details.joinToString(" | "),
            warning = hasWarning
        )
    }
}
