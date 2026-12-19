package com.streamstudio.lab

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal data class PcActiveStream(
    val sourceId: String,
    val kind: String,
    val displayName: String,
    val state: String,
    val streamUrl: String,
    val exitCode: Int?
)

internal data class PcSourceStartResult(
    val sourceId: String,
    val state: String,
    val streamUrl: String
)

internal object PcAgentClient {
    private const val BASE_URL = "http://127.0.0.1:8766"

    fun fetchSources(): PcSourceCatalog {
        val health = request("GET", "/v1/health")
        if (!health.contains("\"ok\":true") || !health.contains("\"apiVersion\":2")) {
            throw IOException("El agente de la laptop no confirmó que está activo o usa otra versión.")
        }
        return PcSourceCatalogParser.parse(request("GET", "/v1/sources"))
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
                        exitCode = exitCode
                    )
                )
            }
        }
    }

    fun startSource(sourceId: String): PcSourceStartResult {
        require(sourceId.matches(Regex("src-[0-9a-f]{20}"))) {
            "Identificador de fuente no válido."
        }
        val body = JSONObject().put("sourceId", sourceId)
        val root = JSONObject(request("POST", "/v1/source/start", body))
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

    private fun request(method: String, path: String, payload: JSONObject? = null): String {
        val connection = (URL(BASE_URL + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 3_000
            readTimeout = 10_000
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
