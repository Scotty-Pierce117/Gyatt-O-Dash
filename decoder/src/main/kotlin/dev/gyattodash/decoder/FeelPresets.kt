package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The six built-in feel presets, as motion specs a document can carry.
 *
 * The phone's edit surface picks a preset by id; a **document** cannot — a
 * baked instance carries the resolved spec fields, which is what the desktop's
 * `motion_overrides` layer reads and what a phone export lifts verbatim.
 *
 * Source of truth: LibreTune `packages/gauge-core/src/motion/presets.ts`,
 * vendored into `app/src/main/assets/gauge-core.js`. The values are pinned by
 * `DocumentsTest`; if the engine's presets ever change, this table and its
 * test move with them.
 */
object FeelPresets {

    /** The specs exactly as the engine resolves them. */
    val specs: Map<String, JsonObject> = mapOf(
        "instant" to buildJsonObject { put("model", "instant") },
        "responsive" to buildJsonObject {
            put("model", "ema")
            put("tau_ms", 45.0)
        },
        "smooth" to buildJsonObject {
            put("model", "ema")
            put("tau_ms", 160.0)
        },
        "analog" to buildJsonObject {
            put("model", "spring")
            put("stiffness", 300.0)
            put("damping_ratio", 0.9)
            put("fall_scale", 0.7)
        },
        "heavy" to buildJsonObject {
            put("model", "spring")
            put("stiffness", 90.0)
            put("damping_ratio", 1.0)
            put("fall_scale", 0.8)
        },
        "racing" to buildJsonObject {
            put("model", "spring")
            put("stiffness", 900.0)
            put("damping_ratio", 0.55)
            put("fall_scale", 0.5)
        },
    )

    /**
     * A preset as an instance's `motion_overrides`: the chosen id (so a picker
     * can show what the user chose) with the spec fields the engine merges
     * beneath it.
     */
    fun spec(id: String): JsonObject? {
        val base = specs[id] ?: return null
        return JsonObject(buildMap {
            put("preset", JsonPrimitive(id))
            base.forEach { (key, value) -> put(key, value) }
        })
    }
}
