package com.streamstudio.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BroadcastDestinationRegistryTest {
    private fun registry() = BroadcastDestinationRegistry(
        listOf(
            BroadcastDestination("youtube", "YouTube", "rtmps://youtube.example/live/key"),
            BroadcastDestination("twitch", "Twitch", "rtmps://twitch.example/live/key")
        )
    )

    @Test
    fun startsEveryDestinationIdle() {
        assertTrue(registry().snapshot().all { it.state == DestinationState.IDLE })
    }

    @Test
    fun failureOnOneDestinationDoesNotChangeAnother() {
        val registry = registry()
        registry.markConnecting("youtube")
        registry.markConnecting("twitch")
        registry.markLive("youtube")
        registry.markFailed("twitch", "Network timeout")

        assertEquals(DestinationState.LIVE, registry.status("youtube").state)
        assertEquals(DestinationState.FAILED, registry.status("twitch").state)
    }

    @Test
    fun retryAttemptsAreCountedPerDestination() {
        val registry = registry()
        registry.markConnecting("youtube")
        registry.markRetrying("youtube", "Temporary disconnect")
        registry.markConnecting("youtube")
        registry.markLive("youtube")

        assertEquals(1, registry.status("youtube").retryAttempt)
        assertEquals(0, registry.status("twitch").retryAttempt)
    }

    @Test
    fun rejectsInvalidStateTransitions() {
        val registry = registry()
        assertThrows(IllegalStateException::class.java) {
            registry.markLive("youtube")
        }
        assertThrows(IllegalStateException::class.java) {
            registry.markRetrying("twitch")
        }
    }

    @Test
    fun resetReturnsOnlySelectedDestinationToIdle() {
        val registry = registry()
        registry.markConnecting("youtube")
        registry.markLive("youtube")
        registry.markConnecting("twitch")
        registry.markFailed("twitch")

        registry.reset("twitch")
        assertEquals(DestinationState.LIVE, registry.status("youtube").state)
        assertEquals(DestinationState.IDLE, registry.status("twitch").state)
    }

    @Test
    fun unknownDestinationIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            registry().markConnecting("unknown")
        }
    }
}
