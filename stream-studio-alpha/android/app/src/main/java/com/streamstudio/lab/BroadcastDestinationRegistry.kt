package com.streamstudio.lab

/**
 * Keeps lifecycle state isolated per publishing destination.
 *
 * This registry deliberately has no encoder/network dependency. The transport adapter
 * reports events here, so a failure on one destination cannot mutate another destination.
 */
internal class BroadcastDestinationRegistry(destinations: List<BroadcastDestination>) {
    private val lock = Any()
    private val statuses = LinkedHashMap<String, DestinationStatus>()

    init {
        BroadcastDestinationPolicy.validate(destinations)
        destinations.forEach { statuses[it.id] = DestinationStatus(it.id, DestinationState.IDLE) }
    }

    fun snapshot(): List<DestinationStatus> = synchronized(lock) {
        statuses.values.toList()
    }

    fun status(destinationId: String): DestinationStatus = synchronized(lock) {
        requireKnown(destinationId)
    }

    fun markConnecting(destinationId: String): DestinationStatus =
        transition(destinationId, DestinationState.CONNECTING)

    fun markLive(destinationId: String): DestinationStatus =
        transition(destinationId, DestinationState.LIVE)

    fun markFailed(destinationId: String, message: String = ""): DestinationStatus =
        transition(destinationId, DestinationState.FAILED, message)

    fun markStopped(destinationId: String): DestinationStatus =
        transition(destinationId, DestinationState.STOPPED)

    fun markRetrying(destinationId: String, message: String = ""): DestinationStatus =
        synchronized(lock) {
            val current = requireKnown(destinationId)
            check(BroadcastDestinationPolicy.canRetry(current) ||
                current.state == DestinationState.CONNECTING ||
                current.state == DestinationState.LIVE) {
                "Destination cannot enter retry state from ${current.state}."
            }
            val next = current.copy(
                state = DestinationState.RETRYING,
                retryAttempt = current.retryAttempt + 1,
                message = safeMessage(message)
            )
            statuses[destinationId] = next
            next
        }

    fun reset(destinationId: String): DestinationStatus =
        synchronized(lock) {
            requireKnown(destinationId)
            val next = DestinationStatus(destinationId, DestinationState.IDLE)
            statuses[destinationId] = next
            next
        }

    private fun transition(
        destinationId: String,
        target: DestinationState,
        message: String = ""
    ): DestinationStatus = synchronized(lock) {
        val current = requireKnown(destinationId)
        val allowed = when (target) {
            DestinationState.CONNECTING -> current.state in setOf(
                DestinationState.IDLE, DestinationState.RETRYING,
                DestinationState.FAILED, DestinationState.STOPPED
            )
            DestinationState.LIVE -> current.state == DestinationState.CONNECTING ||
                current.state == DestinationState.RETRYING
            DestinationState.FAILED -> current.state in setOf(
                DestinationState.CONNECTING, DestinationState.LIVE, DestinationState.RETRYING
            )
            DestinationState.STOPPED -> current.state != DestinationState.STOPPED
            DestinationState.RETRYING -> false
            DestinationState.IDLE -> false
        }
        check(allowed) { "Invalid destination transition: ${current.state} -> $target." }
        val next = current.copy(state = target, message = safeMessage(message))
        statuses[destinationId] = next
        next
    }

    private fun requireKnown(destinationId: String): DestinationStatus =
        statuses[destinationId] ?: throw IllegalArgumentException("Unknown destination.")

    private fun safeMessage(message: String): String = message.take(120)
}
