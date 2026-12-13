package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The dashboard's **page frame** (ADR 0005, decision #32).
 *
 * Every page is a fixed normalized `0..1` canvas at the dashboard's design
 * aspect. The aspect is recorded in the bundle — `viewport.aspect` in an
 * imported Baseline, or in a phone-authored entry's cloned `manifest.json` —
 * with the orientation's panel shape as the fallback when a bundle carries
 * none. Nothing here looks at the items: the frame is a property of the
 * dashboard, not of what happens to be placed on it.
 *
 * Pixel work stays in the WebView; this is the one place the aspect is parsed,
 * so the host and the edit overlay cannot disagree about it.
 */
object Frames {

    /** The Galaxy S26 Ultra's landscape panel, 19.5:9 (`docs/spec/devices.md`). */
    const val LANDSCAPE: Double = 19.5 / 9.0

    /** The same panel held upright, 9:19.5. */
    const val PORTRAIT: Double = 9.0 / 19.5

    /**
     * The fallback for a bundle that records no aspect: portrait is 9:19.5,
     * everything else (including `sensor`) is the reference landscape panel.
     */
    fun derive(orientation: String?): Double =
        if (orientation?.trim()?.lowercase() == "portrait") PORTRAIT else LANDSCAPE

    /**
     * `viewport.aspect` when it is a usable shape: a positive, finite number.
     * Anything else (missing, zero, a string, a malformed bundle) means the
     * caller falls back to [derive].
     */
    fun aspectOf(viewport: JsonElement?): Double? {
        val value = ((viewport as? JsonObject)?.get("aspect") as? JsonPrimitive)
            ?.contentOrNull
            ?.toDoubleOrNull()
        return value?.takeIf { it.isFinite() && it > 0.0 }
    }

    /** The recorded frame, else the orientation's fallback. */
    fun resolve(viewport: JsonElement?, orientation: String?): Double =
        aspectOf(viewport) ?: derive(orientation)
}
