package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Adversarial geometry edge cases: snap-off invariants, extreme rects and numeric transform input. */
class EditGeometryAdversarialTest {

    private fun assertRect(expected: LayoutRect, actual: LayoutRect, tolerance: Double = 1e-6) {
        assertEquals("x", expected.x, actual.x, tolerance)
        assertEquals("y", expected.y, actual.y, tolerance)
        assertEquals("w", expected.w, actual.w, tolerance)
        assertEquals("h", expected.h, actual.h, tolerance)
    }

    private fun assertContained(rect: LayoutRect, message: String = "") {
        val values = listOf(rect.x, rect.y, rect.w, rect.h)
        assertTrue("$message non-finite: $rect", values.all { it.isFinite() })
        assertTrue("$message off-frame: $rect", rect.x >= 0.0 && rect.y >= 0.0)
        assertTrue("$message off-frame: $rect", rect.x + rect.w <= 1.0 + 1e-9)
        assertTrue("$message off-frame: $rect", rect.y + rect.h <= 1.0 + 1e-9)
    }

    @Test
    fun `nonfinite resize deltas stay finite with snap off and on`() {
        val start = LayoutRect(0.10, 0.10, 0.20, 0.20)
        val nanX = EditGeometry.resize(
            start, Corner.BottomRight, Double.NaN, 0.03, AspectMode.Free, snap = false,
        )
        assertRect(LayoutRect(0.10, 0.10, 0.20, 0.23), nanX)

        for (dx in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            for (dy in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
                for (mode in AspectMode.values()) {
                    for (corner in Corner.values()) {
                        for (snap in listOf(true, false)) {
                            val rect = EditGeometry.resize(start, corner, dx, dy, mode, snap)
                            assertContained(rect, "dx=$dx dy=$dy $mode $corner snap=$snap")
                        }
                    }
                }
            }
        }
        val locked = EditGeometry.resize(
            start, Corner.BottomRight, Double.NaN, Double.NaN, AspectMode.Locked, snap = false,
        )
        assertRect(start, locked)
        for (factor in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            for (mode in AspectMode.values()) {
                for (snap in listOf(true, false)) {
                    val scaled = EditGeometry.scaleBy(start, factor, mode, snap)
                    assertContained(scaled, "factor=$factor $mode snap=$snap")
                }
            }
        }
        val scaled = EditGeometry.scaleBy(start, Double.NaN, AspectMode.Free, snap = false)
        assertRect(start, scaled)

        for (snap in listOf(true, false)) {
            for (dx in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
                for (dy in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
                    val moved = EditGeometry.move(start, dx, dy, snap = snap)
                    assertRect(start, moved.rect)
                    assertEquals(Guides(), moved.guides)
                }
            }
        }
    }

    @Test
    fun `snap off resize keeps ratio floor and anchor for off-grid shaped drags`() {
        val start = LayoutRect(0.10, 0.10, 0.30, 410.0 / 1000.0 * 0.25) // 0.1025
        val grown = EditGeometry.resize(
            start, Corner.BottomRight, 0.123456, 0.0, AspectMode.Locked, snap = false,
        )
        assertEquals(0.10, grown.x, 1e-6)
        assertEquals(0.10, grown.y, 1e-6)
        assertEquals(0.423456, grown.w, 1e-6)
        assertEquals(start.w / start.h, grown.w / grown.h, 1e-5)
        assertContained(grown)

        val floored = EditGeometry.resize(
            start, Corner.TopLeft, 1.0, 1.0, AspectMode.Locked, snap = false,
        )
        assertEquals(start.w / start.h, floored.w / floored.h, 1e-4)
        assertTrue(floored.w >= EditGeometry.MIN_SIDE - 1e-9)
        assertTrue(floored.h >= EditGeometry.MIN_SIDE - 1e-9)
        assertContained(floored)
    }

    @Test
    fun `align to anchor and match size contain extreme oversized rects without resizing`() {
        val wideAnchor = LayoutRect(0.95, -0.20, 0.30, 0.40)
        val target = LayoutRect(0.50, 0.50, 0.20, 0.10)
        for (command in AnchorAlignCommand.values()) {
            val aligned = EditGeometry.alignToAnchor(wideAnchor, target, command)
            assertEquals(command.name, 0.20, aligned.w, 1e-9)
            assertEquals(command.name, 0.10, aligned.h, 1e-9)
            assertContained(aligned, command.name)
        }
        assertRect(LayoutRect(0.80, 0.50, 0.20, 0.10), EditGeometry.alignToAnchor(wideAnchor, target, AnchorAlignCommand.Left))
        assertRect(LayoutRect(0.80, 0.50, 0.20, 0.10), EditGeometry.alignToAnchor(wideAnchor, target, AnchorAlignCommand.Right))
        assertRect(LayoutRect(0.80, 0.50, 0.20, 0.10), EditGeometry.alignToAnchor(wideAnchor, target, AnchorAlignCommand.CenterVertically))
        assertRect(LayoutRect(0.50, 0.0, 0.20, 0.10), EditGeometry.alignToAnchor(wideAnchor, target, AnchorAlignCommand.Top))
        assertRect(LayoutRect(0.50, 0.10, 0.20, 0.10), EditGeometry.alignToAnchor(wideAnchor, target, AnchorAlignCommand.Bottom))
        assertRect(LayoutRect(0.50, 0.0, 0.20, 0.10), EditGeometry.alignToAnchor(wideAnchor, target, AnchorAlignCommand.CenterHorizontally))

        val widerThanFrame = LayoutRect(0.10, 0.20, 1.50, 0.15)
        val before = widerThanFrame
        val matched = EditGeometry.matchSize(widerThanFrame, target, MatchSize.Size)
        assertEquals(1.50, matched.w, 1e-9)
        assertEquals(0.15, matched.h, 1e-9)
        assertEquals(0.0, matched.x, 1e-9)
        assertEquals(0.50, matched.y, 1e-9)
        assertRect(before, widerThanFrame, 1e-9)

        val corner = LayoutRect(-0.40, 1.20, 0.10, 0.10)
        val widthOnly = EditGeometry.matchSize(LayoutRect(0.0, 0.0, 0.60, 0.40), corner, MatchSize.Width)
        assertRect(LayoutRect(0.0, 0.90, 0.60, 0.10), widthOnly, 1e-9)
    }

    @Test
    fun `distribute five overlapping gauges gives equal negative gaps and clamps raw off-frame positions`() {
        val first = LayoutRect(0.00, 0.10, 0.50, 0.10)
        val iA = LayoutRect(0.30, 0.20, 0.10, 0.12)
        val iB = LayoutRect(0.34, 0.30, 0.10, 0.14)
        val iC = LayoutRect(0.38, 0.40, 0.10, 0.16)
        val last = LayoutRect(0.24, 0.50, 0.50, 0.18)
        val result = EditGeometry.distribute(listOf(last, iC, first, iB, iA), horizontal = true)
        assertEquals(5, result.size)
        // Input order preserved and the outer pair are untouched.
        assertRect(last, result[0])
        assertRect(first, result[2])
        assertRect(LayoutRect(0.28, 0.40, 0.10, 0.16), result[1])
        assertRect(LayoutRect(0.32, 0.30, 0.10, 0.14), result[3])
        assertRect(LayoutRect(0.36, 0.20, 0.10, 0.12), result[4])
        // Equal -0.14 gap between each consecutive pair in spatial order.
        assertEquals(-0.14, result[4].x - first.right, 1e-9)
        assertEquals(-0.14, result[3].x - result[4].right, 1e-9)
        assertEquals(-0.14, result[1].x - result[3].right, 1e-9)
        assertEquals(-0.14, last.x - result[1].right, 1e-9)
        // Widths and the other axis are untouched.
        for (i in result.indices) {
            val original = listOf(last, iC, first, iB, iA)[i]
            assertEquals(original.w, result[i].w, 1e-9)
            assertEquals(original.h, result[i].h, 1e-9)
            assertEquals(original.y, result[i].y, 1e-9)
        }

        // A wide interior goal whose raw position is negative clamps to x=0.
        val outerFirst = LayoutRect(0.00, 0.10, 0.10, 0.10)
        val middle = LayoutRect(-0.35, 0.20, 0.90, 0.10)
        val outerLast = LayoutRect(0.10, 0.30, 0.10, 0.10)
        val clamped = EditGeometry.distribute(listOf(outerFirst, middle, outerLast), horizontal = true)
        assertRect(outerFirst, clamped[0])
        assertRect(LayoutRect(0.0, 0.20, 0.90, 0.10), clamped[1])
        assertRect(outerLast, clamped[2])
    }

    @Test
    fun `transform clamps negative and huge percent entry and refuses all invalid fields`() {
        val current = LayoutRect(0.10, 0.10, 0.20, 0.20)
        assertRect(
            LayoutRect(0.0, 0.0, 0.20, 0.20),
            EditGeometry.transformRect(current, xPct = -50.0, yPct = -0.01, snap = true)!!,
        )
        val huge = EditGeometry.transformRect(
            current,
            xPct = 1e300,
            yPct = Double.MAX_VALUE,
            wPct = Double.MAX_VALUE,
            hPct = 1e300,
            snap = false,
        )!!
        assertRect(LayoutRect(0.0, 0.0, 1.0, 1.0), huge, 1e-9)
        val hugeSnapped = EditGeometry.transformRect(
            current,
            xPct = 1e300,
            yPct = Double.MAX_VALUE,
            wPct = Double.MAX_VALUE,
            hPct = 1e300,
            snap = true,
        )!!
        assertRect(LayoutRect(0.0, 0.0, 1.0, 1.0), hugeSnapped, 1e-9)
        val tiny = EditGeometry.transformRect(current, wPct = 1e-300, hPct = 0.0000001, snap = false)!!
        assertEquals(0.02, tiny.w, 0.0)
        assertEquals(0.02, tiny.h, 0.0)

        val invalid: List<() -> LayoutRect?> = listOf(
            { EditGeometry.transformRect(current, xPct = Double.NEGATIVE_INFINITY) },
            { EditGeometry.transformRect(current, xPct = Double.NaN, wPct = 20.0) },
            { EditGeometry.transformRect(current, yPct = Double.NaN) },
            { EditGeometry.transformRect(current, yPct = Double.POSITIVE_INFINITY, hPct = 20.0) },
            { EditGeometry.transformRect(current, wPct = 0.0, xPct = 10.0) },
            { EditGeometry.transformRect(current, wPct = -1e-9) },
            { EditGeometry.transformRect(current, wPct = Double.NaN) },
            { EditGeometry.transformRect(current, wPct = Double.NEGATIVE_INFINITY) },
            { EditGeometry.transformRect(current, hPct = 0.0, yPct = 10.0) },
            { EditGeometry.transformRect(current, hPct = -0.0001) },
            { EditGeometry.transformRect(current, hPct = Double.NaN) },
            { EditGeometry.transformRect(current, hPct = Double.POSITIVE_INFINITY) },
        )
        invalid.forEachIndexed { index, call ->
            assertNull("invalid case $index", call())
        }
        assertEquals(current, current.copy())
    }

    @Test
    fun `percent conversion round trips six-decimal stored rects and cleans negative zero`() {
        val rects = listOf(
            LayoutRect(0.0, 0.0, 0.02, 0.02),
            LayoutRect(0.123456, 0.234567, 0.333333, 0.456789),
            LayoutRect(0.98, 0.98, 0.02, 0.02),
            LayoutRect(0.005, 0.015, 0.125, 0.255),
            LayoutRect(0.979999, 0.979998, 0.02, 0.02),
        )
        for (rect in rects) {
            val percent = EditGeometry.toPercent(rect)
            assertEquals(rect.x * 100.0, percent.x, 1e-6)
            assertEquals(rect.y * 100.0, percent.y, 1e-6)
            assertEquals(rect.w * 100.0, percent.w, 1e-6)
            assertEquals(rect.h * 100.0, percent.h, 1e-6)
            val back = EditGeometry.transformRect(
                LayoutRect(0.0, 0.0, 0.02, 0.02),
                percent.x,
                percent.y,
                percent.w,
                percent.h,
                snap = false,
            )!!
            assertRect(rect, back, 1e-9)
        }
        val negativeZero = EditGeometry.toPercent(LayoutRect(-0.0, 0.0, 0.0, 1.0))
        assertEquals(0.0, negativeZero.x, 0.0)
        assertEquals("0.0", negativeZero.x.toString())
        assertEquals(100.0, negativeZero.h, 0.0)
    }
}
