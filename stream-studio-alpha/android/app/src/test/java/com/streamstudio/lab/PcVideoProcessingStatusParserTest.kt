package com.streamstudio.lab

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcVideoProcessingStatusParserTest {
    @Test
    fun parsesAvailableIntelGpuProcessing() {
        val status = PcVideoProcessingStatusParser.parse(
            JSONObject(
                """
                {
                  "name": "qsv_vpp",
                  "available": true,
                  "reason": "ready",
                  "message": "Escalado y color por GPU."
                }
                """.trimIndent()
            )
        )

        assertEquals("qsv_vpp", status.name)
        assertTrue(status.available)
        assertEquals("ready", status.reason)
        assertEquals("Escalado y color por GPU.", status.message)
    }

    @Test
    fun parsesCompatibleFallbackWhenGpuProcessingIsUnavailable() {
        val status = PcVideoProcessingStatusParser.parse(
            JSONObject(
                """
                {
                  "name": "qsv_vpp",
                  "available": false,
                  "reason": "vpp_test_failed",
                  "message": "Se mantiene el modo compatible."
                }
                """.trimIndent()
            )
        )

        assertFalse(status.available)
        assertEquals("vpp_test_failed", status.reason)
        assertEquals("Se mantiene el modo compatible.", status.message)
    }

    @Test
    fun handlesOlderAgentWithoutGpuProcessingDiagnostics() {
        val status = PcVideoProcessingStatusParser.parse(null)

        assertFalse(status.available)
        assertEquals("not_reported", status.reason)
        assertTrue(status.message.isNotBlank())
    }
}
