package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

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
 * The readout family's **typography** is the same kind of fact: the font
 * family/weight/italic/tracking, the size, alignment and inline-units switch
 * live in the gauge's `style.readout`, and the digit count in its `data`
 * (the model puts `digits` on the data binding, not on the readout's style —
 * see below). Nothing here writes a value the model would read differently, and
 * a cleared field is removed rather than written as an empty one, so the family
 * default comes back through the cascade.
 *
 * Every edit is written into the document field the model defines, and a
 * refused edit writes nothing: the rule is the model's own
 * (`dash/v2/validate.rs`), because a dash the phone writes must still be one
 * LibreTune accepts.
 */
object GaugeEdits {

    /**
     * The readout family's typography (`style.readout` plus `data.digits`).
     *
     * The field names are the model's: `family`, `weight`, `italic`, `tracking`
     * (FontRef), `size`, `align` and `unit_inline` (ReadoutStyle), and `digits`
     * — which `ReadoutStyle` does **not** carry: the model keeps the decimal
     * count on the gauge's `data`. A null field is an override that is absent,
     * so the cascade's family default applies.
     *
     * Not exposed by the editor's stage-3 section, though they sit beside
     * these: `readout.tabular`, `readout.plate`, `readout.plate_radius`, and the
     * title block. They are read and written through untouched by every edit
     * here.
     */
    data class Typography(
        val family: String? = null,
        val weight: Int? = null,
        val italic: Boolean? = null,
        /** Letter spacing in ems. */
        val tracking: Double? = null,
        /** Font size as a fraction of the short edge. */
        val size: Double? = null,
        /** `left`, `center` or `right`. */
        val align: String? = null,
        /** Decimal digits in the value readout, 0..6 (the readout clamps higher). */
        val digits: Int? = null,
        /** Units after the value (true) or below it (false). */
        val unitInline: Boolean? = null,
    )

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
        /** The readout family's typography; empty when the gauge sets none. */
        val typography: Typography = Typography(),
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

    /** The range, units, threshold and typography facts of one gauge document. */
    fun facts(gauge: JsonObject): Facts {
        val data = gauge["data"] as? JsonObject
        val range = data?.get("range") as? JsonObject
        fun number(key: String): Double? = (range?.get(key) as? JsonPrimitive)?.doubleOrNull
        val zone = zoneOf(gauge)
        val style = gauge["style"] as? JsonObject
        val palette = style?.get("palette") as? JsonObject
        val readout = style?.get("readout") as? JsonObject
        val font = readout?.get("font") as? JsonObject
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
            typography = Typography(
                family = font?.text("family"),
                weight = (font?.get("weight") as? JsonPrimitive)?.intOrNull,
                italic = (font?.get("italic") as? JsonPrimitive)?.booleanOrNull,
                tracking = (font?.get("tracking") as? JsonPrimitive)?.doubleOrNull,
                size = (readout?.get("size") as? JsonPrimitive)?.doubleOrNull,
                align = readout?.text("align"),
                digits = (data?.get("digits") as? JsonPrimitive)?.intOrNull,
                unitInline = (readout?.get("unit_inline") as? JsonPrimitive)?.booleanOrNull,
            ),
        )
    }

    /**
     * The gauge document with its readout typography replaced in one edit.
     *
     * The style fields land in `style.readout` (`font.family`, `font.weight`,
     * `font.italic`, `font.tracking`, `size`, `align`, `unit_inline`) and the
     * digit count in `data.digits`, because that is where the model keeps it.
     * A null field is **removed**, not written as a default: the cascade then
     * supplies the family's own value (and an absent `digits` reads as zero).
     * Fields this section does not own — `tabular`, `plate`, `plate_radius` —
     * and every other style block are merged through untouched, and empty
     * shells left by a removal are pruned so the document carries no entry
     * that overrides nothing.
     */
    fun withTypography(gauge: JsonObject, typography: Typography): JsonObject {
        val style = (gauge["style"] as? JsonObject) ?: JsonObject(emptyMap())
        val readout = (style["readout"] as? JsonObject) ?: JsonObject(emptyMap())
        val font = (readout["font"] as? JsonObject) ?: JsonObject(emptyMap())
        val family = typography.family?.trim()?.takeIf { it.isNotEmpty() }

        var nextFont = font
        nextFont = field(nextFont, "family", family?.let { JsonPrimitive(it) })
        nextFont = field(nextFont, "weight", typography.weight?.let { JsonPrimitive(it) })
        nextFont = field(nextFont, "italic", typography.italic?.let { JsonPrimitive(it) })
        nextFont = field(nextFont, "tracking", typography.tracking?.let { JsonPrimitive(it) })

        var nextReadout = if (nextFont.isEmpty()) {
            JsonObject(readout - "font")
        } else {
            JsonObject(readout + ("font" to nextFont))
        }
        nextReadout = field(nextReadout, "size", typography.size?.let { JsonPrimitive(it) })
        nextReadout = field(nextReadout, "align", typography.align?.let { JsonPrimitive(it) })
        nextReadout = field(
            nextReadout,
            "unit_inline",
            typography.unitInline?.let { JsonPrimitive(it) },
        )

        val nextStyle = if (nextReadout.isEmpty()) {
            JsonObject(style - "readout")
        } else {
            JsonObject(style + ("readout" to nextReadout))
        }
        val withStyle = if (nextStyle.isEmpty()) {
            JsonObject(gauge - "style")
        } else {
            JsonObject(gauge + ("style" to nextStyle))
        }
        return withData(withStyle) { data ->
            field(data, "digits", typography.digits?.let { JsonPrimitive(it) })
        }
    }

    /** The typography's allowed alignments (the model's `TextAlign`). */
    val ALIGNMENTS = listOf("left", "center", "right")

    /**
     * Why [typography] cannot be written, or null when it can.
     *
     * The model's shapes bound the fields: a CSS weight is 100..900, a size is
     * a positive fraction, an alignment is one of three names, and `digits` is
     * a whole count the readout understands (0..6 — `formatValue` clamps above
     * that, so a larger number would silently do nothing).
     */
    fun typographyProblem(typography: Typography): String? {
        typography.weight?.let { weight ->
            if (weight !in 100..900) return "The weight is a CSS weight from 100 to 900."
        }
        typography.tracking?.let { tracking ->
            if (!tracking.isFinite()) return "Tracking must be a finite number of ems."
        }
        typography.size?.let { size ->
            if (!size.isFinite() || size <= 0.0) {
                return "The size is a fraction of the short edge and must be greater than 0."
            }
        }
        typography.align?.let { align ->
            if (align !in ALIGNMENTS) return "Alignment must be left, center or right."
        }
        typography.digits?.let { digits ->
            if (digits !in 0..6) return "Digits must be a whole number from 0 to 6."
        }
        return null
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

    /**
     * [obj] with [key] set to [value], or with the key removed when the value
     * is null — a cleared field is an absent override, never an empty string.
     */
    private fun field(obj: JsonObject, key: String, value: JsonPrimitive?): JsonObject =
        if (value == null) JsonObject(obj - key) else JsonObject(obj + (key to value))

    /** 0.0 prints as "0": the message is read by a person, not a parser. */
    private fun number(value: Double): String = Thresholds.number(value)

    private fun JsonObject.text(key: String): String? = Thresholds.text(this, key)
}
