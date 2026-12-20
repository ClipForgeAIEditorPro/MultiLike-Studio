package com.streamstudio.lab

import org.junit.Assert.assertTrue
import org.junit.Test

class TikTokOutputDiagnosticsTest {
    private fun stream(state: String = "active", checked: Boolean = true, ready: Boolean = true, readers: Int = 1) = PcActiveStream(
        sourceId = "src-11111111111111111111",
        kind = "window",
        displayName = "Juego",
        state = state,
        streamUrl = "rtsp://127.0.0.1:8554/src-11111111111111111111",
        exitCode = null,
        captureProfile = "balanced",
        mediaServerChecked = checked,
        mediaServerReady = ready,
        mediaServerReaderCount = readers,
        mediaServerTracks = listOf("H264")
    )

    @Test fun distinguishesWindowsPublisherFromMediaMtxReadiness() {
        assertTrue(TikTokOutputDiagnostics.describe(stream(ready = false)).contains("MediaMTX no tiene una fuente lista"))
    }

    @Test fun distinguishesMediaMtxPublisherFromPhoneReader() {
        assertTrue(TikTokOutputDiagnostics.describe(stream(readers = 0)).contains("Android aún no abrió un lector RTSP"))
    }

    @Test fun distinguishesConnectedRtspReaderFromRenderedVideoFrame() {
        assertTrue(TikTokOutputDiagnostics.describe(stream(readers = 1)).contains("primer fotograma"))
    }

    @Test fun explainsWhenWindowsPublisherIsNotActive() {
        assertTrue(TikTokOutputDiagnostics.describe(stream(state = "stalled")).contains("estado: stalled"))
    }
}
