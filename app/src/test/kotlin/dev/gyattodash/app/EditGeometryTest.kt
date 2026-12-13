package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The edit gestures' decisions: 1% snapping, neighbour alignment with guides,
 * corner scaling, pinch scaling and page clamping — no WebView required.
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
}
