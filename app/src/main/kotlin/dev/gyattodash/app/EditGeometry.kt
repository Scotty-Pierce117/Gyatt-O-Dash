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

/**
 * How a resize gesture moves a selected instance's sides (issues #39, #58).
 *
 * The mode belongs to one interaction and is never persisted: every fresh
 * selection starts [Locked], a long press on a corner handle advances one step
 * through [next], and deselecting or selecting another instance re-asserts the
 * default.
 */
enum class AspectMode {
    /** One factor for both sides: the gesture-start w/h ratio is preserved. */
    Locked,

    /** Both sides follow the finger independently — the free-form resize. */
    Free,

    /** Horizontal only: the dragged corner moves left/right, edges vertical. */
    Width,

    /** Vertical only: the dragged corner moves up/down, edges horizontal. */
    Height,
    ;

    /** The next mode one long press selects; the cycle loops. */
    val next: AspectMode
        get() = when (this) {
            Locked -> Free
            Free -> Width
            Width -> Height
            Height -> Locked
        }

    /** The word the overlay's readout shows. */
    val label: String
        get() = when (this) {
            Locked -> "locked"
            Free -> "free"
            Width -> "width"
            Height -> "height"
        }

    /** The readout line the edit overlay carries: "aspect: locked". */
    val readout: String get() = "aspect: $label"
}

/**
 * The mode as one edit interaction holds it.
 *
 * [key] is the instance the mode belongs to — the overlay's `page::gauge` key.
 * Selecting the same instance again keeps the mode (a recomposition is not a
 * new interaction); anything else, including a deselect, starts [Locked] over.
 */
data class AspectModeState(
    val key: String? = null,
    val mode: AspectMode = AspectMode.Locked,
) {
    /** Follows the selection; a fresh selection re-asserts the default. */
    fun select(key: String?): AspectModeState =
        if (key == this.key) this else AspectModeState(key, AspectMode.Locked)

    /** One step of the long-press cycle. */
    fun cycle(): AspectModeState = copy(mode = mode.next)
}

/**
 * One of the six 9-point placements a selected instance takes inside the page
 * frame (issues #40, #61): the three horizontal ones place it across the frame,
 * the three vertical ones down it.
 */
enum class AlignCommand(val label: String) {
    Left("Left"),
    Center("Center"),
    Right("Right"),
    Top("Top"),
    Middle("Middle"),
    Bottom("Bottom"),
    ;

    /** Whether the command places the rect across the frame or down it. */
    val horizontal: Boolean
        get() = this == Left || this == Center || this == Right
}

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
    fun normalize(rect: LayoutRect): LayoutRect = clamp(
        LayoutRect(
            snapToGrid(rect.x),
            snapToGrid(rect.y),
            snapToGrid(rect.w),
            snapToGrid(rect.h),
        ),
    )

    /**
     * A rect clamped onto the page without touching the 1% grid.
     *
     * The aspect-shaped gestures ([resize], [scaleBy]) snap the axis they
     * moved and derive the other one from the ratio they protect; re-snapping
     * that derived side when the edit is stored would let a gauge's shape
     * drift a little with every resize, so a shaped gesture is kept as
     * measured. [normalize] stays the rule for [AspectMode.Free].
     */
    fun clamp(rect: LayoutRect): LayoutRect {
        val w = rect.w.coerceIn(MIN_SIDE, 1.0)
        val h = rect.h.coerceIn(MIN_SIDE, 1.0)
        val x = rect.x.coerceIn(0.0, (1.0 - w).coerceAtLeast(0.0))
        val y = rect.y.coerceIn(0.0, (1.0 - h).coerceAtLeast(0.0))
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
        val clampedX = x.coerceIn(0.0, originCap(start.w))
        if (abs(clampedX - x) > EPSILON) vertical = null
        val clampedY = y.coerceIn(0.0, originCap(start.h))
        if (abs(clampedY - y) > EPSILON) horizontal = null

        return SnapResult(
            rect = LayoutRect(clean(clampedX), clean(clampedY), start.w, start.h),
            guides = Guides(vertical?.let(::clean), horizontal?.let(::clean)),
        )
    }

    /**
     * One 9-point alignment inside the page frame (issues #40, #61).
     *
     * The sides are kept exactly as authored; only the axis the command names
     * moves. `Left` puts the left edge on the frame's (`x = 0`), `Center`
     * centres the rect, `Right` puts its right edge on `1.0`, and the vertical
     * three are the same on `y`. A rect may be wider or taller than the frame —
     * ADR 0005 clips it — so the offset those compute can be negative;
     * [originCap] floors the origin at 0 rather than throwing, exactly as
     * [move] does. The offset lands on the 1% grid; the sides are un-snapped,
     * because an alignment never resizes a gauge.
     */
    fun align(rect: LayoutRect, command: AlignCommand): LayoutRect {
        val x = if (command.horizontal) {
            when (command) {
                AlignCommand.Left -> 0.0
                AlignCommand.Center -> (1.0 - rect.w) / 2.0
                else -> 1.0 - rect.w
            }
        } else {
            rect.x
        }
        val y = if (command.horizontal) {
            rect.y
        } else {
            when (command) {
                AlignCommand.Top -> 0.0
                AlignCommand.Middle -> (1.0 - rect.h) / 2.0
                else -> 1.0 - rect.h
            }
        }
        return LayoutRect(
            clean(snapToGrid(x).coerceIn(0.0, originCap(rect.w))),
            clean(snapToGrid(y).coerceIn(0.0, originCap(rect.h))),
            clean(rect.w),
            clean(rect.h),
        )
    }

    /**
     * Drags one corner under [mode]. The opposite corner is fixed; the sides
     * keep at least [MIN_SIDE] and the rect stays on the page.
     *
     * [AspectMode.Free] is the free-form resize and the only mode that sends
     * both sides after the finger. [AspectMode.Width] and [AspectMode.Height]
     * move one axis and leave the other exactly as it was; [AspectMode.Locked]
     * scales both sides by one factor, so the w/h ratio at gesture start
     * survives. The finger's dominant axis leads and the 1% grid snaps it; a
     * locked gesture's other side follows the ratio and is therefore not on
     * the grid — [clamp] is what stores it.
     */
    fun resize(
        start: LayoutRect,
        corner: Corner,
        dx: Double,
        dy: Double,
        mode: AspectMode = AspectMode.Free,
    ): LayoutRect = when (mode) {
        AspectMode.Free -> freeResize(start, corner, dx, dy)
        AspectMode.Width -> axisResize(start, corner, dx, horizontal = true)
        AspectMode.Height -> axisResize(start, corner, dy, horizontal = false)
        AspectMode.Locked -> lockedResize(start, corner, dx, dy)
    }

    /**
     * Pinch scaling keeps the centre; only the page edges and 2% floor limit
     * it. [mode] shapes it as [resize] does: [AspectMode.Width] scales the
     * width only, [AspectMode.Height] the height only, and [AspectMode.Locked]
     * scales both by one factor so the ratio survives — which is what a pinch
     * already looks like in [AspectMode.Free].
     */
    fun scaleBy(
        start: LayoutRect,
        factor: Double,
        mode: AspectMode = AspectMode.Free,
    ): LayoutRect {
        val f = if (factor.isFinite()) factor.coerceAtLeast(0.0) else 1.0
        return when (mode) {
            AspectMode.Free -> freeScale(start, f)
            AspectMode.Width -> axisScale(start, f, horizontal = true)
            AspectMode.Height -> axisScale(start, f, horizontal = false)
            AspectMode.Locked -> lockedScale(start, f)
        }
    }

    /** Both sides follow the finger; the grid snaps and the page clamps. */
    private fun freeResize(
        start: LayoutRect,
        corner: Corner,
        dx: Double,
        dy: Double,
    ): LayoutRect {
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

    /**
     * One axis only: the edges this corner owns on that axis move, grid-snapped
     * and page-clamped; the other axis is the start's, untouched.
     */
    private fun axisResize(
        start: LayoutRect,
        corner: Corner,
        delta: Double,
        horizontal: Boolean,
    ): LayoutRect = if (horizontal) {
        if (corner == Corner.TopLeft || corner == Corner.BottomLeft) {
            val left = leftEdge(start.x + delta, start.right)
            LayoutRect(clean(left), start.y, clean(start.right - left), start.h)
        } else {
            val right = rightEdge(start.right + delta, start.x)
            LayoutRect(start.x, start.y, clean(right - start.x), start.h)
        }
    } else {
        if (corner == Corner.TopLeft || corner == Corner.TopRight) {
            val top = topEdge(start.y + delta, start.bottom)
            LayoutRect(start.x, clean(top), start.w, clean(start.bottom - top))
        } else {
            val bottom = bottomEdge(start.bottom + delta, start.y)
            LayoutRect(start.x, start.y, start.w, clean(bottom - start.y))
        }
    }

    /**
     * Uniform scaling about the opposite corner: the finger's dominant axis is
     * snapped and the other side follows the start ratio. Growth stops at the
     * page edge the gesture heads for, shrinkage at [MIN_SIDE].
     */
    private fun lockedResize(
        start: LayoutRect,
        corner: Corner,
        dx: Double,
        dy: Double,
    ): LayoutRect {
        if (start.w <= 0.0 || start.h <= 0.0) return normalize(start)
        val left = corner == Corner.TopLeft || corner == Corner.BottomLeft
        val top = corner == Corner.TopLeft || corner == Corner.TopRight

        // The free-form candidate says which way the finger went; the locked
        // rect follows that axis and derives the other one from the ratio.
        val candidate = freeResize(start, corner, dx, dy)
        val horizontal = abs(candidate.w / start.w - 1.0) >= abs(candidate.h / start.h - 1.0)
        val scale = if (horizontal) {
            snapToGrid(candidate.w) / start.w
        } else {
            snapToGrid(candidate.h) / start.h
        }

        val spanX = if (left) start.right else 1.0 - start.x
        val spanY = if (top) start.bottom else 1.0 - start.y
        val floor = maxOf(MIN_SIDE / start.w, MIN_SIDE / start.h)
        val ceiling = minOf(spanX / start.w, spanY / start.h)
        // A start rect already past the page edge has nowhere to grow; it keeps
        // the finger's decision (floored) rather than collapsing under it.
        val shaped = if (ceiling > floor) scale.coerceIn(floor, ceiling) else scale.coerceAtLeast(floor)

        val w = start.w * shaped
        val h = start.h * shaped
        val x = if (left) start.right - w else start.x
        val y = if (top) start.bottom - h else start.y
        return LayoutRect(
            clean(x.coerceIn(0.0, (1.0 - w).coerceAtLeast(0.0))),
            clean(y.coerceIn(0.0, (1.0 - h).coerceAtLeast(0.0))),
            clean(w),
            clean(h),
        )
    }

    /** Both sides scale by one factor; only the page and the floor limit it. */
    private fun freeScale(start: LayoutRect, f: Double): LayoutRect {
        val w = (start.w * f).coerceIn(MIN_SIDE, 1.0)
        val h = (start.h * f).coerceIn(MIN_SIDE, 1.0)
        val x = (start.centerX - w / 2).coerceIn(0.0, 1.0 - w)
        val y = (start.centerY - h / 2).coerceIn(0.0, 1.0 - h)
        return normalize(LayoutRect(x, y, w, h))
    }

    /** One axis scales; the other keeps the start's side and origin. */
    private fun axisScale(start: LayoutRect, f: Double, horizontal: Boolean): LayoutRect =
        if (horizontal) {
            val w = snapToGrid(start.w * f).coerceIn(MIN_SIDE, 1.0)
            val x = (start.centerX - w / 2).coerceIn(0.0, (1.0 - w).coerceAtLeast(0.0))
            LayoutRect(clean(x), start.y, clean(w), start.h)
        } else {
            val h = snapToGrid(start.h * f).coerceIn(MIN_SIDE, 1.0)
            val y = (start.centerY - h / 2).coerceIn(0.0, (1.0 - h).coerceAtLeast(0.0))
            LayoutRect(start.x, clean(y), start.w, clean(h))
        }

    /**
     * One factor for both sides, so a locked pinch cannot distort the gauge at
     * the page edge the way two independent clamps would.
     */
    private fun lockedScale(start: LayoutRect, f: Double): LayoutRect {
        if (start.w <= 0.0 || start.h <= 0.0) return normalize(start)
        val floor = maxOf(MIN_SIDE / start.w, MIN_SIDE / start.h)
        val ceiling = minOf(1.0 / start.w, 1.0 / start.h)
        val scale = if (ceiling > floor) {
            (snapToGrid(start.w * f) / start.w).coerceIn(floor, ceiling)
        } else {
            floor
        }
        val w = start.w * scale
        val h = start.h * scale
        val x = (start.centerX - w / 2).coerceIn(0.0, (1.0 - w).coerceAtLeast(0.0))
        val y = (start.centerY - h / 2).coerceIn(0.0, (1.0 - h).coerceAtLeast(0.0))
        return LayoutRect(clean(x), clean(y), clean(w), clean(h))
    }

    /** A grid-snapped left edge, on the page and clear of [anchor]. */
    private fun leftEdge(value: Double, anchor: Double): Double {
        val cap = anchor - MIN_SIDE
        return if (cap >= 0.0) snapToGrid(value).coerceIn(0.0, cap) else 0.0
    }

    /** A grid-snapped right edge, on the page and clear of [anchor]. */
    private fun rightEdge(value: Double, anchor: Double): Double {
        val floor = anchor + MIN_SIDE
        return if (floor <= 1.0) snapToGrid(value).coerceIn(floor, 1.0) else 1.0
    }

    /** A grid-snapped top edge, on the page and clear of [anchor]. */
    private fun topEdge(value: Double, anchor: Double): Double {
        val cap = anchor - MIN_SIDE
        return if (cap >= 0.0) snapToGrid(value).coerceIn(0.0, cap) else 0.0
    }

    /** A grid-snapped bottom edge, on the page and clear of [anchor]. */
    private fun bottomEdge(value: Double, anchor: Double): Double {
        val floor = anchor + MIN_SIDE
        return if (floor <= 1.0) snapToGrid(value).coerceIn(floor, 1.0) else 1.0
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

    /**
     * The furthest a rect's origin may sit on the page, given one of its sides.
     *
     * A rect wider (or taller) than the page is legitimate — ADR 0005 clips it
     * at the frame — so a negative origin is not: the cap floors at 0, which is
     * what kept the first drag of such a rect from throwing
     * (`coerceIn(0.0, negative)` is an exception, not a clamp).
     */
    private fun originCap(side: Double): Double = (1.0 - side).coerceAtLeast(0.0)

    private fun clean(value: Double): Double {
        if (value == 0.0) return 0.0
        return round(value * 1_000_000.0) / 1_000_000.0
    }
}
