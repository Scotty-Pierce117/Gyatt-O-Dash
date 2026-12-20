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

/**
 * A [LayoutRect] expressed as frame percentages (0..100) for the Transform
 * page's numeric inputs.
 */
data class PercentRect(
    val x: Double,
    val y: Double,
    val w: Double,
    val h: Double,
)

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

/**
 * One multi-select alignment command: the first-held gauge is the anchor, and
 * each other selected gauge moves to match it. The axis names follow the
 * anchor's edges and centre lines:
 *
 * - [Left]/[Right] match left/right edges (x moves).
 * - [CenterVertically] shares the anchor's vertical axis (x centres move).
 * - [Top]/[Bottom] match top/bottom edges (y moves).
 * - [CenterHorizontally] shares the anchor's horizontal axis (y centres move).
 */
enum class AnchorAlignCommand {
    Left,
    Right,
    CenterVertically,
    Top,
    Bottom,
    CenterHorizontally,
}

/** Which side(s) a multi-select match takes from the anchor gauge. */
enum class MatchSize {
    Width,
    Height,
    Size,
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
     * With [snap] false neither the grid nor the neighbours pull, so the raw
     * position is kept (cleaned to the stored precision) and no guide is
     * returned; the page clamp still applies.
     */
    fun move(
        start: LayoutRect,
        dx: Double,
        dy: Double,
        neighbours: List<LayoutRect> = emptyList(),
        threshold: Double = SNAP_THRESHOLD,
        snap: Boolean = true,
    ): SnapResult {
        val movedX = start.x + dx
        val movedY = start.y + dy
        // A non-finite drag delta means no movement in either snap mode,
        // rather than teleporting a snapped rect to the frame origin.
        val baseX = if (movedX.isFinite()) movedX else start.x
        val baseY = if (movedY.isFinite()) movedY else start.y
        var x = if (snap) snapToGrid(baseX) else rawPosition(start.x, dx)
        var y = if (snap) snapToGrid(baseY) else rawPosition(start.y, dy)
        var vertical: Double? = null
        var horizontal: Double? = null

        if (snap) {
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
     * Multi-select alignment against the anchor gauge (issue #128).
     *
     * The target's width and height are never changed. The command's axis is
     * computed from the anchor's matching edge or centre exactly — no grid
     * snap — so an off-grid anchor (a locked-aspect side or Snap off, for
     * example) shares its edge or centre line precisely; a grid-aligned anchor
     * naturally stays on the grid. The computed position is clamped so the
     * whole rect stays on the page, with containment as precedence at a frame
     * edge. The other axis is left exactly as the target had it and is only
     * clamped onto the page if it was already out of bounds.
     */
    fun alignToAnchor(
        anchor: LayoutRect,
        rect: LayoutRect,
        command: AnchorAlignCommand,
    ): LayoutRect {
        val x = when (command) {
            AnchorAlignCommand.Left -> anchor.x
            AnchorAlignCommand.Right -> anchor.right - rect.w
            AnchorAlignCommand.CenterVertically -> anchor.centerX - rect.w / 2.0
            AnchorAlignCommand.Top,
            AnchorAlignCommand.Bottom,
            AnchorAlignCommand.CenterHorizontally,
            -> rect.x
        }
        val y = when (command) {
            AnchorAlignCommand.Top -> anchor.y
            AnchorAlignCommand.Bottom -> anchor.bottom - rect.h
            AnchorAlignCommand.CenterHorizontally -> anchor.centerY - rect.h / 2.0
            AnchorAlignCommand.Left,
            AnchorAlignCommand.Right,
            AnchorAlignCommand.CenterVertically,
            -> rect.y
        }
        return LayoutRect(
            clean(x.coerceIn(0.0, originCap(rect.w))),
            clean(y.coerceIn(0.0, originCap(rect.h))),
            clean(rect.w),
            clean(rect.h),
        )
    }

    /**
     * Multi-select match size (issue #128): the other selected gauges take the
     * anchor's width, height or both (issue: "size" = both sides).
     *
     * The copied dimension(s) are exact — an anchor shaped by a locked resize
     * keeps its off-grid side instead of being rounded to the 1% grid, since
     * that would not be a match. The target keeps its origin when the resized
     * rect fits and is shifted inward just enough to stay on the page when it
     * would overflow. The anchor itself is never modified.
     */
    fun matchSize(anchor: LayoutRect, rect: LayoutRect, match: MatchSize): LayoutRect {
        val w = when (match) {
            MatchSize.Width, MatchSize.Size -> anchor.w
            MatchSize.Height -> rect.w
        }
        val h = when (match) {
            MatchSize.Height, MatchSize.Size -> anchor.h
            MatchSize.Width -> rect.h
        }
        return LayoutRect(
            clean(rect.x.coerceIn(0.0, originCap(w))),
            clean(rect.y.coerceIn(0.0, originCap(h))),
            clean(w),
            clean(h),
        )
    }

    /**
     * Multi-select distribute (issue #128): spaces the selected gauges evenly
     * along the chosen axis with equal gaps between the outermost two, which
     * stay fixed.
     *
     * The list is returned in its input order and length. Spatially the gauges
     * are sorted by centre along the axis (x centres when [horizontal], y
     * centres otherwise), ties broken by input index, so the first and last in
     * that sorted order are the fixed outer pair. The free span between the
     * first's trailing edge and the last's leading edge, minus the interior
     * sizes, is split into `n - 1` equal gaps; overlapping gauges can therefore
     * produce a negative gap and share the overlap evenly. Each interior
     * gauge's new coordinate is snapped to the 1% grid (positions, not widths,
     * so the snapped positions do not accumulate error), then clamped to the
     * page; the other axis, every width/height and both outer gauges are left
     * exactly as authored. Lists shorter than three gauges are returned
     * unchanged.
     */
    fun distribute(selected: List<LayoutRect>, horizontal: Boolean): List<LayoutRect> {
        if (selected.size < 3) return selected
        val order = selected.indices.sortedWith(
            compareBy<Int> {
                if (horizontal) selected[it].centerX else selected[it].centerY
            }.thenBy { it },
        )
        val first = selected[order.first()]
        val last = selected[order.last()]
        val firstEdge = if (horizontal) first.right else first.bottom
        val lastStart = if (horizontal) last.x else last.y
        val interior = order.subList(1, order.size - 1)
        var interiorSpan = 0.0
        for (index in interior) {
            interiorSpan += if (horizontal) selected[index].w else selected[index].h
        }
        val gap = (lastStart - firstEdge - interiorSpan) / (selected.size - 1).toDouble()
        val result = selected.toMutableList()
        var cursor = firstEdge
        for (index in interior) {
            val rect = selected[index]
            val size = if (horizontal) rect.w else rect.h
            val position = snapToGrid(cursor + gap)
            cursor += gap + size
            result[index] = if (horizontal) {
                val x = clean(position.coerceIn(0.0, originCap(rect.w)))
                LayoutRect(x, rect.y, rect.w, rect.h)
            } else {
                val y = clean(position.coerceIn(0.0, originCap(rect.h)))
                LayoutRect(rect.x, y, rect.w, rect.h)
            }
        }
        return result
    }

    /**
     * The Transform page's read model: the stored rect as frame percentages
     * (0..100), cleaned to the six decimals the store uses.
     */
    fun toPercent(rect: LayoutRect): PercentRect = PercentRect(
        x = clean(rect.x * 100.0),
        y = clean(rect.y * 100.0),
        w = clean(rect.w * 100.0),
        h = clean(rect.h * 100.0),
    )

    /**
     * The Transform page's numeric entry (issue #131): converts frame-percent
     * fields to the stored `0..1` rect, validates/clamps it onto the page.
     *
     * A `null` field keeps [current]'s value exactly: with [snap] true only the
     * fields the user actually provided are rounded to the 1% grid, so the
     * Transform page passing blanks for untouched fields (E-06) is a true
     * no-op and cannot move an untouched side. With [snap] false provided
     * values are only cleaned to six decimals; untouched sides still keep
     * their exact stored values. Any provided field that is non-finite returns
     * `null`, and a provided width or height that is `<= 0` is refused with
     * `null` rather than silently resized. Width and height are clamped to
     * `[MIN_SIDE, 1.0]`, and x/y are clamped to `0..1 - w` / `0..1 - h` only
     * when containment requires it, so a valid entered size is never shrunk
     * merely because x/w or y/h would cross the frame edge — the origin is
     * pulled inward instead. A side larger than the full page clamps to 1.0
     * and the origin follows to 0.0.
     */
    fun transformRect(
        current: LayoutRect,
        xPct: Double? = null,
        yPct: Double? = null,
        wPct: Double? = null,
        hPct: Double? = null,
        snap: Boolean = true,
    ): LayoutRect? {
        if (xPct != null && !xPct.isFinite()) return null
        if (yPct != null && !yPct.isFinite()) return null
        if (wPct != null && (!wPct.isFinite() || wPct <= 0.0)) return null
        if (hPct != null && (!hPct.isFinite() || hPct <= 0.0)) return null

        // A true no-op returns the stored rect untouched, even with snap on.
        if (xPct == null && yPct == null && wPct == null && hPct == null) return current

        val xEdited = xPct != null
        val yEdited = yPct != null
        val wEdited = wPct != null
        val hEdited = hPct != null

        fun editedSide(value: Double): Double =
            if (snap) snapToGrid(value) else clean(value)

        val rawX = if (xEdited) xPct!! / 100.0 else current.x
        val rawY = if (yEdited) yPct!! / 100.0 else current.y
        val rawW = if (wEdited) wPct!! / 100.0 else current.w
        val rawH = if (hEdited) hPct!! / 100.0 else current.h

        val w = if (wEdited) editedSide(rawW).coerceIn(MIN_SIDE, 1.0) else current.w
        val h = if (hEdited) editedSide(rawH).coerceIn(MIN_SIDE, 1.0) else current.h
        val candidateX = if (xEdited) editedSide(rawX) else current.x
        val candidateY = if (yEdited) editedSide(rawY) else current.y
        // Clamp only when containment requires it; an untouched in-bounds side
        // keeps its exact stored value.
        val maxX = (1.0 - w).coerceAtLeast(0.0)
        val maxY = (1.0 - h).coerceAtLeast(0.0)
        val x = if (candidateX in 0.0..maxX) {
            if (xEdited) clean(candidateX) else candidateX
        } else {
            clean(candidateX.coerceIn(0.0, maxX))
        }
        val y = if (candidateY in 0.0..maxY) {
            if (yEdited) clean(candidateY) else candidateY
        } else {
            clean(candidateY.coerceIn(0.0, maxY))
        }
        return LayoutRect(
            x,
            y,
            if (wEdited) clean(w) else w,
            if (hEdited) clean(h) else h,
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
     * the grid — [clamp] is what stores it. With [snap] false the moved axis
     * is not grid-rounded; the page clamp, [MIN_SIDE] floor and mode shaping
     * still hold.
     */
    fun resize(
        start: LayoutRect,
        corner: Corner,
        dx: Double,
        dy: Double,
        mode: AspectMode = AspectMode.Free,
        snap: Boolean = true,
    ): LayoutRect {
        // A non-finite gesture delta cannot describe a drag: treat it as no
        // movement (matching snap-off move's rawPosition fallback) rather than
        // letting NaN/Infinity poison the rect's edges.
        val safeDx = if (dx.isFinite()) dx else 0.0
        val safeDy = if (dy.isFinite()) dy else 0.0
        return when (mode) {
            AspectMode.Free -> freeResize(start, corner, safeDx, safeDy, snap)
            AspectMode.Width -> axisResize(start, corner, safeDx, horizontal = true, snap = snap)
            AspectMode.Height -> axisResize(start, corner, safeDy, horizontal = false, snap = snap)
            AspectMode.Locked -> lockedResize(start, corner, safeDx, safeDy, snap)
        }
    }

    /**
     * Pinch scaling keeps the centre; only the page edges and 2% floor limit
     * it. [mode] shapes it as [resize] does: [AspectMode.Width] scales the
     * width only, [AspectMode.Height] the height only, and [AspectMode.Locked]
     * scales both by one factor so the ratio survives — which is what a pinch
     * already looks like in [AspectMode.Free]. With [snap] false the scaled
     * side is not grid-rounded; the page clamp, [MIN_SIDE] floor and ratio
     * still hold.
     */
    fun scaleBy(
        start: LayoutRect,
        factor: Double,
        mode: AspectMode = AspectMode.Free,
        snap: Boolean = true,
    ): LayoutRect {
        val f = if (factor.isFinite()) factor.coerceAtLeast(0.0) else 1.0
        return when (mode) {
            AspectMode.Free -> freeScale(start, f, snap)
            AspectMode.Width -> axisScale(start, f, horizontal = true, snap = snap)
            AspectMode.Height -> axisScale(start, f, horizontal = false, snap = snap)
            AspectMode.Locked -> lockedScale(start, f, snap)
        }
    }

    /** Both sides follow the finger; the grid snaps and the page clamps. */
    private fun freeResize(
        start: LayoutRect,
        corner: Corner,
        dx: Double,
        dy: Double,
        snap: Boolean,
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

        return finish(LayoutRect(left, top, right - left, bottom - top), snap)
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
        snap: Boolean,
    ): LayoutRect = if (horizontal) {
        if (corner == Corner.TopLeft || corner == Corner.BottomLeft) {
            val left = leftEdge(start.x + delta, start.right, snap)
            LayoutRect(clean(left), start.y, clean(start.right - left), start.h)
        } else {
            val right = rightEdge(start.right + delta, start.x, snap)
            LayoutRect(start.x, start.y, clean(right - start.x), start.h)
        }
    } else {
        if (corner == Corner.TopLeft || corner == Corner.TopRight) {
            val top = topEdge(start.y + delta, start.bottom, snap)
            LayoutRect(start.x, clean(top), start.w, clean(start.bottom - top))
        } else {
            val bottom = bottomEdge(start.bottom + delta, start.y, snap)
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
        snap: Boolean,
    ): LayoutRect {
        if (start.w <= 0.0 || start.h <= 0.0) return finish(start, snap)
        val left = corner == Corner.TopLeft || corner == Corner.BottomLeft
        val top = corner == Corner.TopLeft || corner == Corner.TopRight

        // The free-form candidate says which way the finger went; the locked
        // rect follows that axis and derives the other one from the ratio.
        val candidate = freeResize(start, corner, dx, dy, snap)
        val horizontal = abs(candidate.w / start.w - 1.0) >= abs(candidate.h / start.h - 1.0)
        val scale = if (horizontal) {
            drivenSize(candidate.w, snap) / start.w
        } else {
            drivenSize(candidate.h, snap) / start.h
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
    private fun freeScale(start: LayoutRect, f: Double, snap: Boolean): LayoutRect {
        val w = (start.w * f).coerceIn(MIN_SIDE, 1.0)
        val h = (start.h * f).coerceIn(MIN_SIDE, 1.0)
        val x = (start.centerX - w / 2).coerceIn(0.0, 1.0 - w)
        val y = (start.centerY - h / 2).coerceIn(0.0, 1.0 - h)
        return finish(LayoutRect(x, y, w, h), snap)
    }

    /** One axis scales; the other keeps the start's side and origin. */
    private fun axisScale(start: LayoutRect, f: Double, horizontal: Boolean, snap: Boolean): LayoutRect =
        if (horizontal) {
            val w = drivenSize(start.w * f, snap).coerceIn(MIN_SIDE, 1.0)
            val x = (start.centerX - w / 2).coerceIn(0.0, (1.0 - w).coerceAtLeast(0.0))
            LayoutRect(clean(x), start.y, clean(w), start.h)
        } else {
            val h = drivenSize(start.h * f, snap).coerceIn(MIN_SIDE, 1.0)
            val y = (start.centerY - h / 2).coerceIn(0.0, (1.0 - h).coerceAtLeast(0.0))
            LayoutRect(start.x, clean(y), start.w, clean(h))
        }

    /**
     * One factor for both sides, so a locked pinch cannot distort the gauge at
     * the page edge the way two independent clamps would.
     */
    private fun lockedScale(start: LayoutRect, f: Double, snap: Boolean): LayoutRect {
        if (start.w <= 0.0 || start.h <= 0.0) return finish(start, snap)
        val floor = maxOf(MIN_SIDE / start.w, MIN_SIDE / start.h)
        val ceiling = minOf(1.0 / start.w, 1.0 / start.h)
        val scale = if (ceiling > floor) {
            val desired = if (snap) snapToGrid(start.w * f) / start.w else f
            desired.coerceIn(floor, ceiling)
        } else {
            floor
        }
        val w = start.w * scale
        val h = start.h * scale
        val x = (start.centerX - w / 2).coerceIn(0.0, (1.0 - w).coerceAtLeast(0.0))
        val y = (start.centerY - h / 2).coerceIn(0.0, (1.0 - h).coerceAtLeast(0.0))
        return LayoutRect(clean(x), clean(y), clean(w), clean(h))
    }

    /** A left edge snapped (or raw), on the page and clear of [anchor]. */
    private fun leftEdge(value: Double, anchor: Double, snap: Boolean): Double {
        val cap = anchor - MIN_SIDE
        return if (cap >= 0.0) drivenSize(value, snap).coerceIn(0.0, cap) else 0.0
    }

    /** A right edge snapped (or raw), on the page and clear of [anchor]. */
    private fun rightEdge(value: Double, anchor: Double, snap: Boolean): Double {
        val floor = anchor + MIN_SIDE
        return if (floor <= 1.0) drivenSize(value, snap).coerceIn(floor, 1.0) else 1.0
    }

    /** A top edge snapped (or raw), on the page and clear of [anchor]. */
    private fun topEdge(value: Double, anchor: Double, snap: Boolean): Double {
        val cap = anchor - MIN_SIDE
        return if (cap >= 0.0) drivenSize(value, snap).coerceIn(0.0, cap) else 0.0
    }

    /** A bottom edge snapped (or raw), on the page and clear of [anchor]. */
    private fun bottomEdge(value: Double, anchor: Double, snap: Boolean): Double {
        val floor = anchor + MIN_SIDE
        return if (floor <= 1.0) drivenSize(value, snap).coerceIn(floor, 1.0) else 1.0
    }

    /** A dragged edge or side: 1% grid when snapping, otherwise raw and clean. */
    private fun drivenSize(value: Double, snap: Boolean): Double = when {
        snap -> snapToGrid(value)
        value.isFinite() -> clean(value)
        else -> 0.0
    }

    /** A moved origin: the raw start plus delta, falling back to the start. */
    private fun rawPosition(origin: Double, delta: Double): Double {
        val moved = origin + delta
        return if (moved.isFinite()) clean(moved) else clean(origin)
    }

    /** A gesture result: the grid when snapping, raw sides clamped otherwise. */
    private fun finish(rect: LayoutRect, snap: Boolean): LayoutRect =
        if (snap) normalize(rect) else clamp(rect)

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
