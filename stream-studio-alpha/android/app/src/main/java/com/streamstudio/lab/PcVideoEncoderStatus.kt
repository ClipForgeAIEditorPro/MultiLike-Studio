package com.streamstudio.lab

import org.json.JSONObject

internal data class PcVideoEncoderStatus(
    val name: String,
    val available: Boolean,
    val reason: String,
    val message: String
)

internal object PcVideoEncoderStatusParser {
    fun parse(json: JSONObject?): PcVideoEncoderStatus {
        if (json == null) {
            return PcVideoEncoderStatus(
                name = "unknown",
                available = false,
                reason = "not_reported",
                message = "La laptop no informó el estado del codificador."
            )
        }

        return PcVideoEncoderStatus(
            name = json.optString("name", "unknown"),
            available = json.optBoolean("available", false),
            reason = json.optString("reason", "unknown"),
            message = json.optString(
                "message",
                "No se recibió el diagnóstico del codificador."
            )
        )
    }
}
