package dev.gyattodash.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** The lowest cap the settings offer; below it a dash reads as frozen. */
internal const val FRAME_RATE_MIN = 24

/** The named slider stops below the display ceiling. */
private val FRAME_RATE_BASE_STOPS = listOf(24, 30, 50, 60, 90, 120)

/**
 * The top of the frame-rate slider: the display's own refresh rate, which is
 * also the default. A display that reports something implausible (zero, a
 * ridiculous lab setting) falls back to the floor rather than a dead slider.
 */
internal fun frameRateCeiling(refreshHz: Float): Int =
    if (refreshHz.isFinite() && refreshHz >= FRAME_RATE_MIN) refreshHz.roundToInt() else FRAME_RATE_MIN

/**
 * The slider's snap stops for a display ceiling: 24, 30, 50, 60, 90, 120 and
 * the ceiling itself (MAX), dropping stops above the ceiling and collapsing
 * duplicates (60 Hz ends on 60, 120 Hz on 120, 144 Hz on 144).
 */
internal fun frameRateStops(maxFps: Int): List<Int> {
    val ceiling = maxFps.coerceAtLeast(FRAME_RATE_MIN)
    return (FRAME_RATE_BASE_STOPS + ceiling)
        .filter { it in FRAME_RATE_MIN..ceiling }
        .distinct()
        .sorted()
}

/** The stop nearest [value]; an exact tie resolves to the lower stop. */
internal fun snapFrameRate(value: Float, maxFps: Int): Int {
    val stops = frameRateStops(maxFps)
    if (value.isNaN()) return stops.first()
    if (value == Float.POSITIVE_INFINITY) return stops.last()
    if (value == Float.NEGATIVE_INFINITY) return stops.first()
    var best = stops.first()
    var bestDistance = abs(value - best)
    for (stop in stops.drop(1)) {
        val distance = abs(value - stop)
        if (distance < bestDistance) {
            best = stop
            bestDistance = distance
        }
    }
    return best
}

/**
 * The setting written for an in-range fps: the display ceiling is MAX and is
 * stored as null so it keeps following the display's own rate.
 */
internal fun frameRateSettingFor(fps: Int, maxFps: Int): Int? {
    val ceiling = maxFps.coerceAtLeast(FRAME_RATE_MIN)
    val clamped = fps.coerceIn(FRAME_RATE_MIN, ceiling)
    return if (clamped >= ceiling) null else clamped
}

/**
 * The whole fps currently shown by the thumb and box for a stored setting.
 * A manually entered non-stop value (e.g. 75) keeps its actual position.
 */
internal fun frameRateDisplayed(current: Int?, maxFps: Int): Int {
    val ceiling = maxFps.coerceAtLeast(FRAME_RATE_MIN)
    return current?.coerceIn(FRAME_RATE_MIN, ceiling) ?: ceiling
}

/** Outcome of committing the editable frame-rate box. */
internal sealed interface FrameRateCommit {
    /** A valid whole number in range; [setting] is null for MAX. */
    data class Save(val setting: Int?) : FrameRateCommit

    /** Blank, non-numeric or out of range: keep the current value. */
    data object Revert : FrameRateCommit
}

/**
 * Validates the frame-rate box text: any whole number from [FRAME_RATE_MIN]
 * through [maxFps] is accepted (not only the slider stops), and the ceiling
 * maps to MAX (null).
 */
internal fun commitFrameRateText(text: String, maxFps: Int): FrameRateCommit {
    val ceiling = maxFps.coerceAtLeast(FRAME_RATE_MIN)
    val trimmed = text.trim()
    if (trimmed.isEmpty() || trimmed.any { it !in '0'..'9' }) return FrameRateCommit.Revert
    val fps = trimmed.toIntOrNull() ?: return FrameRateCommit.Revert
    if (fps < FRAME_RATE_MIN || fps > ceiling) return FrameRateCommit.Revert
    return FrameRateCommit.Save(frameRateSettingFor(fps, ceiling))
}
