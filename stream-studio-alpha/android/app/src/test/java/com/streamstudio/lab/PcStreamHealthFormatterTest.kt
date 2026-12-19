package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcStreamHealthFormatterTest {
    @Test
    fun reportsWhenNoVideoSourceIsActive() {
        val summary = PcStreamHealthFormatter.summarize(
            listOf(
                PcActiveStream(
                    sourceId = "mic-1",
                    kind = "microphone",
                    displayName = "Micrófono",
                    state = "active",
                    streamUrl = "rtsp://127.0.0.1/audio",
                    exitCode = null,
                    captureProfile = "audio"
                )
            )
        )

        assertEquals("Captura de laptop: no hay vídeo activo", summary.text)
        assertFalse(summary.warning)
    }

    @Test
    fun formatsHealthyPerSourceMetrics() {
        val summary = PcStreamHealthFormatter.summarize(
            listOf(
                PcActiveStream(
                    sourceId = "game-1",
                    kind = "window",
                    displayName = "Juego",
                    state = "active",
                    streamUrl = "rtsp://127.0.0.1/game",
                    exitCode = null,
                    captureProfile = "balanced",
                    progress = PcStreamProgress(
                        frame = 120,
                        fps = 29.8,
                        captureFps = 29.5,
                        captureFpsAgeSeconds = 2,
                        bitrateKbps = 2480.0,
                        speed = 1.0,
                        dropFrames = 0,
                        dupFrames = 0,
                        ageSeconds = 2
                    )
                )
            )
        )

        assertEquals("Captura laptop: Juego 29.8 FPS salida · ventana 29.5 FPS · 1.00x · 2480 kb/s", summary.text)
        assertFalse(summary.warning)
    }

    @Test
    fun flagsStaleOrSlowCaptureMetrics() {
        val summary = PcStreamHealthFormatter.summarize(
            listOf(
                PcActiveStream(
                    sourceId = "cam-1",
                    kind = "camera",
                    displayName = "Webcam",
                    state = "active",
                    streamUrl = "rtsp://127.0.0.1/cam",
                    exitCode = null,
                    captureProfile = "balanced",
                    progress = PcStreamProgress(
                        frame = 40,
                        fps = 18.0,
                        captureFps = 15.0,
                        captureFpsAgeSeconds = 2,
                        bitrateKbps = 1200.0,
                        speed = 0.6,
                        dropFrames = 4,
                        dupFrames = 0,
                        ageSeconds = 2
                    )
                )
            )
        )

        assertTrue(summary.warning)
        assertTrue(summary.text.contains("0.60x"))
        assertTrue(summary.text.contains("ventana 15.0 FPS"))
        assertTrue(summary.text.contains("captura de ventana lenta"))
    }

    @Test
    fun ignoresStoppedVideoSources() {
        val summary = PcStreamHealthFormatter.summarize(
            listOf(
                PcActiveStream(
                    sourceId = "game-1",
                    kind = "window",
                    displayName = "Juego",
                    state = "failed",
                    streamUrl = "rtsp://127.0.0.1/game",
                    exitCode = 1,
                    captureProfile = "balanced"
                )
            )
        )

        assertEquals("Captura de laptop: no hay vídeo activo", summary.text)
    }
}
