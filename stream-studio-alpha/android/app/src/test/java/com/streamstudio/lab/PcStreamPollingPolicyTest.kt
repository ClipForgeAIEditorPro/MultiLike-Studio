package com.streamstudio.lab

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcStreamPollingPolicyTest {
    @Test
    fun pollsOnlyWhenScreenIsActiveAndIdle() {
        assertTrue(
            PcStreamPollingPolicy.shouldPoll(
                isScreenActive = true,
                isLoading = false,
                isPollInFlight = false,
                hasPendingActions = false
            )
        )
    }

    @Test
    fun skipsWhenActivityIsNotVisible() {
        assertFalse(
            PcStreamPollingPolicy.shouldPoll(
                isScreenActive = false,
                isLoading = false,
                isPollInFlight = false,
                hasPendingActions = false
            )
        )
    }

    @Test
    fun skipsDuringCatalogRefresh() {
        assertFalse(
            PcStreamPollingPolicy.shouldPoll(
                isScreenActive = true,
                isLoading = true,
                isPollInFlight = false,
                hasPendingActions = false
            )
        )
    }

    @Test
    fun skipsWhenAnotherPollIsRunning() {
        assertFalse(
            PcStreamPollingPolicy.shouldPoll(
                isScreenActive = true,
                isLoading = false,
                isPollInFlight = true,
                hasPendingActions = false
            )
        )
    }

    @Test
    fun skipsWhileAUserChangesSourceState() {
        assertFalse(
            PcStreamPollingPolicy.shouldPoll(
                isScreenActive = true,
                isLoading = false,
                isPollInFlight = false,
                hasPendingActions = true
            )
        )
    }
}
