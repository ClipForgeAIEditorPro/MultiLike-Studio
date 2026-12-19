package com.streamstudio.lab

internal object PcCapturePipelineFormatter {
    fun label(
        kind: String,
        captureBackend: String,
        captureProcessing: String
    ): String? {
        if (kind != "window") return null

        return when {
            captureBackend == "gdi" -> "Ventana: GDI"
            captureBackend == "wgc" && captureProcessing == "qsv-vpp" ->
                "Ventana: WGC + GPU Intel"
            captureBackend == "wgc" && captureProcessing == "compatible-fallback" ->
                "Ventana: WGC compatible"
            captureBackend == "wgc" -> "Ventana: WGC"
            else -> null
        }
    }
}
