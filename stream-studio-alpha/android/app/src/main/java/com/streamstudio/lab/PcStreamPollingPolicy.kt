package com.streamstudio.lab

internal object PcStreamPollingPolicy {
    const val POLL_INTERVAL_MS = 2_000L

    fun shouldPoll(
        isScreenActive: Boolean,
        isLoading: Boolean,
        isPollInFlight: Boolean,
        hasPendingActions: Boolean
    ): Boolean =
        isScreenActive && !isLoading && !isPollInFlight && !hasPendingActions
}
