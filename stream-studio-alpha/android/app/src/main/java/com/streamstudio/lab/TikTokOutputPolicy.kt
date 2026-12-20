package com.streamstudio.lab

internal data class TikTokOutputLayer(
    val stream: PcActiveStream,
    val layout: SceneCanvasLayerLayout
)

internal data class TikTokOutputPlan(
    val videoLayers: List<TikTokOutputLayer>,
    val audioSources: List<PcActiveStream>,
    val microphoneVolume: Float,
    val systemAudioVolume: Float
)

/** Resolves the saved portrait composition against the sources that are actually online. */
internal object TikTokOutputPolicy {
    fun buildPlan(
        streams: List<PcActiveStream>,
        storedCompositions: List<SceneCanvasComposition>?,
        activePreset: ScenePreset?,
        microphoneVolumePercent: Int,
        systemAudioVolumePercent: Int
    ): TikTokOutputPlan? {
        val active = streams.filter { it.state == "active" }
        val video = active
            .filter { it.kind == "window" || it.kind == "camera" }
            .sortedWith(compareBy<PcActiveStream> { if (it.kind == "window") 0 else 1 }.thenBy { it.sourceId })
            .take(2)
        if (video.isEmpty()) return null

        val sourceLayers = video.mapIndexed { index, stream ->
            ScenePresetLayer(
                sourceId = stream.sourceId,
                kind = stream.kind,
                displayName = stream.displayName,
                layout = SceneLayoutPolicy.defaultFor(stream.kind, index)
            )
        }
        val compositionInput = ScenePreset(
            id = activePreset?.id ?: "tiktok-output",
            name = activePreset?.name ?: "Salida TikTok",
            updatedAtEpochMillis = System.currentTimeMillis().coerceAtLeast(0L),
            layers = sourceLayers,
            microphoneVolumePercent = microphoneVolumePercent.coerceIn(0, 100),
            systemAudioVolumePercent = systemAudioVolumePercent.coerceIn(0, 100),
            canvasCompositions = storedCompositions ?: activePreset?.canvasCompositions.orEmpty()
        )
        val complete = ScenePresetStore.completeCanvasCompositions(compositionInput, activePreset)
        val portrait = complete.canvasCompositions.first {
            it.profile == SceneCanvasProfile.PORTRAIT_9_16
        }
        val layouts = ScenePresetStore.resolveCanvasLayouts(
            portrait,
            video.map { ScenePresetActiveLayer(it.sourceId, it.kind) }
        )
        val resolvedVideo = video.mapNotNull { stream ->
            val layout = layouts[stream.sourceId] ?: return@mapNotNull null
            TikTokOutputLayer(stream, layout)
        }
        if (resolvedVideo.isEmpty()) return null

        return TikTokOutputPlan(
            videoLayers = resolvedVideo.sortedBy { it.layout.z },
            audioSources = active.filter {
                it.kind == "microphone" || it.kind == "system_audio"
            },
            microphoneVolume = microphoneVolumePercent.coerceIn(0, 100) / 100f,
            systemAudioVolume = systemAudioVolumePercent.coerceIn(0, 100) / 100f
        )
    }
}
