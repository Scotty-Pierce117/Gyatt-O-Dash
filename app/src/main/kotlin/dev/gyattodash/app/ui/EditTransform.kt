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

    /** Six-decimal frame percent for an OutlinedTextField, no trailing zeros. */
    fun format(value: Double): String {
        if (!value.isFinite() || value == 0.0) return "0"
        return BigDecimal.valueOf(value)
            .setScale(6, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString()
    }

    /**
     * Compact field display for the narrow Transform panel: up to two decimal
     * places, no trailing zeros (E-06). The stored value is untouched unless
     * the field is edited, so applying an untouched field keeps full precision.
     */
    fun formatDisplay(value: Double): String {
        if (!value.isFinite() || value == 0.0) return "0"
        return BigDecimal.valueOf(value)
            .setScale(2, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString()
    }

    /** Parses a typed percent; blank and invalid/non-finite both return null. */
    fun parse(text: String): Double? {
        val cleaned = text.trim().replace(',', '.')
        if (cleaned.isEmpty()) return null
        return cleaned.toDoubleOrNull()?.takeIf { it.isFinite() }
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
