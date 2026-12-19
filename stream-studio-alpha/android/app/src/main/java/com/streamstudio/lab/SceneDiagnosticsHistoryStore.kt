package com.streamstudio.lab

import java.io.File

/**
 * Private, bounded session log for long hardware acceptance runs.
 * Each sample is already sanitized by ScenePipelineDiagnosticsFormatter.
 */
internal class SceneDiagnosticsHistoryStore(
    private val file: File,
    private val maxRecords: Int = MAX_RECORDS
) {
    init {
        require(maxRecords > 0) { "History capacity must be positive." }
    }

    @Synchronized
    fun reset() {
        file.parentFile?.mkdirs()
        file.writeText("", Charsets.UTF_8)
    }

    @Synchronized
    fun append(timestampMs: Long, snapshot: String): Boolean {
        if (countRecords() >= maxRecords) return false
        file.parentFile?.mkdirs()
        file.appendText("timestamp_ms=" + timestampMs + "\n", Charsets.UTF_8)
        file.appendText(snapshot + "\n\n", Charsets.UTF_8)
        return true
    }

    @Synchronized
    fun export(): String {
        if (!file.exists() || file.length() == 0L) {
            return "No hay un registro de rendimiento guardado. Inicia y detén una prueba primero."
        }
        val count = countRecords()
        val limitNote = if (count >= maxRecords) {
            "\nRegistro limitado a " + maxRecords + " muestras (aproximadamente 60 minutos)."
        } else {
            ""
        }
        return "MULTILIKE STUDIO · REGISTRO DE RENDIMIENTO\n" +
            "Muestras: " + count + "/" + maxRecords + limitNote + "\n\n" +
            file.readText(Charsets.UTF_8)
    }

    private fun countRecords(): Int {
        if (!file.exists()) return 0
        return file.useLines { lines ->
            lines.count { it.startsWith("timestamp_ms=") }
        }
    }

    companion object {
        const val MAX_RECORDS = 1_200
        const val FILE_RELATIVE_PATH = "diagnostics/dual-canvas-performance.txt"
    }
}