package dev.gyattodash.app

import dev.gyattodash.decoder.OrientationLayouts
import kotlin.math.abs
import kotlin.math.max

/**
 * The per-dashboard **frame aspect** setting (issues #39, #58), beside
 * `fill`/`fit` on the dash-options surface.
 *
 * An entry carries a nullable override: `null` is "match Baseline" and lets
 * [dev.gyattodash.decoder.Frames] derive the frame from the bundle as ADR 0005
 * describes; a number replaces that derivation for this phone only. The value
 * is a width/height ratio, the same shape `viewport.aspect` carries.
 *
 * These are the surface's words and its input parsing, kept out of the
 * composable so they can be tested on the JVM.
 */
internal data class AspectPreset(val label: String, val aspect: Double)

/** The short preset list the setting offers, in the order it shows them. */
internal val ASPECT_PRESETS: List<AspectPreset> = listOf(
    AspectPreset("19.5:9", 19.5 / 9.0),
    AspectPreset("16:9", 16.0 / 9.0),
    AspectPreset("4:3", 4.0 / 3.0),
    AspectPreset("1:1", 1.0),
)

/**
 * Ratios worth naming when the surface prints one. The presets lead; the
 * portrait forms are here because a `portrait` entry's derived frame is
 * `9:19.5` and a custom value may be typed the other way round.
 */
private val NAMED_RATIOS: List<AspectPreset> = ASPECT_PRESETS + listOf(
    AspectPreset("9:19.5", 9.0 / 19.5),
    AspectPreset("9:16", 9.0 / 16.0),
    AspectPreset("3:4", 3.0 / 4.0),
)

/**
 * Two aspects are the same shape. A recorded value is rounded — the fixture's
 * `2.1667` is the reference panel's `19.5:9` — so a tenth of a percent counts,
 * while a real difference (a size or a preset apart) does not.
 */
internal fun sameAspect(a: Double, b: Double): Boolean =
    abs(a - b) <= 1e-3 * max(1.0, abs(b))

/** `16:9` when it is a shape with a name, `2.390:1` otherwise. */
internal fun ratioLabel(aspect: Double): String {
    if (!aspect.isFinite() || aspect <= 0.0) return "—"
    NAMED_RATIOS.firstOrNull { sameAspect(aspect, it.aspect) }?.let { return it.label }
    return "%.3f:1".format(aspect)
}

/**
 * The chip's label on the dash-options surface. The document layout defaults
 * to matching the Baseline; the alternate layout has no Baseline of its own,
 * so its default names the reciprocal ratio it resolves to.
 */
internal fun aspectSummary(
    override: Double?,
    baseline: Double,
    isDocumentLayout: Boolean = true,
): String = when {
    override != null -> "Aspect: ${ratioLabel(override)}"
    isDocumentLayout -> "Aspect: match"
    else -> "Default · ${ratioLabel(baseline)}"
}

/** The orientation layout's name, so Frame aspect says which layout it edits. */
internal fun orientationLayoutName(orientation: String): String =
    if (OrientationLayouts.normalizeOrientation(orientation) == OrientationLayouts.PORTRAIT) {
        "Portrait layout"
    } else {
        "Landscape layout"
    }

/** The More sheet's Frame aspect row title for the shown orientation layout. */
internal fun frameAspectRowTitle(orientation: String): String =
    "Frame aspect · ${orientationLayoutName(orientation)}"

/** The More sheet's Frame aspect supporting line for the shown orientation layout. */
internal fun frameAspectRowSupport(
    orientation: String,
    override: Double?,
    default: Double,
    isDocumentLayout: Boolean = true,
): String =
    "${orientationLayoutName(orientation)} · " +
        "${aspectSummary(override, default, isDocumentLayout)} · tap to change."

/** The Frame aspect dialog's default chip: Match Baseline for the document layout, else Default. */
internal fun frameAspectDefaultLabel(isDocumentLayout: Boolean, default: Double): String =
    if (isDocumentLayout) {
        "Match Baseline · ${ratioLabel(default)}"
    } else {
        "Default · ${ratioLabel(default)}"
    }

/** The Frame aspect dialog's title for the shown orientation layout. */
internal fun frameAspectDialogTitle(orientation: String): String =
    "Frame aspect — ${orientationLayoutName(orientation)}"

/**
 * The custom field's input as a width/height ratio: `21:9`, `16/9` or a plain
 * `2.35`. Anything else — a zero or negative side, an empty field, more than
 * one separator — is null, and the surface refuses it rather than guessing.
 */
internal fun parseAspect(text: String): Double? {
    val clean = text.trim()
    if (clean.isEmpty()) return null
    val parts = clean.split(':', '/')
    val value = when (parts.size) {
        1 -> clean.toDoubleOrNull()
        2 -> {
            val width = parts[0].trim().toDoubleOrNull() ?: return null
            val height = parts[1].trim().toDoubleOrNull() ?: return null
            if (width > 0.0 && height > 0.0) width / height else null
        }
        else -> null
    } ?: return null
    return value.takeIf { it.isFinite() && it > 0.0 }
}
