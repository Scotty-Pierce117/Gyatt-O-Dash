package dev.gyattodash.app

import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** What the Transform page's Apply decided: a rect to write or an inline refusal. */
internal sealed interface TransformOutcome {
    data class Rect(val rect: LayoutRect) : TransformOutcome
    data class Refused(val message: String) : TransformOutcome
}

/**
 * Transform page numeric helpers: compact frame-percent text for the fields
 * and the parse/validate step that feeds [EditGeometry.transformRect]. Kept
 * pure so the field rules can be tested without Compose.
 */
internal object EditTransform {

    /**
     * Frame percent for an OutlinedTextField rounded to [decimals] places
     * (default six), no trailing zeros.
     */
    fun format(value: Double, decimals: Int = 6): String {
        if (!value.isFinite() || value == 0.0) return "0"
        return BigDecimal.valueOf(value)
            .setScale(decimals, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString()
    }

    /**
     * Compact field display for the narrow Transform panel: up to two decimal
     * places, no trailing zeros (E-06). The stored value is untouched unless
     * the field is edited, so applying an untouched field keeps full precision.
     */
    fun formatDisplay(value: Double): String = format(value, decimals = 2)

    /**
     * Parses typed numeric text; blank and invalid/non-finite both return null.
     *
     * Both decimal marks are accepted (comma is normalised to dot, G-21), so a
     * locale IME that types `,` works too. Numeric fields keep a decimal
     * keypad; fields whose model value may be negative pair it with a compact
     * ± toggle ([toggleSign]) because some soft keyboards omit `-`.
     */
    fun parse(text: String): Double? {
        val cleaned = text.trim().replace(',', '.')
        if (cleaned.isEmpty()) return null
        return cleaned.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /**
     * Flips the sign of the field's current text for the shared ± affordance
     * (G-21): a typed value or comma decimal becomes negative, an already
     * negative value becomes positive, and a blank field becomes a lone `-`
     * so the next digits type a negative value. A lone `-` clears back to
     * blank. Operates on trimmed text so stray whitespace never blocks the
     * flip.
     */
    fun toggleSign(text: String): String {
        val trimmed = text.trim()
        return when {
            trimmed.isEmpty() -> "-"
            trimmed == "-" -> ""
            trimmed.startsWith("-") -> trimmed.substring(1)
            trimmed.startsWith("+") -> "-" + trimmed.substring(1)
            else -> "-$trimmed"
        }
    }

    /**
     * Parses the four fields (blank keeps [current]'s side) and clamps/snaps
     * through [EditGeometry.transformRect]. Invalid text or a non-positive
     * width/height returns a message the page shows inline.
     */
    fun apply(
        current: LayoutRect,
        xText: String,
        yText: String,
        wText: String,
        hText: String,
        snap: Boolean,
    ): TransformOutcome {
        fun field(text: String): Pair<Boolean, Double?> {
            if (text.isBlank()) return true to null
            val parsed = parse(text) ?: return false to null
            return true to parsed
        }
        val (xOk, x) = field(xText)
        val (yOk, y) = field(yText)
        val (wOk, w) = field(wText)
        val (hOk, h) = field(hText)
        if (!xOk || !yOk || !wOk || !hOk) {
            return TransformOutcome.Refused("Enter valid numbers for X, Y, W and H.")
        }
        val rect = EditGeometry.transformRect(current, x, y, w, h, snap = snap)
            ?: return TransformOutcome.Refused("Width and height must be greater than 0.")
        return TransformOutcome.Rect(rect)
    }
}

/** The stored sides as the dash JSON's layout object, for applyLayouts. */
internal fun LayoutRect.toLayoutJson(): JsonObject = JsonObject(
    linkedMapOf(
        "x" to JsonPrimitive(x),
        "y" to JsonPrimitive(y),
        "w" to JsonPrimitive(w),
        "h" to JsonPrimitive(h),
    ),
)

/** Reads a stored layout JSON object back as a finite [LayoutRect], or null. */
internal fun JsonObject.toLayoutRect(): LayoutRect? {
    fun number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
    val x = number("x") ?: return null
    val y = number("y") ?: return null
    val w = number("w") ?: return null
    val h = number("h") ?: return null
    val values = listOf(x, y, w, h)
    if (values.any { !it.isFinite() }) return null
    return LayoutRect(x, y, w, h)
}
