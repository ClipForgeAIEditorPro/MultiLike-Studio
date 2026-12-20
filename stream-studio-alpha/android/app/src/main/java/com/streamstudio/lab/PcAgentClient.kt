package com.streamstudio.lab

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal data class PcCaptureProfile(
    val id: String,
    val label: String,
    val fps: Int,
    val height: Int,
    val videoBitrateKbps: Int
) {
    companion object {
        const val DEFAULT_ID = "balanced"
        val VIDEO_PROFILES = listOf(
            PcCaptureProfile("performance", "Rendimiento · 540p30", 30, 540, 1_500),
            PcCaptureProfile("balanced", "Equilibrado · 720p30", 30, 720, 2_500),
            PcCaptureProfile("quality", "Calidad · 1080p30", 30, 1_080, 4_500)
        )

        fun find(id: String): PcCaptureProfile? = VIDEO_PROFILES.firstOrNull { it.id == id }
    }
}

internal data class PcActiveStream(
    val sourceId: String,
    val kind: String,
    val displayName: String,
    val state: String,
    val streamUrl: String,
    val exitCode: Int?,
    val captureProfile: String,
    val progress: PcStreamProgress? = null,
    val captureBackend: String = "unknown",
    val captureProcessing: String = "default",
    val mediaServerChecked: Boolean = false,
    val mediaServerReady: Boolean = false,
    val mediaServerReaderCount: Int = 0,
    val mediaServerTracks: List<String> = emptyList(),
    val mediaServerBytesReceived: Long = 0L,
    val mediaServerError: String? = null
)

internal data class PcSourceStartResult(
    val sourceId: String,
    val state: String,
    val streamUrl: String
)

internal object PcAgentClient {
    private const val BASE_URL = "http://127.0.0.1:8766"

    fun fetchSources(): PcSourceCatalog {
        val health = JSONObject(request("GET", "/v1/health"))
        if (!health.optBoolean("ok", false) || health.optInt("apiVersion", -1) != 2) {
            throw IOException("El agente de la laptop no confirmó que está activo o usa otra versión.")
        }
        val videoEncoder = PcVideoEncoderStatusParser.parse(health.optJSONObject("videoEncoder"))
        val videoProcessing = PcVideoProcessingStatusParser.parse(health.optJSONObject("videoProcessing"))
        return PcSourceCatalogParser.parse(request("GET", "/v1/sources")).copy(
            videoEncoder = videoEncoder,
            videoProcessing = videoProcessing,
            windowCaptureBackend = health.optString("windowCaptureBackend", "wgc")
                .lowercase(java.util.Locale.ROOT)
        )
    }

    fun fetchStreams(): List<PcActiveStream> {
        val root = JSONObject(request("GET", "/v1/streams"))
        require(root.optInt("schemaVersion", -1) == 1) {
            "La versión del estado de capturas no es compatible."
        }
        val array = root.optJSONArray("streams") ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("sourceId").trim()
                if (id.isEmpty()) continue
                val exitCode = if (item.isNull("exitCode")) null else item.optInt("exitCode")
                add(
                    PcActiveStream(
                        sourceId = id,
                        kind = item.optString("kind"),
                        displayName = item.optString("displayName"),
                        state = item.optString("state"),
                        streamUrl = item.optString("streamUrl"),
                        exitCode = exitCode,
                        captureProfile = item.optString(
                            "captureProfile",
                            if (item.optString("kind") == "window" || item.optString("kind") == "camera") {
                                PcCaptureProfile.DEFAULT_ID
                            } else {
                                "audio"
                            }
                        ),
                        progress = PcStreamProgressParser.parse(item.optJSONObject("progress")),
                        captureBackend = item.optString("captureBackend", "unknown")
                            .lowercase(java.util.Locale.ROOT),
                        captureProcessing = item.optString("captureProcessing", "default")
                            .lowercase(java.util.Locale.ROOT),
                        mediaServerChecked = item.optBoolean("mediaServerChecked", false),
                        mediaServerReady = item.optBoolean("mediaServerReady", false),
                        mediaServerReaderCount = item.optInt("mediaServerReaderCount", 0).coerceAtLeast(0),
                        mediaServerTracks = item.optJSONArray("mediaServerTracks")?.let { tracks ->
                            buildList {
                                for (trackIndex in 0 until tracks.length()) {
                                    val value = tracks.optString(trackIndex).trim()
                                    if (value.isNotEmpty()) add(value)
                                }
                            }
                        }.orEmpty(),
                        mediaServerBytesReceived = item.optLong("mediaServerBytesReceived", 0L).coerceAtLeast(0L),
                        mediaServerError = item.optString("mediaServerError").takeIf { it.isNotBlank() && it != "null" }
                    )
                )
            }
        }
    }

    fun startSource(
        sourceId: String,
        captureProfile: String = PcCaptureProfile.DEFAULT_ID
    ): PcSourceStartResult {
        require(sourceId.matches(Regex("src-[0-9a-f]{20}"))) {
            "Identificador de fuente no válido."
        }
        require(PcCaptureProfile.find(captureProfile) != null) {
            "Perfil de captura no válido."
        }
        val body = JSONObject()
            .put("sourceId", sourceId)
            .put("captureProfile", captureProfile)
        val root = JSONObject(request("POST", "/v1/source/start", body, readTimeoutMs = 20_000))
        if (!root.optBoolean("ok", false)) {
            throw IOException(root.optString("error", "No se pudo iniciar la fuente."))
        }
        return PcSourceStartResult(
            sourceId = root.optString("sourceId"),
            state = root.optString("state"),
            streamUrl = root.optString("streamUrl")
        )
    }

    fun stopSource(sourceId: String) {
        require(sourceId.matches(Regex("src-[0-9a-f]{20}"))) {
            "Identificador de fuente no válido."
        }
        val body = JSONObject().put("sourceId", sourceId)
        val root = JSONObject(request("POST", "/v1/source/stop", body))
        if (!root.optBoolean("ok", false)) {
            throw IOException(root.optString("error", "No se pudo detener la fuente."))
        }
    }

    private fun request(
        method: String,
        path: String,
        payload: JSONObject? = null,
        readTimeoutMs: Int = 10_000
    ): String {
        val connection = (URL(BASE_URL + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 3_000
            readTimeout = readTimeoutMs
            useCaches = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Cache-Control", "no-cache")
            if (payload != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }

        try {
            if (payload != null) {
                val bytes = payload.toString().toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }

            val responseCode = connection.responseCode
            val stream = if (responseCode in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (responseCode !in 200..299) {
                val message = runCatching { JSONObject(response).optString("error") }.getOrNull()
                throw IOException(message?.takeIf { it.isNotBlank() } ?: "Agente Windows respondió HTTP $responseCode.")
            }
            return response
        } finally {
            connection.disconnect()
        }
    }
}
