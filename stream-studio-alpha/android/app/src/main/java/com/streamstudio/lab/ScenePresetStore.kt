package com.streamstudio.lab

import org.json.JSONArray
import org.json.JSONObject

internal data class ScenePresetLayer(
    val sourceId: String,
    val kind: String,
    val displayName: String,
    val layout: SceneLayerLayout
)

internal data class ScenePreset(
    val id: String,
    val name: String,
    val updatedAtEpochMillis: Long,
    val layers: List<ScenePresetLayer>,
    val microphoneVolumePercent: Int = 100,
    val systemAudioVolumePercent: Int = 100
)

internal data class ScenePresetActiveLayer(val sourceId: String, val kind: String)

/** Versioned local scene library. Kind fallback is used only when the match is unambiguous. */
internal object ScenePresetStore {
    const val MAX_PRESETS = 12
    const val MAX_NAME_LENGTH = 32
    private const val SCHEMA_VERSION = 1
    private val supportedKinds = setOf("window", "camera")

    fun normalizeName(raw: String): String {
        val name = raw.trim().replace(Regex("\\s+"), " ")
        require(name.isNotEmpty()) { "Escribe un nombre para la escena." }
        require(name.length <= MAX_NAME_LENGTH) { "El nombre no puede superar $MAX_NAME_LENGTH caracteres." }
        require(name.none { Character.isISOControl(it) }) { "El nombre contiene caracteres no permitidos." }
        return name
    }

    fun upsert(existing: List<ScenePreset>, candidate: ScenePreset): List<ScenePreset> {
        validateCollection(existing)
        val safe = candidate.copy(
            name = normalizeName(candidate.name),
            layers = candidate.layers.map { it.copy(layout = SceneLayoutPolicy.clamp(it.layout)) },
            microphoneVolumePercent = candidate.microphoneVolumePercent.coerceIn(0, 100),
            systemAudioVolumePercent = candidate.systemAudioVolumePercent.coerceIn(0, 100)
        )
        validatePreset(safe)
        val idIndex = existing.indexOfFirst { it.id == safe.id }
        val nameIndex = existing.indexOfFirst { it.name.equals(safe.name, ignoreCase = true) }
        require(idIndex < 0 || nameIndex < 0 || idIndex == nameIndex) {
            "Ya existe otra escena con ese nombre."
        }
        val replaceIndex = when {
            idIndex >= 0 -> idIndex
            nameIndex >= 0 -> nameIndex
            else -> -1
        }
        if (replaceIndex < 0) require(existing.size < MAX_PRESETS) {
            "Has alcanzado el límite de $MAX_PRESETS escenas guardadas."
        }
        return existing.toMutableList().apply {
            if (replaceIndex >= 0) this[replaceIndex] = safe.copy(id = this[replaceIndex].id)
            else add(safe)
        }
    }

    fun delete(existing: List<ScenePreset>, id: String): List<ScenePreset> {
        validateCollection(existing)
        return existing.filterNot { it.id == id }
    }

    fun encode(presets: List<ScenePreset>): String {
        validateCollection(presets)
        val items = JSONArray()
        presets.forEach { preset ->
            val layerItems = JSONArray()
            preset.layers.forEach { layer ->
                val layout = SceneLayoutPolicy.clamp(layer.layout)
                layerItems.put(
                    JSONObject()
                        .put("sourceId", layer.sourceId)
                        .put("kind", layer.kind)
                        .put("displayName", layer.displayName)
                        .put("x", layout.x)
                        .put("y", layout.y)
                        .put("width", layout.width)
                        .put("z", layout.z)
                        .put("locked", layout.locked)
                        .put("visible", layout.visible)
                        .put("opacity", layout.opacity)
                        .put("rotationDegrees", layout.rotationDegrees)
                        .put("cropZoom", layout.crop.zoom)
                        .put("cropPanX", layout.crop.panX)
                        .put("cropPanY", layout.crop.panY)
                )
            }
            items.put(
                JSONObject()
                    .put("id", preset.id)
                    .put("name", preset.name)
                    .put("updatedAtEpochMillis", preset.updatedAtEpochMillis)
                    .put("microphoneVolumePercent", preset.microphoneVolumePercent)
                    .put("systemAudioVolumePercent", preset.systemAudioVolumePercent)
                    .put("layers", layerItems)
            )
        }
        return JSONObject().put("schemaVersion", SCHEMA_VERSION).put("presets", items).toString()
    }

    fun decode(raw: String): List<ScenePreset> {
        val root = JSONObject(raw)
        require(root.optInt("schemaVersion", -1) == SCHEMA_VERSION) {
            "La biblioteca de escenas usa una versión que esta aplicación no reconoce."
        }
        val items = root.optJSONArray("presets")
            ?: throw IllegalArgumentException("La biblioteca de escenas está incompleta.")
        require(items.length() <= MAX_PRESETS) { "La biblioteca supera el límite admitido." }
        val decoded = buildList {
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index)
                    ?: throw IllegalArgumentException("Hay una escena dañada en la biblioteca.")
                val layerItems = item.optJSONArray("layers")
                    ?: throw IllegalArgumentException("Una escena no contiene sus capas.")
                require(layerItems.length() in 1..2) {
                    "Una escena debe contener una o dos capas de vídeo."
                }
                val layers = buildList {
                    for (layerIndex in 0 until layerItems.length()) {
                        val entry = layerItems.optJSONObject(layerIndex)
                            ?: throw IllegalArgumentException("Hay una capa dañada en una escena.")
                        val sourceId = entry.optString("sourceId", "").trim()
                        val kind = entry.optString("kind", "").trim()
                        val displayName = entry.optString("displayName", "").trim()
                        require(sourceId.isNotEmpty() && sourceId.length <= 256) {
                            "Una capa contiene un identificador de fuente no válido."
                        }
                        require(kind in supportedKinds) { "Tipo de fuente no compatible." }
                        require(displayName.isNotEmpty() && displayName.length <= 128) {
                            "Una capa contiene un nombre de fuente no válido."
                        }
                        val layout = SceneLayoutPolicy.clamp(
                            SceneLayerLayout(
                                x = entry.optDouble("x", 0.0).toFloat(),
                                y = entry.optDouble("y", 0.0).toFloat(),
                                width = entry.optDouble("width", 0.30).toFloat(),
                                z = entry.optInt("z", 0),
                                locked = entry.optBoolean("locked", false),
                                visible = entry.optBoolean("visible", true),
                                opacity = entry.optDouble("opacity", 1.0).toFloat(),
                                rotationDegrees = entry.optInt("rotationDegrees", 0),
                                crop = SceneCropState(
                                    zoom = entry.optDouble("cropZoom", 1.0).toFloat(),
                                    panX = entry.optDouble("cropPanX", 0.0).toFloat(),
                                    panY = entry.optDouble("cropPanY", 0.0).toFloat()
                                )
                            )
                        )
                        add(ScenePresetLayer(sourceId, kind, displayName, layout))
                    }
                }
                require(layers.map { it.sourceId }.distinct().size == layers.size) {
                    "Una escena contiene una fuente repetida."
                }
                add(
                    ScenePreset(
                        id = item.optString("id", ""),
                        name = normalizeName(item.optString("name", "")),
                        updatedAtEpochMillis = item.optLong("updatedAtEpochMillis", 0L),
                        layers = layers,
                        microphoneVolumePercent = item.optInt("microphoneVolumePercent", 100).coerceIn(0, 100),
                        systemAudioVolumePercent = item.optInt("systemAudioVolumePercent", 100).coerceIn(0, 100)
                    )
                )
            }
        }
        validateCollection(decoded)
        return decoded
    }

    fun resolveLayouts(
        presetLayers: List<ScenePresetLayer>,
        activeLayers: List<ScenePresetActiveLayer>
    ): Map<String, SceneLayerLayout> {
        val saved = presetLayers.toMutableList()
        val active = activeLayers.toMutableList()
        val resolved = linkedMapOf<String, SceneLayerLayout>()
        activeLayers.forEach { current ->
            val index = saved.indexOfFirst { it.sourceId == current.sourceId && it.kind == current.kind }
            if (index >= 0) {
                resolved[current.sourceId] = SceneLayoutPolicy.clamp(saved.removeAt(index).layout)
                active.removeAll { it.sourceId == current.sourceId }
            }
        }
        val kinds = (saved.map { it.kind } + active.map { it.kind }).distinct()
        kinds.forEach { kind ->
            val savedOfKind = saved.filter { it.kind == kind }
            val activeOfKind = active.filter { it.kind == kind }
            if (savedOfKind.size == 1 && activeOfKind.size == 1) {
                val current = activeOfKind.single()
                resolved[current.sourceId] = SceneLayoutPolicy.clamp(savedOfKind.single().layout)
                saved.remove(savedOfKind.single())
                active.remove(current)
            }
        }
        return resolved
    }

    private fun validateCollection(presets: List<ScenePreset>) {
        require(presets.size <= MAX_PRESETS) { "Has alcanzado el límite de escenas guardadas." }
        require(presets.map { it.id }.distinct().size == presets.size) {
            "La biblioteca contiene identificadores repetidos."
        }
        require(presets.map { normalizeName(it.name).lowercase() }.distinct().size == presets.size) {
            "La biblioteca contiene nombres repetidos."
        }
        presets.forEach(::validatePreset)
    }

    private fun validatePreset(preset: ScenePreset) {
        require(preset.id.isNotBlank() && preset.id.length <= 64) { "Identificador de escena no válido." }
        require(normalizeName(preset.name) == preset.name) { "El nombre de la escena no está normalizado." }
        require(preset.updatedAtEpochMillis >= 0L) { "Fecha de escena no válida." }
        require(preset.layers.size in 1..2) { "Una escena debe contener una o dos capas de vídeo." }
        require(preset.layers.map { it.sourceId }.distinct().size == preset.layers.size) {
            "Una escena contiene una fuente repetida."
        }
        preset.layers.forEach { layer ->
            require(layer.sourceId.isNotBlank() && layer.sourceId.length <= 256)
            require(layer.kind in supportedKinds)
            require(layer.displayName.isNotBlank() && layer.displayName.length <= 128)
        }
    }
}
