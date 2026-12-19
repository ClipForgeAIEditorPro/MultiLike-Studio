package com.streamstudio.lab

/** Output aspect ratio/profile, independent from the phone's display orientation. */
internal enum class SceneCanvasProfile(
    val id: String,
    val width: Int,
    val height: Int,
    val label: String
) {
    LANDSCAPE_16_9("landscape-16x9", 1280, 720, "Horizontal 16:9"),
    PORTRAIT_9_16("portrait-9x16", 720, 1280, "Vertical 9:16");

    val aspectRatio: Float get() = width.toFloat() / height.toFloat()

    companion object {
        fun fromId(id: String): SceneCanvasProfile =
            entries.firstOrNull { it.id == id }
                ?: throw IllegalArgumentException("Formato de salida no compatible.")
    }
}

internal data class SceneOutputGroup(
    val profile: SceneCanvasProfile,
    val outputGroupId: String,
    val destinations: List<BroadcastDestination>
)

/**
 * Routing contract for independent horizontal and vertical output pipelines.
 * The current live service still has one compositor, so it must fail closed
 * until the two-compositor/encoder path is integrated.
 */
internal object SceneOutputRoutingPolicy {
    const val MAX_CANVAS_OUTPUTS = 2

    fun groupDestinations(destinations: List<BroadcastDestination>): List<SceneOutputGroup> {
        BroadcastDestinationPolicy.validate(destinations)
        val byProfile = linkedMapOf<SceneCanvasProfile, MutableList<BroadcastDestination>>()
        destinations.forEach { destination ->
            val profile = SceneCanvasProfile.fromId(destination.canvasProfileId)
            byProfile.getOrPut(profile) { mutableListOf() }.add(destination)
        }
        require(byProfile.size <= MAX_CANVAS_OUTPUTS) {
            "Solo se admiten los lienzos horizontal y vertical."
        }
        return byProfile.map { (profile, items) ->
            val groupIds = items.map { it.outputGroupId }.distinct()
            require(groupIds.size == 1) {
                "Cada lienzo debe compartir un único grupo de codificación."
            }
            SceneOutputGroup(profile, groupIds.single(), items.toList())
        }
    }

    fun requireCurrentServiceGroup(destinations: List<BroadcastDestination>): SceneOutputGroup {
        val groups = groupDestinations(destinations)
        require(groups.size == 1) {
            "Dual Canvas requiere dos compositores independientes; esta versión aún no los activa."
        }
        val group = groups.single()
        require(group.profile == SceneCanvasProfile.LANDSCAPE_16_9) {
            "La salida vertical aún no está conectada al compositor de emisión."
        }
        return group
    }
}
