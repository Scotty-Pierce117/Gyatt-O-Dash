package dev.gyattodash.decoder

/**
 * The state-colour tokens an editor may write (issue #60).
 *
 * The model's state palette is four tokens — `low_crit`, `low_warn`, `warn`,
 * `crit` — because `normal` is the gauge's own base look. A state style is the
 * per-placement layer the cascade resolves; a standalone gauge stores the same
 * colours in its own `style.palette`, which is the layer every placement of
 * that gauge shares.
 */
object StateColours {

    /** The four state tokens, in cold-to-hot order, each named after its state. */
    val TOKENS = listOf("low_crit", "low_warn", "warn", "crit")

    /**
     * A CSS colour the model accepts: `#rgb/#rgba/#rrggbb/#rrggbbaa`,
     * `rgb()`, `rgba()` or `transparent` (mirrors `validate.rs`'s deliberately
     * narrow `is_valid_color`). `null` means "remove the override".
     */
    fun problem(token: String, colour: String?): String? {
        if (token !in TOKENS) return "\"$token\" is not a state colour."
        if (colour == null) return null
        if (!isValid(colour)) {
            return "\"$colour\" is not a colour the desktop accepts " +
                "(use #rrggbb, #rrggbbaa, rgb() or rgba())."
        }
        return null
    }

    fun isValid(value: String): Boolean {
        val text = value.trim()
        if (text == "transparent") return true
        if (text.startsWith("#")) {
            val hex = text.substring(1)
            return hex.length in setOf(3, 4, 6, 8) &&
                hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        }
        val lower = text.lowercase()
        if (lower.startsWith("rgb(")) {
            val inner = lower.removePrefix("rgb(")
            if (!inner.endsWith(")")) return false
            val parts = inner.dropLast(1).split(",").map { it.trim() }
            return parts.size == 3 && parts.all { byte(it) }
        }
        if (lower.startsWith("rgba(")) {
            val inner = lower.removePrefix("rgba(")
            if (!inner.endsWith(")")) return false
            val parts = inner.dropLast(1).split(",").map { it.trim() }
            return parts.size == 4 &&
                parts.take(3).all { byte(it) } &&
                alpha(parts[3])
        }
        return false
    }

    private fun byte(text: String): Boolean {
        val value = text.toIntOrNull() ?: return false
        return value in 0..255
    }

    /**
     * The model's `validate.rs` rule accepts an `rgba()` alpha only when it is
     * a number (never a Java `toDoubleOrNull` extra like `0.5f` or a hex
     * float), and the phone narrows that further to a finite fraction in 0..1:
     * `NaN`, `Infinity`, an overflowed `1e400` and an oversized `1e300` must
     * never be authored into a document.
     */
    private fun alpha(text: String): Boolean {
        if (!NUMBER.matches(text)) return false
        val value = text.toDoubleOrNull() ?: return false
        return value.isFinite() && value in 0.0..1.0
    }

    /** A plain decimal (with optional exponent) in the shape Rust's `f64` parser takes. */
    private val NUMBER = Regex("^[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?$")
}
