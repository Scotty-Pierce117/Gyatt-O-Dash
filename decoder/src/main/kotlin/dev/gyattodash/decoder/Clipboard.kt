package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.round

/**
 * One copied placement for the edit-session clipboard: the document-layout
 * instance JSON as it was at copy time, the gauge document snapshot it
 * referenced, and the source's alternate-layout rect at copy time ([alternateRect]
 * is null while the alternate layout is unedited). The clipboard itself lives
 * only in the edit surface (never persisted); each Paste mints a fresh gauge
 * document from [gauge] and uses the snapshotted rects rather than reading the
 * source later.
 */
data class ClipboardEntry(
    val pageId: String,
    val gaugeRef: String,
    val instance: JsonObject,
    val gauge: JsonObject,
    val alternateRect: JsonObject? = null,
)

/** Pure naming and placement rules shared by Duplicate and Paste. */
object InstanceCopies {

    /** The step a copy lands away from its source, in page-frame units. */
    const val OFFSET = 0.03

    private const val GRID = 0.01
    private const val MIN_SIDE = 0.02

    /**
     * `<name> copy`, `<name> copy 2`, ... avoiding names already in the
     * dashboard (compared case-insensitively) and staying inside the gauge
     * name cap.
     */
    fun copyName(documentName: String?, taken: Set<String>): String {
        val base = documentName?.trim()?.takeIf { it.isNotEmpty() } ?: "Gauge"
        val lowered = HashMap<String, String>()
        for (name in taken) lowered[name.trim().lowercase()] = name
        var n = 1
        while (true) {
            val suffix = if (n == 1) " copy" else " copy $n"
            val room = (GaugeFiles.MAX_NAME_LENGTH - suffix.length).coerceAtLeast(1)
            val head = base.take(room).trimEnd().ifEmpty { "Gauge".take(room) }
            val candidate = head + suffix
            if (candidate.trim().lowercase() !in lowered) return candidate
            n++
        }
    }

    /**
     * A copy's rect: the same size, offset by [OFFSET] on each axis, snapped
     * to the 1% grid and clamped so the whole rect stays inside `0..1`.
     */
    fun offsetLayout(rect: JsonObject, dx: Double = OFFSET, dy: Double = OFFSET): JsonObject {
        val sourceW = number(rect["w"]) ?: 0.24
        val sourceH = number(rect["h"]) ?: 0.24
        val w = snapSize(sourceW)
        val h = snapSize(sourceH)
        val sourceX = number(rect["x"]) ?: 0.0
        val sourceY = number(rect["y"]) ?: 0.0
        val maxX = (1.0 - w).coerceAtLeast(0.0)
        val maxY = (1.0 - h).coerceAtLeast(0.0)
        val x = snap(sourceX + dx).coerceIn(0.0, maxX)
        val y = snap(sourceY + dy).coerceIn(0.0, maxY)
        return OrientationLayouts.rectJson(clean(x), clean(y), clean(w), clean(h))
    }

    private fun snapSize(value: Double): Double {
        if (!value.isFinite()) return MIN_SIDE
        val clamped = value.coerceIn(MIN_SIDE, 1.0)
        val snapped = snap(clamped)
        return if (snapped < MIN_SIDE) MIN_SIDE else snapped.coerceAtMost(1.0)
    }

    private fun snap(value: Double): Double {
        if (!value.isFinite()) return 0.0
        return round(value / GRID) * GRID
    }

    private fun clean(value: Double): Double =
        if (value == 0.0) 0.0 else round(value * 1_000_000_000.0) / 1_000_000_000.0

    private fun number(element: kotlinx.serialization.json.JsonElement?): Double? =
        (element as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }
}
