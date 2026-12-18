package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class RtmpRetryPolicyTest {
    @Test
    fun delayUsesBoundedExponentialBackoff() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L),
            (0..4).map { RtmpRetryPolicy.delayMs(it) })
    }

    @Test
    fun rejectsNegativeAttemptIndex() {
        assertThrows(IllegalArgumentException::class.java) {
            RtmpRetryPolicy.delayMs(-1)
        }
    }

    @Test
    fun doesNotRetryMalformedEndpoint() {
        assertFalse(RtmpRetryPolicy.isRetryable("Endpoint malformed"))
    }

    @Test
    fun doesNotRetryAuthenticationFailures() {
        assertFalse(RtmpRetryPolicy.isRetryable("Authentication failed: 403"))
    }

    @Test
    fun exposesFiniteRetryAttemptLimit() {
        assertEquals(5, RtmpRetryPolicy.MAX_ATTEMPTS)
    }

    @Test
    fun doesNotRetryServerPublishRejections() {
        assertFalse(RtmpRetryPolicy.isRetryable("NetConnection.Connect.Rejected"))
    }

    @Test
    fun retriesTransientSocketFailures() {
        assertTrue(RtmpRetryPolicy.isRetryable("Socket timeout while reading"))
    }

    @Test
    fun retriesConnectionLossAfterPublishing() {
        assertTrue(RtmpRetryPolicy.isRetryable("Connection reset by peer"))
    }
}
