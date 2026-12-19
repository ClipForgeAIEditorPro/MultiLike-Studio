package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PcSourceCatalogParserTest {
    @Test
    fun parsesIndependentLaptopSourcesAndDiagnostics() {
        val json = """
            {
              "schemaVersion": 2,
              "generatedAtUtc": "2026-12-19T00:00:00Z",
              "sources": [
                {"id":"win-1","kind":"window","mediaType":"video","displayName":"Game Window","backend":"windows-window-capture","availability":"detected"},
                {"id":"cam-1","kind":"camera","mediaType":"video","displayName":"Cámara · USB Webcam","backend":"dshow","availability":"detected"},
                {"id":"mic-1","kind":"microphone","mediaType":"audio","displayName":"Micrófono · USB Mic","backend":"dshow","availability":"detected"},
                {"id":"sys-1","kind":"system_audio","mediaType":"audio","displayName":"Audio del sistema","backend":"wasapi-loopback","availability":"detected"}
              ],
              "diagnostics": {
                "windowsDetected": 1,
                "ffmpegAvailable": true,
                "directShowStatus": "sources_found",
                "systemAudioAvailable": true
              }
            }
        """.trimIndent()

        val catalog = PcSourceCatalogParser.parse(json)

        assertEquals(2, catalog.schemaVersion)
        assertEquals(4, catalog.sources.size)
        assertEquals(listOf("window", "camera", "microphone", "system_audio"), catalog.sources.map { it.kind })
        assertEquals(1, catalog.windowsDetected)
        assertEquals(true, catalog.ffmpegAvailable)
        assertEquals(true, catalog.systemAudioAvailable)
        assertEquals("gdi", catalog.windowCaptureBackend)
        assertEquals("not_reported", catalog.videoProcessing.reason)
    }

    @Test
    fun ignoresUnknownKindsAndDuplicateIds() {
        val json = """
            {
              "schemaVersion": 2,
              "sources": [
                {"id":"same","kind":"camera","mediaType":"video","displayName":"Camera"},
                {"id":"same","kind":"microphone","mediaType":"audio","displayName":"Mic"},
                {"id":"unknown","kind":"midi","mediaType":"data","displayName":"MIDI"}
              ],
              "diagnostics": {}
            }
        """.trimIndent()

        val catalog = PcSourceCatalogParser.parse(json)

        assertEquals(1, catalog.sources.size)
        assertEquals("camera", catalog.sources.single().kind)
    }

    @Test
    fun rejectsUnsupportedSchema() {
        assertThrows(IllegalArgumentException::class.java) {
            PcSourceCatalogParser.parse("""{"schemaVersion":99,"sources":[]}""")
        }
    }
}
