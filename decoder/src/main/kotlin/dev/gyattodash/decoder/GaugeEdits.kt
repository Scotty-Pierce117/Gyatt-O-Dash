package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * The gauge editor's document edits (issue #60): the display range a gauge is
 * drawn against, and the units it is read out in.
 *
 * Both are facts of the **gauge document**, not of a placement: two instances
 * of one gauge share its scale and its units the way they share its renderer.
 * The dash document carries the placements and their per-instance overrides;
 * these land beside it, and an export re-bundles them with everything else
 * (ADR 0004 — the documents are what the phone authored).
 *
 * Every edit is written into the document field the model defines, and a
 * refused edit writes nothing: the rule is the model's own
 * (`dash/v2/validate.rs`), because a dash the phone writes must still be one
 * LibreTune accepts.
 */
object GaugeEdits {

    /** The facts the editor shows, read out of one gauge document. */
    data class Facts(
        val min: Double?,
        val max: Double?,
        val units: String?,
    ) {
        /** Whether the document carries a usable range to seed the fields from. */
        val hasRange: Boolean get() = min != null && max != null
    }

    /** What one write did: the document as it now stands, or why it did not. */
    sealed interface Outcome {
        /** The gauge document's new text; the caller pushes it to the host. */
        data class Written(val text: String) : Outcome

        /** Nothing was written; [message] is what the editor says. */
        data class Refused(val message: String) : Outcome
    }

    /** The range and units of one gauge document; a missing range reads as nulls. */
    fun facts(gauge: JsonObject): Facts {
        val data = gauge["data"] as? JsonObject
        val range = data?.get("range") as? JsonObject
        fun number(key: String): Double? = (range?.get(key) as? JsonPrimitive)?.doubleOrNull
        return Facts(
            min = number("min"),
            max = number("max"),
            units = data?.text("units"),
        )
    }

    /**
     * Why [min]..[max] cannot be a gauge's display range, or null when it can.
     *
     * The model's rule: the minimum must be strictly below the maximum, so a
     * reversed or empty range is an error rather than a preference. The two
     * numbers must also exist and be finite — a range of NaN reaches the
     * renderer as a division by zero.
     */
    fun rangeProblem(min: Double?, max: Double?): String? {
        if (min == null || max == null) return "A range needs both a minimum and a maximum."
        if (!min.isFinite() || !max.isFinite()) return "A range needs two finite numbers."
        if (min >= max) return "min (${number(min)}) must be less than max (${number(max)})"
        return null
    }

    /** The gauge document with its display range replaced; nothing else moves. */
    fun withRange(gauge: JsonObject, min: Double, max: Double): JsonObject {
        val range = JsonObject(
            mapOf("min" to JsonPrimitive(min), "max" to JsonPrimitive(max)),
        )
        return withData(gauge) { JsonObject(it + ("range" to range)) }
    }

    /**
     * The gauge document with its units replaced. A blank (or absent) value
     * removes the field: the model's `units` is optional, and an empty string
     * would print an empty suffix on the face.
     */
    fun withUnits(gauge: JsonObject, units: String?): JsonObject {
        val trimmed = units?.trim()?.takeIf { it.isNotEmpty() }
        return withData(gauge) { data ->
            if (trimmed == null) {
                JsonObject(data - "units")
            } else {
                JsonObject(data + ("units" to JsonPrimitive(trimmed)))
            }
        }
    }

    private fun withData(gauge: JsonObject, edit: (JsonObject) -> JsonObject): JsonObject {
        // A gauge without `data` is not a document the model accepts; it is
        // still the user's file, so the edit repairs the block it writes into
        // rather than replacing the gauge wholesale.
        val data = gauge["data"] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(gauge + ("data" to edit(data)))
    }

    /** 0.0 prints as "0": the message is read by a person, not a parser. */
    private fun number(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}
