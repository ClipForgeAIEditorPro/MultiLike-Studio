package com.streamstudio.lab

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcVideoEncoderStatusParserTest {
    @Test
    fun parsesSuccessfulQuickSyncProbe() {
        val status = PcVideoEncoderStatusParser.parse(
            JSONObject(
                """
                {
                  "name": "h264_qsv",
                  "available": true,
                  "reason": "ready",
                  "message": "Intel Quick Sync está disponible."
                }
                """.trimIndent()
            )
        )

        assertEquals("h264_qsv", status.name)
        assertTrue(status.available)
        assertEquals("ready", status.reason)
        assertEquals("Intel Quick Sync está disponible.", status.message)
    }

    @Test
    fun parsesUnavailableEncoderWithActionableMessage() {
        val status = PcVideoEncoderStatusParser.parse(
            JSONObject(
                """
                {
                  "name": "h264_qsv",
                  "available": false,
                  "reason": "encode_test_failed",
                  "message": "Revisa el controlador Intel."
                }
                """.trimIndent()
            )
        )

        assertFalse(status.available)
        assertEquals("encode_test_failed", status.reason)
        assertEquals("Revisa el controlador Intel.", status.message)
    }

    @Test
    fun handlesOlderAgentWithoutEncoderDiagnostics() {
        val status = PcVideoEncoderStatusParser.parse(null)

        assertFalse(status.available)
        assertEquals("not_reported", status.reason)
        assertTrue(status.message.isNotBlank())
    }
}
