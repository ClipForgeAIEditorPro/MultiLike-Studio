package com.streamstudio.lab

import org.json.JSONObject

internal data class PcSource(
    val id: String,
    val kind: String,
    val mediaType: String,
    val displayName: String,
    val backend: String,
    val availability: String
) {
    val kindLabel: String
        get() = when (kind) {
            "window" -> "VENTANA / JUEGO"
            "camera" -> "CÁMARA"
            "microphone" -> "MICRÓFONO"
            "system_audio" -> "AUDIO DEL SISTEMA"
            else -> kind.uppercase()
        }
}

internal data class PcSourceCatalog(
    val schemaVersion: Int,
    val generatedAtUtc: String,
    val sources: List<PcSource>,
    val windowsDetected: Int,
    val ffmpegAvailable: Boolean,
    val directShowStatus: String,
    val systemAudioAvailable: Boolean,
    val videoEncoder: PcVideoEncoderStatus = PcVideoEncoderStatusParser.parse(null),
    val videoProcessing: PcVideoProcessingStatus = PcVideoProcessingStatusParser.parse(null),
    val windowCaptureBackend: String = "wgc"
)

internal object PcSourceCatalogParser {
    private val supportedKinds = setOf("window", "camera", "microphone", "system_audio")

    fun parse(json: String): PcSourceCatalog {
        val root = JSONObject(json)
        val schemaVersion = root.optInt("schemaVersion", -1)
        require(schemaVersion == 2) { "Versión del catálogo Windows no compatible." }

        val sourceArray = root.optJSONArray("sources")
            ?: throw IllegalArgumentException("El catálogo no contiene la lista de fuentes.")
        val sources = ArrayList<PcSource>(sourceArray.length())
        val seenIds = HashSet<String>()

        for (index in 0 until sourceArray.length()) {
            val item = sourceArray.optJSONObject(index) ?: continue
            val id = item.optString("id").trim()
            val kind = item.optString("kind").trim()
            val mediaType = item.optString("mediaType").trim()
            val displayName = item.optString("displayName").trim()
            if (id.isEmpty() || kind !in supportedKinds || displayName.isEmpty()) continue
            if (mediaType !in setOf("audio", "video") || !seenIds.add(id)) continue

            sources += PcSource(
                id = id,
                kind = kind,
                mediaType = mediaType,
                displayName = displayName,
                backend = item.optString("backend", "unknown"),
                availability = item.optString("availability", "unknown")
            )
        }

        val diagnostics = root.optJSONObject("diagnostics") ?: JSONObject()
        return PcSourceCatalog(
            schemaVersion = schemaVersion,
            generatedAtUtc = root.optString("generatedAtUtc"),
            sources = sources,
            windowsDetected = diagnostics.optInt("windowsDetected", 0),
            ffmpegAvailable = diagnostics.optBoolean("ffmpegAvailable", false),
            directShowStatus = diagnostics.optString("directShowStatus", "unknown"),
            systemAudioAvailable = diagnostics.optBoolean("systemAudioAvailable", false)
        )
    }
}
