package com.streamstudio.lab

/**
 * Ordered from highest quality to lowest resource use.
 * The service tries each profile with a fresh encoder and selects the first that prepares.
 */
internal data class RtmpVideoProfile(
    val label: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val videoBitrate: Int
) {
    val pixels: Int get() = width * height
}

internal object RtmpVideoProfilePolicy {
    private val orderedProfiles = listOf(
        RtmpVideoProfile("HD", 1280, 720, 30, 2_500_000),
        RtmpVideoProfile("qHD", 960, 540, 30, 1_600_000),
        RtmpVideoProfile("SD", 854, 480, 30, 1_000_000),
        RtmpVideoProfile("Low", 640, 360, 30, 700_000)
    )

    fun candidates(): List<RtmpVideoProfile> = orderedProfiles
}
