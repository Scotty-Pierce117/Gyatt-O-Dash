package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * The five-state model's four boundaries and the rules both a standalone
 * gauge's `data` and a dash-level group's threshold set obey (issue #60).
 *
 * The order is the model's own (`dash/v2/validate.rs`):
 * `low_crit < low_warn < warn < crit`. Absent boundaries are skipped and the
 * remaining pairs must still be strictly ascending, exactly as the validator
 * reads them — an editor that wrote a different order would produce a dash
 * LibreTune refuses to open.
 */
object Thresholds {

    /** The boundary fields, low to high; each is optional in the model. */
    val BOUNDARIES = listOf("low_crit", "low_warn", "warn", "crit")

    /** The five states in evaluation order (`normal` has no boundary). */
    val STATES = listOf("low_crit", "low_warn", "normal", "warn", "crit")

    /** One threshold set. A null boundary is absent, not zero. */
    data class Values(
        val lowCrit: Double? = null,
        val lowWarn: Double? = null,
        val warn: Double? = null,
        val crit: Double? = null,
    ) {
        fun get(boundary: String): Double? = when (boundary) {
            "low_crit" -> lowCrit
            "low_warn" -> lowWarn
            "warn" -> warn
            "crit" -> crit
            else -> null
        }

        val isUnset: Boolean get() = lowCrit == null && lowWarn == null && warn == null && crit == null
    }

    /** The four boundaries of one `data` (or group) object; absent reads null. */
    fun of(obj: JsonObject): Values = Values(
        lowCrit = number(obj, "low_crit"),
        lowWarn = number(obj, "low_warn"),
        warn = number(obj, "warn"),
        crit = number(obj, "crit"),
    )

    /** [obj] with its four boundaries replaced; a null removes the field. */
    fun write(obj: JsonObject, values: Values): JsonObject {
        var next = obj
        for (boundary in BOUNDARIES) {
            val value = values.get(boundary)
            next = if (value == null) {
                JsonObject(next - boundary)
            } else {
                JsonObject(next + (boundary to JsonPrimitive(value)))
            }
        }
        return next
    }

    /**
     * Why [values] cannot be a threshold set, or null when it can.
     *
     * Mirrors `validate.rs`: every present value must be finite, and each
     * adjacent present pair must strictly ascend. The message names both
     * boundaries so the editor can explain the refusal in the sheet.
     */
    fun problem(values: Values): String? {
        for (boundary in BOUNDARIES) {
            val value = values.get(boundary) ?: continue
            if (!value.isFinite()) return "A threshold must be a finite number."
        }
        var lowerName: String? = null
        var lowerValue: Double? = null
        for (boundary in BOUNDARIES) {
            val value = values.get(boundary) ?: continue
            val previousName = lowerName
            val previousValue = lowerValue
            if (previousName != null && previousValue != null && previousValue >= value) {
                return "thresholds must ascend low_crit < low_warn < warn < crit; " +
                    "$boundary (${number(value)}) must be above " +
                    "$previousName (${number(previousValue)})"
            }
            lowerName = boundary
            lowerValue = value
        }
        return null
    }

    /** A hysteresis margin must be finite and non-negative (the model's rule). */
    fun marginProblem(value: Double?, label: String): String? {
        if (value == null) return null
        if (!value.isFinite() || value < 0.0) {
            return "$label must be a finite, non-negative margin."
        }
        return null
    }

    /** A zone fade is a duration: finite and non-negative (0 = instant). */
    fun fadeProblem(value: Double?): String? {
        if (value == null) return null
        if (!value.isFinite() || value < 0.0) {
            return "The fade must be a finite, non-negative duration (0 = instant)."
        }
        return null
    }

    /**
     * A number as a person reads it in a refusal message: integral values lose
     * the `.0`, decimals lose Java's scientific notation (`1.0E300` becomes
     * its plain decimal form) and trailing zeros are stripped.
     */
    fun number(value: Double): String {
        if (value.isNaN()) return "NaN"
        if (value.isInfinite()) return if (value > 0) "Infinity" else "-Infinity"
        if (value == 0.0) return "0"
        if (value == value.toLong().toDouble()) return value.toLong().toString()
        return java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    }

    private fun number(obj: JsonObject, key: String): Double? =
        (obj[key] as? JsonPrimitive)?.doubleOrNull

    /** A JSON object's textual field, trimmed to null when blank. */
    internal fun text(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}
