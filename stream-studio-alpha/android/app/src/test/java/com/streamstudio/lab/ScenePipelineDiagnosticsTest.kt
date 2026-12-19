package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScenePipelineDiagnosticsTest {
    @Test
    fun recommendsStoppingWhenThermalStatusIsCriticalOrEmergency() {
        val critical = ScenePerformanceRecommendationPolicy.recommend(
            SceneDevicePerformanceSample(null, false, 4),
            emptyList()
        )
        val emergency = ScenePerformanceRecommendationPolicy.recommend(
            SceneDevicePerformanceSample(null, false, 5),
            emptyList()
        )
        assertTrue(critical.startsWith("DETENER PRUEBA"))
        assertTrue(emergency.startsWith("ALTO RIESGO"))
    }

    @Test
    fun recommendsReducingSourcesForSevereThermalOrLowMemory() {
        val thermal = ScenePerformanceRecommendationPolicy.recommend(
            SceneDevicePerformanceSample(null, false, 3),
            emptyList()
        )
        val memory = ScenePerformanceRecommendationPolicy.recommend(
            SceneDevicePerformanceSample(120L, true, 1),
            emptyList()
        )
        assertTrue(thermal.startsWith("REDUCIR CARGA"))
        assertTrue(memory.startsWith("REDUCIR CARGA"))
    }

    @Test
    fun recommendsLowerOutputTierWhenEncoderFpsFallsBelowThreshold() {
        val canvas = SceneCanvasPerformanceSample(
            label = "Vertical",
            width = 720,
            height = 1280,
            targetFps = 30,
            targetBitrateKbps = 2_500,
            currentOutputBitrateKbps = null,
            rtspPlayerCount = 1,
            inputs = emptyList(),
            actualOutputFps = 20
        )
        val recommendation = ScenePerformanceRecommendationPolicy.recommend(
            SceneDevicePerformanceSample(null, false, 0),
            listOf(canvas)
        )
        assertTrue(recommendation.startsWith("REVISAR ENCODER"))
    }

    @Test
    fun recommendsReducingInputLoadForRecentDecoderDropsOrHighProcessCpu() {
        val canvasWithDrops = SceneCanvasPerformanceSample(
            label = "Horizontal", 1280, 720, 30, 2_500, null, 1,
            listOf(
                SceneInputPerformanceSample(
                    "Juego", "decoder", 1920, 1080, 15,
                    droppedFramesLastWindow = 9,
                    decoderInitMs = null,
                    firstFrameMs = null,
                    averageProcessingOffsetMs = null,
                    codecErrors = 0,
                    lastPlayerError = null
                )
            )
        )
        val dropRecommendation = ScenePerformanceRecommendationPolicy.recommend(
            SceneDevicePerformanceSample(null, false, 0),
            listOf(canvasWithDrops)
        )
        val cpuCanvas = SceneCanvasPerformanceSample(
            label = "Horizontal", 1280, 720, 30, 2_500, null, 1, emptyList()
        )
        val cpuRecommendation = ScenePerformanceRecommendationPolicy.recommend(
            SceneDevicePerformanceSample(null, false, 0, appCpuPercent = 82.0),
            listOf(cpuCanvas)
        )
        assertTrue(dropRecommendation.startsWith("REVISAR DECODIFICACIÓN"))
        assertTrue(cpuRecommendation.startsWith("REVISAR CPU"))
    }

    @Test
    fun idleDiagnosticsDoNotClaimThatStreamingIsStable() {
        val recommendation = ScenePerformanceRecommendationPolicy.recommend(
            SceneDevicePerformanceSample(null, false, 0),
            emptyList()
        )
        assertTrue(recommendation.startsWith("SIN EMISIÓN ACTIVA"))
    }

    @Test
    fun processCpuPercentIsNormalizedAndClampedToTotalCoreCapacity() {
        assertEquals(12.5, SceneProcessCpuPolicy.percent(500L, 1_000L, 4)!!, 0.001)
        assertEquals(100.0, SceneProcessCpuPolicy.percent(3_000L, 1_000L, 2)!!, 0.001)
        assertNull(SceneProcessCpuPolicy.percent(-1L, 1_000L, 4))
        assertNull(SceneProcessCpuPolicy.percent(10L, 0L, 4))
        assertNull(SceneProcessCpuPolicy.percent(10L, 1_000L, 0))
    }

    @Test
    fun distinguishesTargetFpsFromMeasuredPerformance() {
        val report = ScenePipelineDiagnosticsFormatter.format(
            SceneDevicePerformanceSample(
                availableMemoryMb = 1_850L,
                lowMemory = false,
                thermalStatus = 2,
                appPssMb = 420L,
                appCpuPercent = 18.5
            ),
            listOf(
                SceneCanvasPerformanceSample(
                    label = "Vertical",
                    width = 720,
                    height = 1280,
                    targetFps = 30,
                    targetBitrateKbps = 2_500,
                    currentOutputBitrateKbps = 2_180,
                    rtspPlayerCount = 2,
                    actualOutputFps = 27,
                    inputs = listOf(
                        SceneInputPerformanceSample(
                            displayName = "Gameplay",
                            decoderName = "c2.qti.avc.decoder",
                            width = 1920,
                            height = 1080,
                            droppedFrames = 7,
                            decoderInitMs = 42,
                            firstFrameMs = 180,
                            averageProcessingOffsetMs = -3.5,
                            codecErrors = 0,
                            lastPlayerError = null
                        )
                    )
                )
            )
        )

        assertTrue(report.contains("30fps objetivo"))
        assertFalse(report.contains("30fps reales"))
        assertTrue(report.contains("bitrate salida 2180kb/s"))
        assertTrue(report.contains("FPS salida RootEncoder 27"))
        assertTrue(report.contains("drops 0/3s (total 7)"))
        assertTrue(report.contains("CARGA SIN ALERTAS"))
        assertTrue(report.contains("primer frame 180ms"))
        assertTrue(report.contains("proc -3.5ms"))
        assertTrue(report.contains("térmica moderada"))
        assertTrue(report.contains("RAM app PSS 420MB"))
        assertTrue(report.contains("CPU app ~18.5%"))
    }

    @Test
    fun thermalStatusHasStableHumanReadableLabels() {
        assertTrue(ScenePipelineDiagnosticsFormatter.thermalLabel(null) == "N/D")
        assertTrue(ScenePipelineDiagnosticsFormatter.thermalLabel(0) == "normal")
        assertTrue(ScenePipelineDiagnosticsFormatter.thermalLabel(3) == "severa")
        assertTrue(ScenePipelineDiagnosticsFormatter.thermalLabel(4) == "crítica")
        assertTrue(ScenePipelineDiagnosticsFormatter.thermalLabel(99) == "desconocida")
    }

    @Test
    fun diagnosticsFormatterDoesNotAcceptStreamEndpointFields() {
        val report = ScenePipelineDiagnosticsFormatter.format(
            SceneDevicePerformanceSample(null, null, null),
            listOf(
                SceneCanvasPerformanceSample(
                    "Horizontal", 1280, 720, 30, 2_500, null, 1,
                    listOf(
                        SceneInputPerformanceSample(
                            displayName = "Juego",
                            decoderName = "decoder",
                            width = 1280,
                            height = 720,
                            droppedFrames = 0L,
                            droppedFramesLastWindow = 0L,
                            decoderInitMs = null,
                            firstFrameMs = null,
                            averageProcessingOffsetMs = null,
                            codecErrors = 0,
                            lastPlayerError = null
                        )
                    )
                )
            )
        )
        assertFalse(report.contains("rtsp://"))
        assertFalse(report.contains("rtmp://"))
    }
}