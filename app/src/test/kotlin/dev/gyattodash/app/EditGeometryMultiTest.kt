package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Multi-select geometry (align to anchor, match size, distribute), the snap
 * toggle over the existing gestures and the Transform page's percent math.
 */
class EditGeometryMultiTest {

    private fun assertRect(expected: LayoutRect, actual: LayoutRect, tolerance: Double = 1e-6) {
        assertEquals("x", expected.x, actual.x, tolerance)
        assertEquals("y", expected.y, actual.y, tolerance)
        assertEquals("w", expected.w, actual.w, tolerance)
        assertEquals("h", expected.h, actual.h, tolerance)
    }

    // -- snap toggle over move / resize / scaleBy --------------------------------

    @Test
    fun `move with snap off keeps the raw position and returns no guides`() {
        val start = LayoutRect(0.103, 0.207, 0.20, 0.20)
        val moved = EditGeometry.move(start, 0.004, 0.006, snap = false)

        assertRect(LayoutRect(0.107, 0.213, 0.20, 0.20), moved.rect)
        assertEquals(Guides(), moved.guides)
    }

    @Test
    fun `move with snap off ignores neighbour snapping`() {
        val start = LayoutRect(0.30, 0.20, 0.20, 0.20)
        val neighbour = LayoutRect(0.51, 0.60, 0.10, 0.10)

        val moved = EditGeometry.move(
            start,
            0.002,
            0.0,
            neighbours = listOf(neighbour),
            snap = false,
        )

        // With snapping on the right edge would jump from 0.50 to 0.51.
        assertRect(LayoutRect(0.302, 0.20, 0.20, 0.20), moved.rect)
        assertEquals(Guides(), moved.guides)
    }

    @Test
    fun `move with snap off still clamps to the page frame`() {
        val start = LayoutRect(0.70, 0.20, 0.20, 0.20)
        val moved = EditGeometry.move(start, 0.50, -0.50, snap = false)

        assertRect(LayoutRect(0.80, 0.0, 0.20, 0.20), moved.rect)
        assertEquals(Guides(), moved.guides)
    }

    @Test
    fun `move with snap on still rounds to the grid`() {
        val start = LayoutRect(0.10, 0.20, 0.20, 0.20)
        val moved = EditGeometry.move(start, 0.007, 0.004, snap = true)

        assertRect(LayoutRect(0.11, 0.20, 0.20, 0.20), moved.rect)
        assertEquals(Guides(), moved.guides)
    }

    @Test
    fun `free resize with snap off keeps off-grid sides and the page floor`() {
        val start = LayoutRect(0.103, 0.107, 0.204, 0.206)

        val grown = EditGeometry.resize(
            start,
            Corner.BottomRight,
            0.013,
            0.011,
            AspectMode.Free,
            snap = false,
        )
        assertRect(LayoutRect(0.103, 0.107, 0.217, 0.217), grown)

        val floored = EditGeometry.resize(
            start,
            Corner.BottomRight,
            -1.0,
            -1.0,
            AspectMode.Free,
            snap = false,
        )
        assertRect(LayoutRect(0.103, 0.107, 0.02, 0.02), floored)
    }

    @Test
    fun `width and height resize with snap off move one off-grid axis only`() {
        val start = LayoutRect(0.103, 0.207, 0.204, 0.206)

        val wide = EditGeometry.resize(
            start,
            Corner.BottomRight,
            0.013,
            0.011,
            AspectMode.Width,
            snap = false,
        )
        assertRect(LayoutRect(0.103, 0.207, 0.217, 0.206), wide)

        val tall = EditGeometry.resize(
            start,
            Corner.BottomRight,
            0.013,
            0.011,
            AspectMode.Height,
            snap = false,
        )
        assertRect(LayoutRect(0.103, 0.207, 0.204, 0.217), tall)
    }

    @Test
    fun `locked resize with snap off keeps the ratio from an off-grid drag`() {
        val start = LayoutRect(0.10, 0.10, 0.20, 0.40)
        val grown = EditGeometry.resize(
            start,
            Corner.BottomRight,
            0.013,
            0.0,
            AspectMode.Locked,
            snap = false,
        )

        // Snapping on would land on 0.21 x 0.42; off keeps the finger's 0.213.
        assertEquals(0.213, grown.w, 1e-6)
        assertEquals(0.426, grown.h, 1e-6)
        assertEquals(0.10, grown.x, 1e-6)
        assertEquals(0.10, grown.y, 1e-6)
        assertEquals(start.w / start.h, grown.w / grown.h, 1e-5)
    }

    @Test
    fun `locked resize with snap off still stops at the page edge`() {
        val start = LayoutRect(0.10, 0.10, 0.20, 0.60)
        val grown = EditGeometry.resize(
            start,
            Corner.BottomRight,
            1.0,
            0.0,
            AspectMode.Locked,
            snap = false,
        )

        assertEquals(0.30, grown.w, 1e-6)
        assertEquals(0.90, grown.h, 1e-6)
        assertEquals(1.0, grown.bottom, 1e-6)
        assertEquals(start.w / start.h, grown.w / grown.h, 1e-5)
    }

    @Test
    fun `free pinch with snap off keeps clean off-grid sides about the centre`() {
        val start = LayoutRect(0.203, 0.207, 0.204, 0.206)
        val scaled = EditGeometry.scaleBy(start, 1.5, AspectMode.Free, snap = false)

        assertRect(LayoutRect(0.152, 0.1555, 0.306, 0.309), scaled)
    }

    @Test
    fun `width and height pinch with snap off keep the other axis and floor`() {
        val start = LayoutRect(0.203, 0.207, 0.204, 0.206)

        val wide = EditGeometry.scaleBy(start, 1.5, AspectMode.Width, snap = false)
        assertRect(LayoutRect(0.152, 0.207, 0.306, 0.206), wide)

        val tall = EditGeometry.scaleBy(start, 1.5, AspectMode.Height, snap = false)
        assertRect(LayoutRect(0.203, 0.1555, 0.204, 0.309), tall)

        val tiny = EditGeometry.scaleBy(start, 0.0001, AspectMode.Width, snap = false)
        assertEquals(0.02, tiny.w, 1e-6)
        assertEquals(0.206, tiny.h, 1e-6)
    }

    @Test
    fun `locked pinch with snap off scales by the raw factor and keeps the ratio`() {
        val start = LayoutRect(0.10, 0.10, 0.20, 0.40)
        val scaled = EditGeometry.scaleBy(start, 1.333, AspectMode.Locked, snap = false)

        // Snapping on would land on 0.27 x 0.54.
        assertRect(LayoutRect(0.0667, 0.0334, 0.2666, 0.5332), scaled)
        assertEquals(start.w / start.h, scaled.w / scaled.h, 1e-5)
    }

    @Test
    fun `locked pinch with snap off still clamps to the page edge`() {
        val start = LayoutRect(0.10, 0.40, 0.80, 0.20)
        val grown = EditGeometry.scaleBy(start, 2.0, AspectMode.Locked, snap = false)

        assertEquals(1.0, grown.w, 1e-6)
        assertEquals(0.25, grown.h, 1e-6)
        assertEquals(start.w / start.h, grown.w / grown.h, 1e-5)
    }

    // -- multi-select align to the anchor ----------------------------------------

    @Test
    fun `align to anchor moves each edge or centre axis to the anchor`() {
        val anchor = LayoutRect(0.20, 0.30, 0.30, 0.20) // centre (0.35, 0.40)
        val target = LayoutRect(0.60, 0.70, 0.10, 0.10)
        val before = anchor

        assertRect(
            LayoutRect(0.20, 0.70, 0.10, 0.10),
            EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.Left),
        )
        assertRect(
            LayoutRect(0.40, 0.70, 0.10, 0.10),
            EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.Right),
        )
        // Center vertically = share the anchor's vertical axis (x centres).
        assertRect(
            LayoutRect(0.30, 0.70, 0.10, 0.10),
            EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.CenterVertically),
        )
        assertRect(
            LayoutRect(0.60, 0.30, 0.10, 0.10),
            EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.Top),
        )
        assertRect(
            LayoutRect(0.60, 0.40, 0.10, 0.10),
            EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.Bottom),
        )
        // Center horizontally = share the anchor's horizontal axis (y centres).
        assertRect(
            LayoutRect(0.60, 0.35, 0.10, 0.10),
            EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.CenterHorizontally),
        )
        // The anchor is never modified.
        assertRect(before, anchor)
    }

    @Test
    fun `align to anchor keeps target sides exact even off the grid`() {
        val anchor = LayoutRect(0.20, 0.30, 0.30, 0.20)
        val shaped = LayoutRect(0.60, 0.70, 0.123456, 0.234567)

        val right = EditGeometry.alignToAnchor(anchor, shaped, AnchorAlignCommand.Right)
        assertEquals(0.123456, right.w, 1e-9)
        assertEquals(0.234567, right.h, 1e-9)
        // 0.50 - 0.123456 = 0.376544 exactly; the sides stay exact too.
        assertEquals(0.376544, right.x, 1e-9)
        assertEquals(0.70, right.y, 1e-9)

        val centered = EditGeometry.alignToAnchor(
            anchor,
            shaped,
            AnchorAlignCommand.CenterVertically,
        )
        // 0.35 - 0.123456 / 2 = 0.288272 exactly.
        assertEquals(0.288272, centered.x, 1e-9)
        assertEquals(0.123456, centered.w, 1e-9)
        assertEquals(0.70, centered.y, 1e-9)

        val bottom = EditGeometry.alignToAnchor(anchor, shaped, AnchorAlignCommand.Bottom)
        // 0.50 - 0.234567 = 0.265433 exactly.
        assertEquals(0.265433, bottom.y, 1e-9)
        assertEquals(0.234567, bottom.h, 1e-9)
        assertEquals(0.60, bottom.x, 1e-9)
    }

    @Test
    fun `align to anchor honors an off-grid anchor exactly and leaves the other axis alone`() {
        val anchor = LayoutRect(0.204, 0.307, 0.20, 0.20)
        val target = LayoutRect(0.612345, 0.723456, 0.20, 0.20)

        val left = EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.Left)
        assertEquals(0.204, left.x, 1e-9)
        assertEquals(left.x, anchor.x, 1e-9)
        assertEquals(0.723456, left.y, 1e-9)

        val top = EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.Top)
        assertEquals(0.612345, top.x, 1e-9)
        assertEquals(0.307, top.y, 1e-9)
        assertEquals(top.y, anchor.y, 1e-9)

        // Wide target: the derived x is 0.404 - 0.21 = 0.194 exactly (no snap).
        val wideTarget = LayoutRect(0.60, 0.70, 0.21, 0.10)
        val right = EditGeometry.alignToAnchor(anchor, wideTarget, AnchorAlignCommand.Right)
        assertEquals(0.194, right.x, 1e-9)
        assertEquals(anchor.right, right.right, 1e-9)
    }

    @Test
    fun `align to anchor honors a shaped anchor's centre line exactly`() {
        val anchor = LayoutRect(0.123456, 0.234567, 0.345678, 0.456789)
        val target = LayoutRect(0.80, 0.70, 0.123, 0.234)

        val vertical = EditGeometry.alignToAnchor(
            anchor,
            target,
            AnchorAlignCommand.CenterVertically,
        )
        assertEquals(anchor.centerX, vertical.centerX, 1e-6)
        assertEquals(target.y, vertical.y, 1e-9)

        val horizontal = EditGeometry.alignToAnchor(
            anchor,
            target,
            AnchorAlignCommand.CenterHorizontally,
        )
        assertEquals(anchor.centerY, horizontal.centerY, 1e-6)
        assertEquals(target.x, horizontal.x, 1e-9)
    }

    @Test
    fun `align to anchor clamps after computing so containment wins`() {
        val anchor = LayoutRect(0.0, 0.0, 0.01, 0.01) // right edge 0.01, centre 0.005
        val target = LayoutRect(0.50, 0.50, 0.30, 0.30)

        // Desired x = 0.01 - 0.30 = -0.29, clamped to 0.
        val right = EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.Right)
        assertEquals(0.0, right.x, 1e-9)
        assertEquals(0.30, right.w, 1e-9)

        // Desired x = 0.005 - 0.15 = -0.145 -> clamped 0.
        val centred = EditGeometry.alignToAnchor(
            anchor,
            target,
            AnchorAlignCommand.CenterVertically,
        )
        assertEquals(0.0, centred.x, 1e-9)
        assertEquals(0.30, centred.w, 1e-9)
    }

    @Test
    fun `align to anchor keeps containment precedence for an off-grid anchor near the frame edge`() {
        val anchor = LayoutRect(0.97, 0.02, 0.02, 0.02)
        val target = LayoutRect(0.10, 0.10, 0.20, 0.20)

        val left = EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.Left)
        assertEquals(0.80, left.x, 1e-9) // desired 0.97 clamps to 1.0 - 0.20
        val right = EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.Right)
        assertEquals(0.79, right.x, 1e-9) // 0.99 - 0.20 shares the exact right edge
        assertEquals(anchor.right, right.right, 1e-9)
        val centred = EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.CenterVertically)
        assertEquals(0.80, centred.x, 1e-9)
        val top = EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.Top)
        assertEquals(0.02, top.y, 1e-9)
        val bottom = EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.Bottom)
        assertEquals(0.0, bottom.y, 1e-9)
        val middle = EditGeometry.alignToAnchor(anchor, target, AnchorAlignCommand.CenterHorizontally)
        assertEquals(0.0, middle.y, 1e-9)
    }

    @Test
    fun `align to anchor contains a target already outside the frame`() {
        val anchor = LayoutRect(0.20, 0.30, 0.30, 0.20)
        val stray = LayoutRect(-0.20, 0.90, 0.30, 0.30)

        val top = EditGeometry.alignToAnchor(anchor, stray, AnchorAlignCommand.Top)
        assertEquals(0.0, top.x, 1e-9)
        assertEquals(0.30, top.y, 1e-9)
        assertEquals(0.30, top.w, 1e-9)
        assertEquals(0.30, top.h, 1e-9)
    }

    @Test
    fun `align to anchor keeps a wider-than-frame target on the page`() {
        val anchor = LayoutRect(0.20, 0.30, 0.30, 0.20)
        val wide = LayoutRect(0.0, 0.10, 1.40, 0.30)

        AnchorAlignCommand.values().forEach { command ->
            val aligned = EditGeometry.alignToAnchor(anchor, wide, command)
            assertEquals(command.name, 1.40, aligned.w, 1e-9)
            assertEquals(command.name, 0.30, aligned.h, 1e-9)
            assertTrue(command.name, aligned.x >= 0.0)
            assertTrue(command.name, aligned.y >= 0.0)
        }
    }

    // -- match size --------------------------------------------------------------

    @Test
    fun `match width height or size copies the anchor dimension and keeps origin when it fits`() {
        val anchor = LayoutRect(0.10, 0.20, 0.25, 0.15)
        val target = LayoutRect(0.60, 0.70, 0.10, 0.10)

        assertRect(
            LayoutRect(0.60, 0.70, 0.25, 0.10),
            EditGeometry.matchSize(anchor, target, MatchSize.Width),
        )
        assertRect(
            LayoutRect(0.60, 0.70, 0.10, 0.15),
            EditGeometry.matchSize(anchor, target, MatchSize.Height),
        )
        assertRect(
            LayoutRect(0.60, 0.70, 0.25, 0.15),
            EditGeometry.matchSize(anchor, target, MatchSize.Size),
        )
    }

    @Test
    fun `match size shifts the target inward when the new size would cross the frame`() {
        val anchor = LayoutRect(0.10, 0.20, 0.25, 0.15)
        val cornered = LayoutRect(0.85, 0.90, 0.10, 0.10)

        assertRect(
            LayoutRect(0.75, 0.90, 0.25, 0.10),
            EditGeometry.matchSize(anchor, cornered, MatchSize.Width),
        )
        assertRect(
            LayoutRect(0.85, 0.85, 0.10, 0.15),
            EditGeometry.matchSize(anchor, cornered, MatchSize.Height),
        )
        assertRect(
            LayoutRect(0.75, 0.85, 0.25, 0.15),
            EditGeometry.matchSize(anchor, cornered, MatchSize.Size),
        )
    }

    @Test
    fun `match size copies off-grid anchor sides exactly and does not re-snap them`() {
        val anchor = LayoutRect(0.123456, 0.234567, 0.345678, 0.456789)
        val target = LayoutRect(0.90, 0.90, 0.10, 0.10)

        val matched = EditGeometry.matchSize(anchor, target, MatchSize.Size)
        assertRect(LayoutRect(0.654322, 0.543211, 0.345678, 0.456789), matched)

        val width = EditGeometry.matchSize(anchor, target, MatchSize.Width)
        assertEquals(0.345678, width.w, 1e-9)
        assertEquals(0.10, width.h, 1e-9)
        assertEquals(1.0 - 0.345678, width.x, 1e-9)

        val height = EditGeometry.matchSize(anchor, target, MatchSize.Height)
        assertEquals(0.10, height.w, 1e-9)
        assertEquals(0.456789, height.h, 1e-9)
        assertEquals(1.0 - 0.456789, height.y, 1e-9)
    }

    @Test
    fun `match size never changes the anchor and safely places a larger-than-frame anchor`() {
        val anchor = LayoutRect(0.10, 0.20, 1.20, 0.15)
        val before = anchor
        val target = LayoutRect(0.10, 0.30, 0.10, 0.10)

        val matched = EditGeometry.matchSize(anchor, target, MatchSize.Width)
        assertEquals(1.20, matched.w, 1e-9)
        assertEquals(0.10, matched.h, 1e-9)
        assertEquals(0.0, matched.x, 1e-9)
        assertEquals(0.30, matched.y, 1e-9)
        assertRect(before, anchor)
    }

    // -- distribute ---------------------------------------------------------------

    @Test
    fun `distribute horizontally equalizes gaps across three uneven gauges`() {
        val first = LayoutRect(0.10, 0.20, 0.20, 0.10) // ends 0.30
        val middle = LayoutRect(0.50, 0.25, 0.10, 0.12) // w 0.10
        val last = LayoutRect(0.70, 0.30, 0.20, 0.10) // starts 0.70

        val result = EditGeometry.distribute(listOf(first, middle, last), horizontal = true)

        // Free span 0.30 - 0.10 = 0.20 over two gaps -> 0.15 each.
        assertRect(first, result[0])
        assertRect(LayoutRect(0.45, 0.25, 0.10, 0.12), result[1])
        assertRect(last, result[2])
    }

    @Test
    fun `distribute keeps input order and fixes the outer gauges for four mixed gauges`() {
        val middleB = LayoutRect(0.66, 0.11, 0.10, 0.08) // sorted 3rd, centre 0.71
        val first = LayoutRect(0.10, 0.20, 0.20, 0.10) // sorted 1st, centre 0.20
        val last = LayoutRect(0.80, 0.30, 0.10, 0.12) // sorted 4th, centre 0.85
        val middleA = LayoutRect(0.43, 0.25, 0.10, 0.10) // sorted 2nd, centre 0.48

        val result = EditGeometry.distribute(
            listOf(middleB, first, last, middleA),
            horizontal = true,
        )

        assertEquals(4, result.size)
        // Three gaps: 0.80 - 0.30 - 0.10 - 0.10 = 0.30 -> 0.10 each.
        // middleB sits at 0.60, not back at its 0.66 input.
        assertRect(LayoutRect(0.60, 0.11, 0.10, 0.08), result[0])
        assertRect(first, result[1])
        assertRect(last, result[2])
        assertRect(LayoutRect(0.40, 0.25, 0.10, 0.10), result[3])
    }

    @Test
    fun `distribute vertically equalizes gaps along y centres`() {
        val first = LayoutRect(0.10, 0.10, 0.20, 0.20) // ends y 0.30
        val middle = LayoutRect(0.20, 0.50, 0.15, 0.10) // h 0.10
        val last = LayoutRect(0.30, 0.70, 0.10, 0.20) // starts x/y 0.70

        val result = EditGeometry.distribute(listOf(last, middle, first), horizontal = false)

        // 0.70 - 0.30 - 0.10 = 0.30 -> gap 0.15 from y 0.30 => 0.45.
        assertRect(LayoutRect(0.30, 0.70, 0.10, 0.20), result[0])
        assertRect(LayoutRect(0.20, 0.45, 0.15, 0.10), result[1])
        assertRect(LayoutRect(0.10, 0.10, 0.20, 0.20), result[2])
    }

    @Test
    fun `distribute snaps interior x to the grid while leaving outer off-grid positions fixed`() {
        val first = LayoutRect(0.10, 0.101, 0.20, 0.10) // ends x 0.30
        val middle = LayoutRect(0.40, 0.222, 0.126, 0.10)
        val last = LayoutRect(0.80, 0.333, 0.10, 0.10)

        val result = EditGeometry.distribute(listOf(first, middle, last), horizontal = true)

        // Raw position (0.30 + 0.80 - 0.126) / 2 = 0.487 snaps to 0.49.
        assertRect(first, result[0])
        assertRect(LayoutRect(0.49, 0.222, 0.126, 0.10), result[1])
        assertRect(last, result[2])
    }

    @Test
    fun `distribute returns fewer than three gauges unchanged`() {
        val one = listOf(LayoutRect(0.10, 0.20, 0.30, 0.40))
        val two = listOf(
            LayoutRect(0.10, 0.20, 0.30, 0.40),
            LayoutRect(0.60, 0.50, 0.20, 0.30),
        )

        assertEquals(emptyList<LayoutRect>(), EditGeometry.distribute(emptyList(), true))
        assertEquals(one, EditGeometry.distribute(one, true))
        assertEquals(two, EditGeometry.distribute(two, false))
    }

    @Test
    fun `distribute gives equal negative gaps when gauges already overlap`() {
        val first = LayoutRect(0.20, 0.0, 0.30, 0.10) // ends 0.50
        val middle = LayoutRect(0.44, 0.10, 0.10, 0.10)
        val last = LayoutRect(0.50, 0.20, 0.20, 0.10) // starts 0.50

        val result = EditGeometry.distribute(listOf(first, middle, last), horizontal = true)

        // Free = 0.50 - 0.50 - 0.10 = -0.10 over two gaps -> -0.05 each:
        // middle sits at 0.45, overlapping both neighbours by 0.05.
        assertRect(first, result[0])
        assertRect(LayoutRect(0.45, 0.10, 0.10, 0.10), result[1])
        assertRect(last, result[2])
    }

    @Test
    fun `distribute clamps an interior gauge inside the frame`() {
        val first = LayoutRect(0.10, 0.0, 0.20, 0.10) // ends 0.30
        val middle = LayoutRect(0.30, 0.10, 0.90, 0.10) // wide
        val last = LayoutRect(0.90, 0.20, 0.10, 0.10) // starts 0.90

        val result = EditGeometry.distribute(listOf(first, middle, last), horizontal = true)

        // Raw x = 0.30 + (-0.15) = 0.15; the 0.90 wide rect caps x at 0.10.
        assertRect(first, result[0])
        assertRect(LayoutRect(0.10, 0.10, 0.90, 0.10), result[1])
        assertRect(last, result[2])
    }

    // -- transform numeric entry --------------------------------------------------

    @Test
    fun `to percent exposes the stored rect as frame percentages`() {
        val percent = EditGeometry.toPercent(LayoutRect(0.125, 0.20, 0.40, 0.05))

        assertEquals(12.5, percent.x, 1e-9)
        assertEquals(20.0, percent.y, 1e-9)
        assertEquals(40.0, percent.w, 1e-9)
        assertEquals(5.0, percent.h, 1e-9)
    }

    @Test
    fun `transform converts all four percent fields and snaps to the 1 percent grid`() {
        val current = LayoutRect(0.10, 0.10, 0.20, 0.20)
        val rect = EditGeometry.transformRect(
            current,
            xPct = 12.36,
            yPct = 23.44,
            wPct = 40.60,
            hPct = 15.40,
            snap = true,
        )

        assertRect(LayoutRect(0.12, 0.23, 0.41, 0.15), rect!!)
    }

    @Test
    fun `transform with snap off keeps off-grid precision`() {
        val current = LayoutRect(0.10, 0.10, 0.20, 0.20)
        val rect = EditGeometry.transformRect(
            current,
            xPct = 12.3456,
            yPct = 7.5,
            wPct = 33.333,
            hPct = 12.5,
            snap = false,
        )

        assertRect(LayoutRect(0.123456, 0.075, 0.33333, 0.125), rect!!, tolerance = 1e-9)
    }

    @Test
    fun `transform pulls x and y inside the frame without shrinking a fitting size`() {
        val current = LayoutRect(0.10, 0.10, 0.20, 0.20)
        val snapped = EditGeometry.transformRect(
            current,
            xPct = 89.0,
            yPct = 90.0,
            wPct = 20.0,
            hPct = 15.0,
            snap = true,
        )
        assertRect(LayoutRect(0.80, 0.85, 0.20, 0.15), snapped!!)

        val raw = EditGeometry.transformRect(
            current,
            xPct = 89.5,
            yPct = 90.2,
            wPct = 20.5,
            hPct = 15.3,
            snap = false,
        )
        assertRect(LayoutRect(0.795, 0.847, 0.205, 0.153), raw!!, tolerance = 1e-9)
    }

    @Test
    fun `transform clamps sides to the 2 percent floor and the full page`() {
        val current = LayoutRect(0.10, 0.10, 0.20, 0.20)

        val full = EditGeometry.transformRect(
            current,
            xPct = 30.0,
            yPct = 20.0,
            wPct = 150.0,
            hPct = 120.0,
            snap = true,
        )
        assertRect(LayoutRect(0.0, 0.0, 1.0, 1.0), full!!)

        val tiny = EditGeometry.transformRect(
            current,
            xPct = 50.0,
            yPct = 50.0,
            wPct = 0.1,
            hPct = 1.0,
            snap = true,
        )
        assertRect(LayoutRect(0.50, 0.50, 0.02, 0.02), tiny!!)
    }

    @Test
    fun `transform refuses non-finite and non-positive sides`() {
        val current = LayoutRect(0.10, 0.10, 0.20, 0.20)

        assertNull(EditGeometry.transformRect(current, wPct = 0.0))
        assertNull(EditGeometry.transformRect(current, wPct = -10.0))
        assertNull(EditGeometry.transformRect(current, wPct = Double.NaN))
        assertNull(EditGeometry.transformRect(current, wPct = Double.POSITIVE_INFINITY))
        assertNull(EditGeometry.transformRect(current, hPct = 0.0))
        assertNull(EditGeometry.transformRect(current, hPct = -0.5))
        assertNull(EditGeometry.transformRect(current, hPct = Double.NaN))
        assertNull(EditGeometry.transformRect(current, hPct = Double.NEGATIVE_INFINITY))
        assertNull(EditGeometry.transformRect(current, xPct = Double.NaN))
        assertNull(EditGeometry.transformRect(current, yPct = Double.POSITIVE_INFINITY))
    }

    @Test
    fun `transform with missing fields keeps the current rect and preserves untouched sides when snapping`() {
        val current = LayoutRect(0.123456, 0.234567, 0.345678, 0.456789)

        val untouched = EditGeometry.transformRect(current, snap = false)
        assertRect(current, untouched!!, tolerance = 1e-9)

        // Snap on with no edits is still a true no-op (E-06).
        val untouchedSnapOn = EditGeometry.transformRect(current, snap = true)
        assertRect(current, untouchedSnapOn!!, tolerance = 1e-9)

        // A single snap-off edit leaves the others derived from current.
        val movedX = EditGeometry.transformRect(current, xPct = 40.0, snap = false)
        assertRect(
            LayoutRect(0.40, 0.234567, 0.345678, 0.456789),
            movedX!!,
            tolerance = 1e-9,
        )

        // A single snap-on edit snaps only the edited side; untouched sides
        // keep their exact stored values.
        val snappedX = EditGeometry.transformRect(current, xPct = 12.3456, snap = true)
        assertRect(
            LayoutRect(0.12, 0.234567, 0.345678, 0.456789),
            snappedX!!,
            tolerance = 1e-9,
        )
        val movedY = EditGeometry.transformRect(current, yPct = 33.3333, snap = true)
        assertRect(
            LayoutRect(0.123456, 0.33, 0.345678, 0.456789),
            movedY!!,
            tolerance = 1e-9,
        )
        val movedW = EditGeometry.transformRect(current, wPct = 40.5, snap = true)
        assertRect(
            LayoutRect(0.123456, 0.234567, 0.40, 0.456789),
            movedW!!,
            tolerance = 1e-9,
        )
    }

    @Test
    fun `transform snap on clamps an untouched origin only when an edited size overflows containment`() {
        val current = LayoutRect(0.50, 0.20, 0.40, 0.20)

        // 0.50 + 0.40 fits; growing the width to 70% forces the origin to 0.30.
        val clamped = EditGeometry.transformRect(current, wPct = 70.0, snap = true)
        assertRect(
            LayoutRect(0.30, 0.20, 0.70, 0.20),
            clamped!!,
            tolerance = 1e-9,
        )

        // A fitting edit leaves the untouched origin and height exact.
        val fitting = EditGeometry.transformRect(current, wPct = 45.0, snap = true)
        assertRect(
            LayoutRect(0.50, 0.20, 0.45, 0.20),
            fitting!!,
            tolerance = 1e-9,
        )
    }

    @Test
    fun `transform round-trips to percent and back without snapping`() {
        val rect = LayoutRect(0.125, 0.20, 0.40, 0.638624)
        val percent = EditGeometry.toPercent(rect)
        val roundTripped = EditGeometry.transformRect(
            LayoutRect(0.0, 0.0, 0.02, 0.02),
            percent.x,
            percent.y,
            percent.w,
            percent.h,
            snap = false,
        )
        assertRect(rect, roundTripped!!, tolerance = 1e-9)
    }
}
