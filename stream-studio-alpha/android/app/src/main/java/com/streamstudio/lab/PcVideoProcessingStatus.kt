package com.streamstudio.lab

import org.json.JSONObject

internal data class PcVideoProcessingStatus(
    val name: String,
    val available: Boolean,
    val reason: String,
    val message: String
)

internal object PcVideoProcessingStatusParser {
    fun parse(json: JSONObject?): PcVideoProcessingStatus {
        if (json == null) {
            return PcVideoProcessingStatus(
                name = "unknown",
                available = false,
                reason = "not_reported",
                message = "La laptop no informó el estado del escalado por GPU."
            )
        }

        return PcVideoProcessingStatus(
            name = json.optString("name", "unknown"),
            available = json.optBoolean("available", false),
            reason = json.optString("reason", "unknown"),
            message = json.optString(
                "message",
                "No se recibió el diagnóstico del procesamiento de vídeo."
            )
        )
    }
}
