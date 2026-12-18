package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RtmpEndpointBuilderTest {
    @Test fun buildsRtmpEndpoint() {
        assertEquals(
            "rtmp://ingest.example/live/abc123",
            RtmpEndpointBuilder.build("rtmp://ingest.example/live/", "abc123")
        )
    }

    @Test fun buildsRtmpsEndpoint() {
        assertEquals(
            "rtmps://ingest.example/app/key-456",
            RtmpEndpointBuilder.build("rtmps://ingest.example/app", "key-456")
        )
    }

    @Test fun rejectsNonRtmpProtocol() {
        assertThrows(IllegalArgumentException::class.java) {
            RtmpEndpointBuilder.build("https://ingest.example/live", "abc123")
        }
    }

    @Test fun rejectsMissingIngestPath() {
        assertThrows(IllegalArgumentException::class.java) {
            RtmpEndpointBuilder.build("rtmp://ingest.example", "abc123")
        }
    }

    @Test fun rejectsBlankKey() {
        assertThrows(IllegalArgumentException::class.java) {
            RtmpEndpointBuilder.build("rtmp://ingest.example/live", "   ")
        }
    }
}
