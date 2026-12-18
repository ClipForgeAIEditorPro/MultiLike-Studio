package com.streamstudio.lab

import java.net.URI
import java.util.Locale

internal object RtmpEndpointBuilder {
    fun build(server: String, streamKey: String): String {
        val address = server.trim()
        val key = streamKey.trim()
        require(address.isNotEmpty()) { "Escribe la dirección del servidor." }
        require(key.isNotEmpty()) { "Escribe la clave de transmisión." }
        require(!key.any { it.isWhitespace() }) { "La clave no debe contener espacios." }

        val uri = try {
            URI(address)
        } catch (_: Exception) {
            throw IllegalArgumentException("La dirección del servidor no es válida.")
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        require(scheme == "rtmp" || scheme == "rtmps") {
            "El servidor debe comenzar con rtmp:// o rtmps://."
        }
        require(!uri.host.isNullOrBlank() && uri.rawUserInfo == null) {
            "Escribe un servidor válido, sin usuario ni contraseña."
        }
        require(uri.path.isNotBlank() && uri.path != "/") {
            "La dirección debe incluir la ruta de ingestión del proveedor."
        }
        require(uri.rawQuery == null && uri.rawFragment == null) {
            "Escribe la dirección base sin parámetros ni fragmentos."
        }
        return address.trimEnd('/') + "/" + key
    }
}
