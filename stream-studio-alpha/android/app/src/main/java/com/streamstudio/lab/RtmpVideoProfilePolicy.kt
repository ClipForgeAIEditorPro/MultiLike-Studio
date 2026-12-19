package com.streamstudio.lab

/**
 * Ordered from higher quality to lower resource use. Each canvas profile gets
 * its own dimension family so portrait destinations cannot inherit landscape
 * dimensions accidentally.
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
    private val landscapeProfiles = listOf(
        RtmpVideoProfile("HD", 1280, 720, 30, 2_500_000),
        RtmpVideoProfile("qHD", 960, 540, 30, 1_600_000),
        RtmpVideoProfile("SD", 854, 480, 30, 1_000_000),
        RtmpVideoProfile("Low", 640, 360, 30, 700_000)
    )

    private val portraitProfiles = listOf(
        RtmpVideoProfile("HD vertical", 720, 1280, 30, 2_500_000),
        RtmpVideoProfile("qHD vertical", 540, 960, 30, 1_600_000),
        RtmpVideoProfile("SD vertical", 480, 854, 30, 1_000_000),
        RtmpVideoProfile("Low vertical", 360, 640, 30, 700_000)
    )

    fun candidates(
        profile: SceneCanvasProfile = SceneCanvasProfile.LANDSCAPE_16_9
    ): List<RtmpVideoProfile> = when (profile) {
        SceneCanvasProfile.LANDSCAPE_16_9 -> landscapeProfiles
        SceneCanvasProfile.PORTRAIT_9_16 -> portraitProfiles
    }
}
