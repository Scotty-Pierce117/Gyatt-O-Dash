package dev.gyattodash.app

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.round

/**
 * A rectangle placed on a page, normalized to `0..1`. The same shape is what
 * the dash document's instance stores, so persistence cannot invent a
 * different rect.
 */
@Serializable
data class LayoutRect(
    val x: Double,
    val y: Double,
    val w: Double,
    val h: Double,
) {
    val centerX: Double get() = x + w / 2
    val centerY: Double get() = y + h / 2
    val right: Double get() = x + w
    val bottom: Double get() = y + h
}

/** The four grab targets; the opposite corner stays put while scaling. */
enum class Corner { TopLeft, TopRight, BottomLeft, BottomRight }

/** Full-canvas lines shown while a drag is snapped to a neighbour. */
data class Guides(
    val vertical: Double? = null,
    val horizontal: Double? = null,
)

data class SnapResult(val rect: LayoutRect, val guides: Guides = Guides())

/**
 * Every decision an edit gesture makes, kept out of the WebView and the
 * composables so it can be tested on the JVM like [LinkSupervisor]'s.
 *
 * Coordinates are page units. A caller converts a pixel displacement with the
 * instance's own screen size, so the same rules work under fill and fit.
 */
object EditGeometry {

    /** The 1% placement grid the store guarantees. */
    const val GRID = 0.01

    /** No side may be made smaller than 2% of the page. */
    const val MIN_SIDE = 0.02

    /** A neighbour line pulls within 2% of the page. */
    const val SNAP_THRESHOLD = 0.02

    /**
     * A pixel displacement as page units, through the **page frame's**
     * on-screen mapping: one page unit is `frame.w` of the surface width (or
     * `frame.h` of its height). The host maps the fixed frame with exactly
     * this rect, so a `fit` dashboard drags correctly inside its letterbox.
     */
    fun pageDelta(
        frame: LayoutRect,
        pixels: Float,
        surfaceSize: Float,
        horizontal: Boolean,
    ): Double {
        val span = if (horizontal) frame.w else frame.h
        if (!span.isFinite() || span <= 0.0) return 0.0
        if (!surfaceSize.isFinite() || surfaceSize <= 0f) return 0.0
        return pixels / (span * surfaceSize)
    }

    fun snapToGrid(value: Double): Double {
        if (!value.isFinite()) return 0.0
        val snapped = round(value / GRID) * GRID
        return clean(snapped)
    }

    /** Snaps a rect to the grid and clamps it fully onto the page. */
    fun normalize(rect: LayoutRect): LayoutRect {
        val w = snapToGrid(rect.w).coerceIn(MIN_SIDE, 1.0)
        val h = snapToGrid(rect.h).coerceIn(MIN_SIDE, 1.0)
        val x = snapToGrid(rect.x).coerceIn(0.0, 1.0 - w)
        val y = snapToGrid(rect.y).coerceIn(0.0, 1.0 - h)
        return LayoutRect(clean(x), clean(y), clean(w), clean(h))
    }

    /**
     * Moves a rect by a page-normalized delta.
     *
     * The 1% grid is the base; a neighbour edge or centre within
     * [SNAP_THRESHOLD] wins, and the line it aligned to is returned so the
     * canvas can draw it. A clamp to the page drops a guide that would lie.
     */
    fun move(
        start: LayoutRect,
        dx: Double,
        dy: Double,
        neighbours: List<LayoutRect> = emptyList(),
        threshold: Double = SNAP_THRESHOLD,
    ): SnapResult {
        var x = snapToGrid(start.x + dx)
        var y = snapToGrid(start.y + dy)
        var vertical: Double? = null
        var horizontal: Double? = null

        val verticalLines = neighbours.flatMap { listOf(it.x, it.centerX, it.right) }
        bestAlign(x, start.w, verticalLines, threshold)?.let { (delta, line) ->
            x += delta
            vertical = line
        }
        val horizontalLines = neighbours.flatMap { listOf(it.y, it.centerY, it.bottom) }
        bestAlign(y, start.h, horizontalLines, threshold)?.let { (delta, line) ->
            y += delta
            horizontal = line
        }

        // A rect wider (or taller) than the page is legitimate (ADR 0005 clips
        // it at the frame), so the lower bound is 0, not a negative value.
        val clampedX = x.coerceIn(0.0, (1.0 - start.w).coerceAtLeast(0.0))
        if (abs(clampedX - x) > EPSILON) vertical = null
        val clampedY = y.coerceIn(0.0, (1.0 - start.h).coerceAtLeast(0.0))
        if (abs(clampedY - y) > EPSILON) horizontal = null

        return SnapResult(
            rect = LayoutRect(clean(clampedX), clean(clampedY), start.w, start.h),
            guides = Guides(vertical?.let(::clean), horizontal?.let(::clean)),
        )
    }

    /**
     * Drags one corner. The opposite corner is fixed; both sides keep at least
     * [MIN_SIDE] and the rect stays on the page. The result is grid-snapped so
     * a committed edit is exactly what the store will keep.
     */
    fun resize(start: LayoutRect, corner: Corner, dx: Double, dy: Double): LayoutRect {
        var left = start.x
        var top = start.y
        var right = start.right
        var bottom = start.bottom

        when (corner) {
            Corner.TopLeft -> {
                left += dx
                top += dy
            }
            Corner.TopRight -> {
                right += dx
                top += dy
            }
            Corner.BottomLeft -> {
                left += dx
                bottom += dy
            }
            Corner.BottomRight -> {
                right += dx
                bottom += dy
            }
        }

        // Clamp the moving edge to the page, then repair a collapsed side by
        // moving that same edge back — the anchor never moves.
        left = left.coerceAtLeast(0.0)
        top = top.coerceAtLeast(0.0)
        right = right.coerceAtMost(1.0)
        bottom = bottom.coerceAtMost(1.0)

        if (right - left < MIN_SIDE) {
            if (corner == Corner.TopLeft || corner == Corner.BottomLeft) {
                left = right - MIN_SIDE
            } else {
                right = left + MIN_SIDE
            }
        }
        if (bottom - top < MIN_SIDE) {
            if (corner == Corner.TopLeft || corner == Corner.TopRight) {
                top = bottom - MIN_SIDE
            } else {
                bottom = top + MIN_SIDE
            }
        }

        left = left.coerceIn(0.0, 1.0 - MIN_SIDE)
        top = top.coerceIn(0.0, 1.0 - MIN_SIDE)
        right = right.coerceIn(left + MIN_SIDE, 1.0)
        bottom = bottom.coerceIn(top + MIN_SIDE, 1.0)

        return normalize(LayoutRect(left, top, right - left, bottom - top))
    }

    /** Pinch scaling keeps the centre; only the page edges and 2% floor limit it. */
    fun scaleBy(start: LayoutRect, factor: Double): LayoutRect {
        val f = if (factor.isFinite()) factor.coerceAtLeast(0.0) else 1.0
        val w = (start.w * f).coerceIn(MIN_SIDE, 1.0)
        val h = (start.h * f).coerceIn(MIN_SIDE, 1.0)
        val x = (start.centerX - w / 2).coerceIn(0.0, 1.0 - w)
        val y = (start.centerY - h / 2).coerceIn(0.0, 1.0 - h)
        return normalize(LayoutRect(x, y, w, h))
    }

    /** The closest (delta, line) that makes one of our edges/centre meet a line. */
    private fun bestAlign(
        position: Double,
        size: Double,
        lines: List<Double>,
        threshold: Double,
    ): Pair<Double, Double>? {
        var best: Pair<Double, Double>? = null
        for (line in lines) {
            for (offset in doubleArrayOf(0.0, size / 2, size)) {
                val delta = line - (position + offset)
                if (best == null || abs(delta) < abs(best.first)) best = delta to line
            }
        }
        return best?.takeIf { abs(it.first) <= threshold + EPSILON }
    }

    private const val EPSILON = 1e-9

    private fun clean(value: Double): Double {
        if (value == 0.0) return 0.0
        return round(value * 1_000_000.0) / 1_000_000.0
    }
}
