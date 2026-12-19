package com.streamstudio.lab

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PcStreamProgressParserTest {
    @Test
    fun parsesPerSourceFpsBitrateSpeedAndFrameCounters() {
        val json = JSONObject(
            """
            {
              "frame": 120,
              "fps": 29.97,
              "captureFps": 27.5,
              "captureFpsAgeSeconds": 3,
              "bitrateKbps": 2500.0,
              "speed": 0.98,
              "dropFrames": 2,
              "dupFrames": 1,
              "ageSeconds": 4,
              "readbackDrops": 3
            }
            """.trimIndent()
        )

        val progress = PcStreamProgressParser.parse(json)

        assertEquals(120L, progress?.frame)
        assertEquals(29.97, progress?.fps ?: 0.0, 0.001)
        assertEquals(27.5, progress?.captureFps ?: 0.0, 0.001)
        assertEquals(3, progress?.captureFpsAgeSeconds)
        assertEquals(2500.0, progress?.bitrateKbps ?: 0.0, 0.1)
        assertEquals(0.98, progress?.speed ?: 0.0, 0.001)
        assertEquals(2L, progress?.dropFrames)
        assertEquals(1L, progress?.dupFrames)
        assertEquals(4, progress?.ageSeconds)
        assertEquals(3L, progress?.readbackDrops)
    }

    @Test
    fun ignoresMissingAndInvalidProgressValues() {
        assertNull(PcStreamProgressParser.parse(null))
        assertNull(PcStreamProgressParser.parse(JSONObject("""{"fps":-1,"speed":"unknown"}""")))
    }
}
