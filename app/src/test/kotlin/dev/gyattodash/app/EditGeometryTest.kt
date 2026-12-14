package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The edit gestures' decisions: 1% snapping, neighbour alignment with guides,
 * corner scaling, pinch scaling, page clamping, the readout's frame
 * percentages and the nine align commands — no WebView required.
 */
class EditGeometryTest {

    private fun assertRect(expected: LayoutRect, actual: LayoutRect) {
        assertEquals("x", expected.x, actual.x, 1e-9)
        assertEquals("y", expected.y, actual.y, 1e-9)
        assertEquals("w", expected.w, actual.w, 1e-9)
        assertEquals("h", expected.h, actual.h, 1e-9)
    }

    @Test
    fun `values land on the 1 percent grid`() {
        assertEquals(0.12, EditGeometry.snapToGrid(0.1234), 1e-9)
        assertEquals(0.13, EditGeometry.snapToGrid(0.126), 1e-9)
        assertEquals(0.0, EditGeometry.snapToGrid(-0.001), 1e-9)
    }

    @Test
    fun `normalize clamps a rect onto the page and keeps the 2 percent floor`() {
        assertRect(
            LayoutRect(0.0, 0.95, 1.0, 0.02),
            EditGeometry.normalize(LayoutRect(-0.2, 0.95, 1.5, 0.01)),
        )
    }

    @Test
    fun `a small drag snaps to the grid`() {
        val start = LayoutRect(0.10, 0.20, 0.20, 0.20)
        val moved = EditGeometry.move(start, 0.007, 0.004)

        assertRect(LayoutRect(0.11, 0.20, 0.20, 0.20), moved.rect)
        assertEquals(Guides(), moved.guides)
    }

    @Test
    fun `a neighbour edge pulls and returns its guide`() {
        val start = LayoutRect(0.30, 0.20, 0.20, 0.20)
        val neighbour = LayoutRect(0.51, 0.60, 0.10, 0.10)

        val moved = EditGeometry.move(start, 0.0, 0.0, listOf(neighbour))

        // Our right edge (0.50) meets the neighbour's left edge (0.51).
        assertEquals(0.51, moved.rect.right, 1e-9)
        assertEquals(0.51, moved.guides.vertical!!, 1e-9)
        assertNull(moved.guides.horizontal)
    }

    @Test
    fun `a neighbour centre pulls too`() {
        val start = LayoutRect(0.30, 0.20, 0.20, 0.20) // centre 0.40
        val neighbour = LayoutRect(0.46, 0.60, 0.10, 0.10) // centre 0.51

        val moved = EditGeometry.move(start, 0.10, 0.0, listOf(neighbour))

        // The centre (0.50) is nearer the neighbour's centre than either edge.
        assertEquals(0.51, moved.rect.centerX, 1e-9)
        assertEquals(0.51, moved.guides.vertical!!, 1e-9)
    }

    @Test
    fun `a move stops at the page edge and drops a stale guide`() {
        val start = LayoutRect(0.70, 0.20, 0.20, 0.20)
        val moved = EditGeometry.move(start, 0.50, 0.0)

        assertRect(LayoutRect(0.80, 0.20, 0.20, 0.20), moved.rect)
        assertNull(moved.guides.vertical)
    }

    @Test
    fun `a move starts from a rect wider than the page without throwing`() {
        // ADR 0005 lets an instance be larger than the frame; the first drag
        // used to throw on the negative coerceIn lower bound.
        val wide = LayoutRect(-0.2, 0.1, 1.4, 0.3)
        val moved = EditGeometry.move(wide, 0.1, 0.05)

        assertEquals(1.4, moved.rect.w, 1e-9)
        assertEquals(0.3, moved.rect.h, 1e-9)
        assertEquals(0.0, moved.rect.x, 1e-9)
        assertEquals(0.15, moved.rect.y, 1e-9)
    }

    @Test
    fun `dragging a corner scales from the opposite corner`() {
        val start = LayoutRect(0.10, 0.10, 0.20, 0.20)

        assertRect(
            LayoutRect(0.10, 0.10, 0.30, 0.30),
            EditGeometry.resize(start, Corner.BottomRight, 0.10, 0.10),
        )
        assertRect(
            LayoutRect(0.0, 0.0, 0.30, 0.30),
            EditGeometry.resize(start, Corner.TopLeft, -0.10, -0.10),
        )
    }

    @Test
    fun `resize enforces 2 percent per side and the page edge`() {
        val start = LayoutRect(0.10, 0.10, 0.20, 0.20)

        // Collapse the bottom-right against the top-left anchor.
        assertRect(
            LayoutRect(0.10, 0.10, 0.02, 0.02),
            EditGeometry.resize(start, Corner.BottomRight, -1.0, -1.0),
        )
        // A top-left drag past the anchor keeps the anchor (0.30) and the floor.
        val collapsed = EditGeometry.resize(start, Corner.TopLeft, 1.0, 1.0)
        assertEquals(0.30, collapsed.right, 1e-9)
        assertEquals(0.30, collapsed.bottom, 1e-9)
        assertEquals(0.02, collapsed.w, 1e-9)
        // Growing past the page stops at 1.0.
        assertRect(
            LayoutRect(0.10, 0.10, 0.90, 0.90),
            EditGeometry.resize(start, Corner.BottomRight, 1.0, 1.0),
        )
    }

    @Test
    fun `pinch scales around the centre`() {
        val start = LayoutRect(0.20, 0.20, 0.20, 0.20) // centre 0.30

        val doubled = EditGeometry.scaleBy(start, 2.0)
        assertRect(LayoutRect(0.10, 0.10, 0.40, 0.40), doubled)

        val floored = EditGeometry.scaleBy(start, 0.01)
        assertRect(LayoutRect(0.29, 0.29, 0.02, 0.02), floored)
    }

    @Test
    fun `pinch clamps a rect that would leave the page`() {
        val start = LayoutRect(0.0, 0.0, 0.20, 0.20) // centre 0.10

        assertRect(
            LayoutRect(0.0, 0.0, 1.0, 1.0),
            EditGeometry.scaleBy(start, 10.0),
        )
    }

    // -- aspect modes (issues #39, #58) -----------------------------------------

    @Test
    fun `a fresh selection is locked and a long press cycles the four modes`() {
        val fresh = AspectModeState().select("page-main::fixture-tach")
        assertEquals(AspectMode.Locked, fresh.mode)
        assertEquals(AspectMode.Free, fresh.cycle().mode)
        assertEquals(AspectMode.Width, fresh.cycle().cycle().mode)
        assertEquals(AspectMode.Height, fresh.cycle().cycle().cycle().mode)
        // The ring loops rather than sticking at its last step.
        assertEquals(AspectMode.Locked, fresh.cycle().cycle().cycle().cycle().mode)
    }

    @Test
    fun `deselecting or selecting another instance re-asserts locked`() {
        val cycled = AspectModeState().select("a").cycle().cycle()
        assertEquals(AspectMode.Width, cycled.mode)

        // A recomposition is not a new interaction: the same instance keeps it.
        assertEquals(AspectMode.Width, cycled.select("a").mode)
        // Another instance starts locked…
        assertEquals(AspectMode.Locked, cycled.select("b").mode)
        // …and so does the same one after a deselect, per interaction.
        assertEquals(AspectMode.Locked, cycled.select(null).select("a").mode)
    }

    @Test
    fun `locked keeps the start ratio while the dragged axis snaps`() {
        // The tach's authored rect, 795x370 page units: the shape the lock
        // exists to protect (issue #39's resolution).
        val start = LayoutRect(0.10, 0.10, 0.795, 0.37)
        val grown = EditGeometry.resize(start, Corner.BottomRight, 0.103, 0.0, AspectMode.Locked)

        // The axis the finger moved lands on the 1% grid…
        assertEquals(0.90, grown.w, 1e-9)
        // …and the other side follows the ratio (to the 6 decimals stored).
        assertEquals(start.w / start.h, grown.w / grown.h, 1e-5)
        // The anchor does not move.
        assertEquals(0.10, grown.x, 1e-9)
        assertEquals(0.10, grown.y, 1e-9)
    }

    @Test
    fun `a locked corner follows the dominant axis and keeps the ratio`() {
        val start = LayoutRect(0.10, 0.10, 0.20, 0.40)

        val taller = EditGeometry.resize(start, Corner.BottomRight, 0.0, 0.10, AspectMode.Locked)
        assertEquals(0.50, taller.h, 1e-9)
        assertEquals(0.25, taller.w, 1e-9)

        // From the top-left the opposite (bottom-right) corner is the anchor.
        val wider = EditGeometry.resize(
            LayoutRect(0.30, 0.30, 0.40, 0.20),
            Corner.TopLeft,
            -0.10,
            0.0,
            AspectMode.Locked,
        )
        assertEquals(0.50, wider.w, 1e-9)
        assertEquals(0.25, wider.h, 1e-9)
        assertEquals(0.70, wider.right, 1e-9)
        assertEquals(0.50, wider.bottom, 1e-9)
    }

    @Test
    fun `locked growth stops at the page edge with the ratio intact`() {
        // Tall gauge dragged far right: the height reaches the page first, so
        // the width follows the ratio instead of the finger.
        val start = LayoutRect(0.10, 0.10, 0.20, 0.60)
        val grown = EditGeometry.resize(start, Corner.BottomRight, 1.0, 0.0, AspectMode.Locked)

        assertEquals(0.90, grown.h, 1e-9)
        assertEquals(1.0, grown.bottom, 1e-9)
        assertEquals(0.30, grown.w, 1e-9)
        assertEquals(start.w / start.h, grown.w / grown.h, 1e-5)
    }

    @Test
    fun `width and height modes move one axis only`() {
        val start = LayoutRect(0.10, 0.20, 0.20, 0.30)

        val wide = EditGeometry.resize(start, Corner.BottomRight, 0.10, 0.40, AspectMode.Width)
        assertEquals(0.30, wide.w, 1e-9)
        assertEquals(0.10, wide.x, 1e-9)
        // The vertical part of the drag is inert, not applied and then undone.
        assertEquals(0.20, wide.y, 1e-9)
        assertEquals(0.30, wide.h, 1e-9)

        val tall = EditGeometry.resize(start, Corner.BottomRight, 0.40, 0.10, AspectMode.Height)
        assertEquals(0.40, tall.h, 1e-9)
        assertEquals(0.20, tall.y, 1e-9)
        assertEquals(0.10, tall.x, 1e-9)
        assertEquals(0.20, tall.w, 1e-9)

        // A top-left corner moves the left edge, still without touching y.
        val fromLeft = EditGeometry.resize(start, Corner.TopLeft, -0.05, -0.10, AspectMode.Width)
        assertEquals(0.05, fromLeft.x, 1e-9)
        assertEquals(0.25, fromLeft.w, 1e-9)
        assertEquals(0.20, fromLeft.y, 1e-9)
        assertEquals(0.30, fromLeft.h, 1e-9)
    }

    @Test
    fun `pinch honors the mode`() {
        val start = LayoutRect(0.20, 0.20, 0.20, 0.10) // centre (0.30, 0.25)

        val wide = EditGeometry.scaleBy(start, 2.0, AspectMode.Width)
        assertEquals(0.40, wide.w, 1e-9)
        assertEquals(0.10, wide.x, 1e-9)
        assertEquals(0.10, wide.h, 1e-9)
        assertEquals(0.20, wide.y, 1e-9)

        val tall = EditGeometry.scaleBy(start, 2.0, AspectMode.Height)
        assertEquals(0.20, tall.h, 1e-9)
        assertEquals(0.15, tall.y, 1e-9)
        assertEquals(0.20, tall.w, 1e-9)
    }

    @Test
    fun `a locked pinch keeps the ratio at the page edge`() {
        val start = LayoutRect(0.10, 0.40, 0.80, 0.20) // 4:1

        val grown = EditGeometry.scaleBy(start, 2.0, AspectMode.Locked)
        // Two independent clamps would have made this 1.0 x 0.4; one factor
        // stops where the width does and the height follows.
        assertEquals(1.0, grown.w, 1e-9)
        assertEquals(0.25, grown.h, 1e-9)
    }

    @Test
    fun `a shaped gesture is committed as measured, a free one on the grid`() {
        // What a locked resize produces: one side on the grid, one derived.
        val locked = LayoutRect(0.10, 0.10, 0.90, 0.418859)
        val patch = Overrides().with("page", "gauge", InstanceOverride(layout = locked))

        assertEquals(locked, patch.normalized(AspectMode.Locked).patch("page", "gauge")!!.layout)
        // The free-form path still owns the 1% grid.
        assertEquals(
            0.42,
            patch.normalized(AspectMode.Free).patch("page", "gauge")!!.layout!!.h,
            1e-9,
        )
    }

    // -- the fixed page frame (ADR 0005) ----------------------------------------

    @Test
    fun `fill maps a drag through the whole surface`() {
        val frame = LayoutRect(0.0, 0.0, 1.0, 1.0)

        assertEquals(0.25, EditGeometry.pageDelta(frame, 100f, 400f, horizontal = true), 1e-9)
        assertEquals(0.25, EditGeometry.pageDelta(frame, 75f, 300f, horizontal = false), 1e-9)
    }

    @Test
    fun `fit maps a drag through the letterboxed frame, not the surface`() {
        // 80% of the width and 60% of the height: one page unit is 320x180 px.
        val frame = LayoutRect(0.1, 0.2, 0.8, 0.6)

        assertEquals(0.25, EditGeometry.pageDelta(frame, 80f, 400f, horizontal = true), 1e-9)
        assertEquals(0.25, EditGeometry.pageDelta(frame, 45f, 300f, horizontal = false), 1e-9)
        // Above the frame origin is still the frame's scale, not the stage's.
        assertEquals(0.125, EditGeometry.pageDelta(frame, 40f, 400f, horizontal = true), 1e-9)
    }

    @Test
    fun `a degenerate frame cannot produce a delta`() {
        assertEquals(0.0, EditGeometry.pageDelta(LayoutRect(0.0, 0.0, 0.0, 0.0), 10f, 400f, true), 0.0)
        assertEquals(0.0, EditGeometry.pageDelta(LayoutRect(0.0, 0.0, 1.0, 1.0), 10f, 0f, true), 0.0)
    }

    @Test
    fun `the host's frame rect parses and a useless one is ignored`() {
        val frame = parseFrame("""{"x":0.05,"y":0.2,"w":0.9,"h":0.6}""")

        assertEquals(LayoutRect(0.05, 0.2, 0.9, 0.6), frame)
        assertEquals(null, parseFrame("not json"))
        assertEquals(null, parseFrame("""{"x":0,"y":0,"w":0,"h":1}"""))
    }

    // -- 9-point alignment (issues #40, #61) ------------------------------------

    /** The six commands, for the loops below: across the frame, then down it. */
    private val horizontal = listOf(AlignCommand.Left, AlignCommand.Center, AlignCommand.Right)
    private val vertical = listOf(AlignCommand.Top, AlignCommand.Middle, AlignCommand.Bottom)

    @Test
    fun `align places a rect against each frame edge and centre`() {
        val start = LayoutRect(0.30, 0.20, 0.40, 0.30)

        assertRect(LayoutRect(0.0, 0.20, 0.40, 0.30), EditGeometry.align(start, AlignCommand.Left))
        assertRect(LayoutRect(0.30, 0.20, 0.40, 0.30), EditGeometry.align(start, AlignCommand.Center))
        assertRect(LayoutRect(0.60, 0.20, 0.40, 0.30), EditGeometry.align(start, AlignCommand.Right))

        assertRect(LayoutRect(0.30, 0.0, 0.40, 0.30), EditGeometry.align(start, AlignCommand.Top))
        assertRect(LayoutRect(0.30, 0.35, 0.40, 0.30), EditGeometry.align(start, AlignCommand.Middle))
        assertRect(LayoutRect(0.30, 0.70, 0.40, 0.30), EditGeometry.align(start, AlignCommand.Bottom))
    }

    @Test
    fun `an align never resizes the gauge`() {
        // The sides of a shaped rect are off the 1% grid on purpose: snapping
        // them here would be the resize the command must not make.
        val shaped = LayoutRect(0.10, 0.10, 0.795, 0.418859)

        horizontal.forEach { command ->
            val aligned = EditGeometry.align(shaped, command)
            assertEquals(command.label, 0.795, aligned.w, 1e-9)
            assertEquals(command.label, 0.418859, aligned.h, 1e-9)
        }
        vertical.forEach { command ->
            val aligned = EditGeometry.align(shaped, command)
            assertEquals(command.label, 0.795, aligned.w, 1e-9)
            assertEquals(command.label, 0.418859, aligned.h, 1e-9)
        }
        // Only the axis the command names moves.
        assertEquals(0.10, EditGeometry.align(shaped, AlignCommand.Right).y, 1e-9)
        assertEquals(0.10, EditGeometry.align(shaped, AlignCommand.Bottom).x, 1e-9)
    }

    @Test
    fun `align leaves a full-frame rect on the frame`() {
        val full = LayoutRect(0.0, 0.0, 1.0, 1.0)

        (horizontal + vertical).forEach { command ->
            val aligned = EditGeometry.align(full, command)
            assertEquals(command.label, 0.0, aligned.x, 1e-9)
            assertEquals(command.label, 0.0, aligned.y, 1e-9)
            assertEquals(command.label, 1.0, aligned.w, 1e-9)
            assertEquals(command.label, 1.0, aligned.h, 1e-9)
        }
    }

    @Test
    fun `align keeps a rect wider than the frame against its edge without throwing`() {
        // ADR 0005 lets an instance be larger than the frame: the offsets the
        // commands compute are negative, and the clamp — not an exception —
        // is what places it.
        val wide = LayoutRect(-0.2, 0.1, 1.4, 0.3)

        (horizontal + vertical).forEach { command ->
            val aligned = EditGeometry.align(wide, command)
            assertEquals(command.label, 0.0, aligned.x, 1e-9)
            assertEquals(command.label, 1.4, aligned.w, 1e-9)
            assertEquals(command.label, 0.3, aligned.h, 1e-9)
        }
        assertEquals(0.0, EditGeometry.align(wide, AlignCommand.Top).y, 1e-9)
        assertEquals(0.35, EditGeometry.align(wide, AlignCommand.Middle).y, 1e-9)
        assertEquals(0.7, EditGeometry.align(wide, AlignCommand.Bottom).y, 1e-9)
    }

    @Test
    fun `an off-grid centre snaps and stays within half a percent`() {
        // (1 - 0.215) / 2 = 0.3925: the snap moves it 0.0025, not off centre.
        val aligned = EditGeometry.align(
            LayoutRect(0.10, 0.10, 0.215, 0.10),
            AlignCommand.Center,
        )

        assertEquals(0.39, aligned.x, 1e-9)
        assertEquals(0.0, aligned.centerX - 0.5, 0.005)
    }

    // -- the readout (issues #58, #61) -----------------------------------------

    @Test
    fun `the readout names the stored rect as frame percentages`() {
        assertEquals(
            "x 30.0  y 20.0  w 40.0  h 30.0",
            readoutText(LayoutRect(0.30, 0.20, 0.40, 0.30)),
        )
    }

    @Test
    fun `the readout carries the aspect mode only when one is named`() {
        val rect = LayoutRect(0.125, 0.005, 0.25, 0.1)

        assertEquals("x 12.5  y 0.5  w 25.0  h 10.0", readoutText(rect))
        assertEquals(
            "x 12.5  y 0.5  w 25.0  h 10.0  ·  aspect: free",
            readoutText(rect, AspectMode.Free),
        )
    }
}
