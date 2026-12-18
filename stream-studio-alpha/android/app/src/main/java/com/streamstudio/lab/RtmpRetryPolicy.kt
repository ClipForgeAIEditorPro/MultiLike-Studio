package com.streamstudio.lab

/**
 * Bounded retry policy for a single RTMP session.
 * Delays grow exponentially and cap at eight seconds.
 */
internal object RtmpRetryPolicy {
    const val MAX_ATTEMPTS = 5
    private const val BASE_DELAY_MS = 1_000L
    private const val MAX_DELAY_MS = 8_000L
    private const val MAX_DELAY_EXPONENT = 3

    fun delayMs(attemptIndex: Int): Long {
        require(attemptIndex >= 0) { "attemptIndex must not be negative" }
        val exponent = attemptIndex.coerceAtMost(MAX_DELAY_EXPONENT)
        return (BASE_DELAY_MS * (1L shl exponent)).coerceAtMost(MAX_DELAY_MS)
    }

    fun isRetryable(reason: String): Boolean {
        val normalized = reason.lowercase()
        return !(
            normalized.contains("endpoint malformed") ||
                normalized.contains("auth") ||
                normalized.contains("401") ||
                normalized.contains("403") ||
                normalized.contains("publish.badname") ||
                normalized.contains("connect.rejected") ||
                normalized.contains("rejected")
            )
    }
}
