package com.streamstudio.lab

internal object TikTokOutputDiagnostics {
    fun describe(stream: PcActiveStream): String = when {
        stream.state != "active" ->
            "Windows no confirma un publisher activo (estado: ${stream.state}). Revisa el registro de captura/FFmpeg."
        stream.mediaServerChecked && !stream.mediaServerReady ->
            "Windows/FFmpeg marca actividad, pero MediaMTX no tiene una fuente lista. El fallo está antes o durante la publicación RTSP."
        stream.mediaServerReady && stream.mediaServerReaderCount <= 0 ->
            "MediaMTX recibe la fuente (${stream.mediaServerTracks.joinToString(", ").ifBlank { "pistas sin identificar" }}), pero Android aún no abrió un lector RTSP por USB."
        stream.mediaServerReady && stream.mediaServerReaderCount > 0 ->
            "MediaMTX recibe la fuente y Android abrió RTSP; falta confirmar el primer fotograma decodificado/renderizado."
        else ->
            "Windows informa actividad, pero no se pudo consultar el estado de MediaMTX. Comprueba el servidor local y su API de diagnóstico."
    }
}
