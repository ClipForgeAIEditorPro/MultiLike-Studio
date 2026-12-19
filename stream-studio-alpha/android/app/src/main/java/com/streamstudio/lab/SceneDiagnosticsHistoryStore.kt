package com.streamstudio.lab

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Private, bounded session log for long hardware acceptance runs.
 *
 * Samples are first written to a private pending file. A completed log becomes
 * visible to FileProvider only after the serialized writer has flushed every
 * sample and complete() has promoted the pending file into place.
 */
internal class SceneDiagnosticsHistoryStore(
    private val file: File,
    private val maxRecords: Int = MAX_RECORDS
) {
    private val pendingFile = File(file.parentFile, file.name + PENDING_SUFFIX)
    private var cachedPendingRecordCount: Int? = null

    init {
        require(maxRecords > 0) { "History capacity must be positive." }
    }

    @Synchronized
    fun reset() {
        file.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IllegalStateException("Could not create diagnostics directory.")
            }
        }
        deleteOrThrow(file)
        deleteOrThrow(pendingFile)
        pendingFile.writeText("", Charsets.UTF_8)
        cachedPendingRecordCount = 0
    }

    @Synchronized
    fun append(timestampMs: Long, snapshot: String): Boolean {
        if (!pendingFile.isFile) return false
        val currentCount = cachedPendingRecordCount
            ?: countRecords(pendingFile).also { cachedPendingRecordCount = it }
        if (currentCount >= maxRecords) return false

        pendingFile.appendText(
            "timestamp_ms=" + timestampMs + "\n" + snapshot + "\n\n",
            Charsets.UTF_8
        )
        cachedPendingRecordCount = currentCount + 1
        return true
    }

    /**
     * Promotes the session only after all queued appends have completed.
     * Files.move uses an atomic rename when the filesystem supports it.
     */
    @Synchronized
    fun complete(): Boolean {
        if (!pendingFile.exists()) return file.exists() && file.length() > 0L
        if (pendingFile.length() == 0L) {
            deleteOrThrow(pendingFile)
            cachedPendingRecordCount = null
            return false
        }

        val atomicMove = runCatching {
            Files.move(
                pendingFile.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        }
        val moved = atomicMove.isSuccess || runCatching {
            Files.move(
                pendingFile.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }.isSuccess
        if (moved) cachedPendingRecordCount = null
        return moved
    }

    @Synchronized
    fun export(): String {
        if (!file.exists() || file.length() == 0L) {
            return "No hay un registro de rendimiento guardado. Inicia y detén una prueba primero."
        }
        val count = countRecords(file)
        val limitNote = if (count >= maxRecords) {
            "\nRegistro limitado a " + maxRecords + " muestras (aproximadamente 60 minutos)."
        } else {
            ""
        }
        return "MULTILIKE STUDIO · REGISTRO DE RENDIMIENTO\n" +
            "Muestras: " + count + "/" + maxRecords + limitNote + "\n\n" +
            file.readText(Charsets.UTF_8)
    }

    private fun countRecords(source: File): Int {
        if (!source.exists()) return 0
        return source.useLines { lines ->
            lines.count { it.startsWith("timestamp_ms=") }
        }
    }

    private fun deleteOrThrow(target: File) {
        if (target.exists() && !target.delete()) {
            throw IllegalStateException("Could not replace previous diagnostics session.")
        }
    }

    companion object {
        const val MAX_RECORDS = 1_200
        const val FILE_RELATIVE_PATH = "diagnostics/dual-canvas-performance.txt"
        private const val PENDING_SUFFIX = ".pending"
    }
}
