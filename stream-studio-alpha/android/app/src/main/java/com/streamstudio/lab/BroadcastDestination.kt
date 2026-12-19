package com.streamstudio.lab

import java.net.URI

/**
 * One publishing destination. The endpoint may contain a stream key and must never be logged.
 * outputGroupId identifies destinations that can share the same encoded program output.
 */
internal data class BroadcastDestination(
    val id: String,
    val displayName: String,
    val endpoint: String,
    val outputGroupId: String = "program-main",
    val canvasProfileId: String = SceneCanvasProfile.LANDSCAPE_16_9.id
)

internal enum class DestinationState {
    IDLE,
    CONNECTING,
    LIVE,
    RETRYING,
    FAILED,
    STOPPED
}

internal data class DestinationStatus(
    val destinationId: String,
    val state: DestinationState,
    val retryAttempt: Int = 0,
    val message: String = ""
)

/**
 * Validation and grouping rules kept independent from RootEncoder so they can be tested
 * without Android, network access, or a live platform account.
 */
internal object BroadcastDestinationPolicy {
    const val MAX_DESTINATIONS = 4
    private val idPattern = Regex("[A-Za-z0-9_-]{1,48}")

    fun validate(destinations: List<BroadcastDestination>) {
        require(destinations.isNotEmpty()) { "At least one destination is required." }
        require(destinations.size <= MAX_DESTINATIONS) { "Too many simultaneous destinations." }

        val ids = HashSet<String>()
        val endpoints = HashSet<String>()
        destinations.forEach { destination ->
            require(idPattern.matches(destination.id)) { "Invalid destination ID." }
            require(ids.add(destination.id)) { "Duplicate destination ID." }
            require(destination.displayName.isNotBlank() && destination.displayName.length <= 48) {
                "Invalid destination name."
            }
            require(destination.outputGroupId.isNotBlank() && destination.outputGroupId.length <= 48) {
                "Invalid output group."
            }
            SceneCanvasProfile.fromId(destination.canvasProfileId)
            require(isValidRtmpEndpoint(destination.endpoint)) { "Invalid RTMP destination." }
            require(endpoints.add(destination.endpoint)) { "Duplicate RTMP destination." }
        }
    }

    fun isValidRtmpEndpoint(endpoint: String): Boolean {
        if (endpoint.isBlank() || endpoint.any(Char::isWhitespace)) return false
        return runCatching {
            val uri = URI(endpoint)
            (uri.scheme.equals("rtmp", ignoreCase = true) ||
                uri.scheme.equals("rtmps", ignoreCase = true)) &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null &&
                (uri.port == -1 || uri.port in 1..65535) &&
                uri.rawQuery == null &&
                uri.rawFragment == null
        }.getOrDefault(false)
    }

    /** Each output group represents one compatible composition/encoder profile. */
    fun outputGroupCount(destinations: List<BroadcastDestination>): Int =
        destinations.map { it.outputGroupId }.distinct().size

    fun canRetry(status: DestinationStatus): Boolean =
        status.state == DestinationState.FAILED || status.state == DestinationState.RETRYING
}
