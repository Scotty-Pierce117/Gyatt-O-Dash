package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * The gauge editor's document edits (issue #60).
 *
 * The display range and units are facts of the **gauge document**, not of a
 * placement: two instances of one gauge share its scale and its units the way
 * they share its renderer. The standalone thresholds are the same kind of fact
 * (the gauge's own `data` boundaries, its zone-slot `jitter` and `fade_ms`, and
 * its base palette state colours), while a group member's thresholds live on
 * the dash-level group and its state colours on the placement's `state_style`.
 *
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
        /** The standalone thresholds (`data.low_crit` … `data.crit`). */
        val thresholds: Thresholds.Values = Thresholds.Values(),
        /** The zone slot's hysteresis (`motion.elements.zone.jitter`). */
        val zoneJitter: Double? = null,
        /** The zone slot's fade (`motion.elements.zone.fade_ms`, 0 = instant). */
        val zoneFadeMs: Double? = null,
        /** The gauge's base state palette (`style.palette`), keyed by token. */
        val palette: Map<String, String> = emptyMap(),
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

    /** The range, units and threshold facts of one gauge document. */
    fun facts(gauge: JsonObject): Facts {
        val data = gauge["data"] as? JsonObject
        val range = data?.get("range") as? JsonObject
        fun number(key: String): Double? = (range?.get(key) as? JsonPrimitive)?.doubleOrNull
        val zone = zoneOf(gauge)
        val palette = (gauge["style"] as? JsonObject)?.get("palette") as? JsonObject
        return Facts(
            min = number("min"),
            max = number("max"),
            units = data?.text("units"),
            thresholds = data?.let(Thresholds::of) ?: Thresholds.Values(),
            zoneJitter = (zone?.get("jitter") as? JsonPrimitive)?.doubleOrNull,
            zoneFadeMs = (zone?.get("fade_ms") as? JsonPrimitive)?.doubleOrNull,
            palette = StateColours.TOKENS.mapNotNull { token ->
                (palette?.get(token) as? JsonPrimitive)?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?.let { token to it }
            }.toMap(),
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

    /**
     * The gauge document with its standalone thresholds, zone jitter and zone
     * fade replaced in one edit. A null threshold or margin removes the field
     * (the model's boundaries are optional; an absent boundary is skipped by
     * the order rule).
     */
    fun withThresholds(
        gauge: JsonObject,
        thresholds: Thresholds.Values,
        jitter: Double?,
        fadeMs: Double?,
    ): JsonObject = withZoneMotion(
        withData(gauge) { Thresholds.write(it, thresholds) },
        jitter,
        fadeMs,
    )

    /**
     * The gauge document with the zone slot's jitter/fade replaced. The zone is
     * `motion.elements.zone`; empty objects left behind by a removal are pruned
     * so the document does not carry a meaningless shell.
     */
    fun withZoneMotion(gauge: JsonObject, jitter: Double?, fadeMs: Double?): JsonObject {
        val motion = (gauge["motion"] as? JsonObject) ?: JsonObject(emptyMap())
        val elements = (motion["elements"] as? JsonObject) ?: JsonObject(emptyMap())
        val zone = (elements["zone"] as? JsonObject) ?: JsonObject(emptyMap())

        var nextZone = zone
        nextZone = if (jitter == null) JsonObject(nextZone - "jitter")
        else JsonObject(nextZone + ("jitter" to JsonPrimitive(jitter)))
        nextZone = if (fadeMs == null) JsonObject(nextZone - "fade_ms")
        else JsonObject(nextZone + ("fade_ms" to JsonPrimitive(fadeMs)))

        val nextElements = if (nextZone.isEmpty()) JsonObject(elements - "zone")
        else JsonObject(elements + ("zone" to nextZone))
        val nextMotion = if (nextElements.isEmpty()) JsonObject(motion - "elements")
        else JsonObject(motion + ("elements" to nextElements))
        return if (nextMotion.isEmpty()) {
            JsonObject(gauge - "motion")
        } else {
            JsonObject(gauge + ("motion" to nextMotion))
        }
    }

    /**
     * The gauge document with one base state colour replaced (`style.palette`).
     * This is the standalone gauge's shared state layer; a group member stores
     * its own in `state_style` instead, so one placement can paint differently.
     */
    fun withStateColour(gauge: JsonObject, token: String, colour: String?): JsonObject {
        val style = (gauge["style"] as? JsonObject) ?: JsonObject(emptyMap())
        val palette = (style["palette"] as? JsonObject) ?: JsonObject(emptyMap())
        val value = colour?.trim()?.takeIf { it.isNotEmpty() }
        val nextPalette = if (value == null) {
            JsonObject(palette - token)
        } else {
            JsonObject(palette + (token to JsonPrimitive(value)))
        }
        val nextStyle = if (nextPalette.isEmpty()) JsonObject(style - "palette")
        else JsonObject(style + ("palette" to nextPalette))
        return if (nextStyle.isEmpty()) {
            JsonObject(gauge - "style")
        } else {
            JsonObject(gauge + ("style" to nextStyle))
        }
    }

    private fun zoneOf(gauge: JsonObject): JsonObject? =
        (((gauge["motion"] as? JsonObject)?.get("elements") as? JsonObject)
            ?.get("zone")) as? JsonObject

    private fun withData(gauge: JsonObject, edit: (JsonObject) -> JsonObject): JsonObject {
        // A gauge without `data` is not a document the model accepts; it is
        // still the user's file, so the edit repairs the block it writes into
        // rather than replacing the gauge wholesale.
        val data = gauge["data"] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(gauge + ("data" to edit(data)))
    }

    /** 0.0 prints as "0": the message is read by a person, not a parser. */
    private fun number(value: Double): String = Thresholds.number(value)

    private fun JsonObject.text(key: String): String? = Thresholds.text(this, key)
}
