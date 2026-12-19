package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PcCapturePipelineFormatterTest {
    @Test
    fun identifiesGdiWindowCapture() {
        assertEquals(
            "Ventana: GDI",
            PcCapturePipelineFormatter.label("window", "gdi", "default")
        )
    }

    @Test
    fun identifiesWgcWithIntelGpuProcessing() {
        assertEquals(
            "Ventana: WGC + GPU Intel",
            PcCapturePipelineFormatter.label("window", "wgc", "qsv-vpp")
        )
    }

    @Test
    fun identifiesWgcCompatibleFallback() {
        assertEquals(
            "Ventana: WGC compatible",
            PcCapturePipelineFormatter.label("window", "wgc", "compatible-fallback")
        )
    }

    @Test
    fun doesNotShowWindowCaptureLabelForAudioOrCamera() {
        assertNull(PcCapturePipelineFormatter.label("camera", "dshow", "default"))
        assertNull(PcCapturePipelineFormatter.label("microphone", "dshow", "default"))
    }
}
