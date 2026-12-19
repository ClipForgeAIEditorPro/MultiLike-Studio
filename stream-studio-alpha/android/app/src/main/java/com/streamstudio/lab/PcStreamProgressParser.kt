package com.streamstudio.lab

import org.json.JSONObject

internal data class PcStreamProgress(
    val frame: Long?,
    val fps: Double?,
    val bitrateKbps: Double?,
    val speed: Double?,
    val dropFrames: Long?,
    val dupFrames: Long?,
    val ageSeconds: Int?
)

internal object PcStreamProgressParser {
    fun parse(json: JSONObject?): PcStreamProgress? {
        if (json == null) return null

        fun nullableLong(name: String): Long? {
            if (!json.has(name) || json.isNull(name)) return null
            return json.optLong(name, -1L).takeIf { it >= 0L }
        }

        fun nullableDouble(name: String): Double? {
            if (!json.has(name) || json.isNull(name)) return null
            return json.optDouble(name, Double.NaN).takeIf { it.isFinite() && it >= 0.0 }
        }

        val progress = PcStreamProgress(
            frame = nullableLong("frame"),
            fps = nullableDouble("fps"),
            bitrateKbps = nullableDouble("bitrateKbps"),
            speed = nullableDouble("speed"),
            dropFrames = nullableLong("dropFrames"),
            dupFrames = nullableLong("dupFrames"),
            ageSeconds = nullableLong("ageSeconds")?.toInt()
        )
        return progress.takeIf {
            it.frame != null || it.fps != null || it.bitrateKbps != null || it.speed != null
        }
    }
}
