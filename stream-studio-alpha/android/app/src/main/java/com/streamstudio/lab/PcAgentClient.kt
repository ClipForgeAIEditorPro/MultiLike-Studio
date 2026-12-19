package com.streamstudio.lab

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal object PcAgentClient {
    private const val BASE_URL = "http://127.0.0.1:8766"

    fun fetchSources(): PcSourceCatalog {
        val health = request("/v1/health")
        if (!health.contains("\"ok\":true")) {
            throw IOException("El agente de la laptop no confirmó que está activo.")
        }
        return PcSourceCatalogParser.parse(request("/v1/sources"))
    }

    private fun request(path: String): String {
        val connection = (URL(BASE_URL + path).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3_000
            readTimeout = 8_000
            useCaches = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Cache-Control", "no-cache")
        }

        try {
            val responseCode = connection.responseCode
            val stream = if (responseCode in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (responseCode !in 200..299) {
                throw IOException("Agente Windows respondió HTTP " + responseCode + ".")
            }
            return response
        } finally {
            connection.disconnect()
        }
    }
}
