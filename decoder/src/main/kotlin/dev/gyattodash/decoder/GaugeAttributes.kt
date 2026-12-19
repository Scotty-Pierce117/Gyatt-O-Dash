package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonObject

/** The attribute groups the Paste special chooser offers. */
enum class AttributeSubset { All, Look, Motion, Data }

/**
 * Copy/paste of gauge-document attributes (not gauge identity, not an
 * instance's layout or overrides).
 *
 * The paste is a true replace of the chosen subset: a key in the subset that
 * the source does not carry is removed from the target instead of leaving the
 * target's old value behind. Identity fields (`schema_version`, `id`, `name`,
 * `renderer`) are never read from the source and stay the target's own.
 * Field order follows the existing [GaugeEdits] convention (`JsonObject(target
 * + (key to value))` keeps an existing key's position and appends a new one).
 */
object GaugeAttributes {

    fun applyAttributes(
        target: JsonObject,
        source: JsonObject,
        subset: AttributeSubset,
    ): JsonObject {
        val keys = when (subset) {
            AttributeSubset.All -> listOf("data", "style", "motion", "assets")
            AttributeSubset.Look -> listOf("style", "assets")
            AttributeSubset.Motion -> listOf("motion")
            AttributeSubset.Data -> listOf("data")
        }
        var next = target
        for (key in keys) {
            val value = source[key]
            next = if (value == null) JsonObject(next - key) else JsonObject(next + (key to value))
        }
        return next
    }
}
