package dev.gyattodash.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The sheet drag guard's pure decisions: which nested-scroll leftovers are
 * claimed, the pointer-type slop, and when a sheet needs the top safe-drawing
 * inset so the wrapper stays anchored and full-height headers clear the
 * status bar while short sheets stay compact.
 */
class SheetDragGuardTest {

    @Test
    fun `user scroll claims only the vertical leftover`() {
        assertEquals(
            Offset(0f, 12f),
            sheetScrollDragLeftover(Offset(7f, 12f), NestedScrollSource.UserInput),
        )
        assertEquals(
            Offset(0f, -4f),
            sheetScrollDragLeftover(Offset(0f, -4f), NestedScrollSource.UserInput),
        )
    }

    @Test
    fun `side-effect scrolls and horizontal deltas are left alone`() {
        assertEquals(
            Offset.Zero,
            sheetScrollDragLeftover(Offset(7f, 12f), NestedScrollSource.SideEffect),
        )
        assertEquals(
            Offset(0f, 0f),
            sheetScrollDragLeftover(Offset(7f, 0f), NestedScrollSource.UserInput),
        )
    }

    @Test
    fun `post-fling claims only the vertical velocity`() {
        assertEquals(
            Velocity(0f, 240f),
            sheetFlingDragLeftover(Velocity(90f, 240f)),
        )
        assertEquals(
            Velocity(0f, -60f),
            sheetFlingDragLeftover(Velocity(0f, -60f)),
        )
    }

    @Test
    fun `touch and stylus use touch slop while mouse uses the mouse ratio`() {
        assertEquals(18f, sheetPointerSlop(PointerType.Touch, 18f), 1e-6f)
        assertEquals(18f, sheetPointerSlop(PointerType.Stylus, 18f), 1e-6f)
        assertEquals(18f * (0.125f / 18f), sheetPointerSlop(PointerType.Mouse, 18f), 1e-6f)
        assertEquals(72f * (0.125f / 18f), sheetPointerSlop(PointerType.Mouse, 72f), 1e-6f)
    }

    @Test
    fun `short sheets get no top inset while full-height and tall sheets do`() {
        // Short sheet: measured below the available height.
        assertEquals(0, sheetTopInsetPaddingPx(childHeightPx = 300, maxHeightPx = 2000, topInsetPx = 90))
        // A sheet exactly touching the available height (full-height or a
        // long scrollable clipped to it) reserves the inset; one pixel short
        // still clears the status bar without padding.
        assertEquals(90, sheetTopInsetPaddingPx(childHeightPx = 1910, maxHeightPx = 2000, topInsetPx = 90))
        assertEquals(0, sheetTopInsetPaddingPx(childHeightPx = 1909, maxHeightPx = 2000, topInsetPx = 90))
        assertEquals(0, sheetTopInsetPaddingPx(childHeightPx = 1800, maxHeightPx = 2000, topInsetPx = 90))
        // No status bar inset or unbounded parent: no extra padding.
        assertEquals(0, sheetTopInsetPaddingPx(childHeightPx = 1910, maxHeightPx = 2000, topInsetPx = 0))
        assertEquals(
            0,
            sheetTopInsetPaddingPx(childHeightPx = 500, maxHeightPx = Constraints.Infinity, topInsetPx = 90),
        )
    }
}
