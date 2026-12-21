package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pure frame-rate control rules: the display ceiling, the snap stops, the
 * slider snapping, the displayed value and the text box commit validation.
 */
class FrameRateControlTest {

    @Test
    fun `the floor is 24 fps`() {
        assertEquals(24, FRAME_RATE_MIN)
    }

    @Test
    fun `the ceiling rounds the display refresh rate and falls back to the floor`() {
        assertEquals(60, frameRateCeiling(60f))
        assertEquals(60, frameRateCeiling(59.94f))
        assertEquals(144, frameRateCeiling(144f))
        assertEquals(24, frameRateCeiling(24f))
        assertEquals(24, frameRateCeiling(0f))
        assertEquals(24, frameRateCeiling(-60f))
        assertEquals(24, frameRateCeiling(Float.NaN))
        assertEquals(24, frameRateCeiling(Float.POSITIVE_INFINITY))
    }

    @Test
    fun `stops on a 24 Hz panel collapse to the ceiling alone`() {
        assertEquals(listOf(24), frameRateStops(24))
    }

    @Test
    fun `stops on a 60 Hz panel are filtered to the ceiling without a duplicate`() {
        assertEquals(listOf(24, 30, 50, 60), frameRateStops(60))
    }

    @Test
    fun `stops on a 120 Hz panel end on 120 once`() {
        assertEquals(listOf(24, 30, 50, 60, 90, 120), frameRateStops(120))
    }

    @Test
    fun `stops on a 144 Hz panel end on 144`() {
        assertEquals(listOf(24, 30, 50, 60, 90, 120, 144), frameRateStops(144))
    }

    @Test
    fun `stops between named values end on the display ceiling`() {
        assertEquals(listOf(24, 30, 50, 60, 75), frameRateStops(75))
        assertEquals(listOf(24, 30, 40), frameRateStops(40))
    }

    @Test
    fun `dragging snaps to the nearest stop`() {
        assertEquals(24, snapFrameRate(25.9f, 60))
        assertEquals(30, snapFrameRate(28f, 60))
        assertEquals(50, snapFrameRate(45f, 60))
        assertEquals(60, snapFrameRate(59f, 60))
        assertEquals(60, snapFrameRate(100f, 60))
        assertEquals(24, snapFrameRate(25f, 60))
    }

    @Test
    fun `a tie between two stops snaps to the lower stop`() {
        // 27 is midway between 24 and 30; 40 between 30 and 50.
        assertEquals(24, snapFrameRate(27f, 60))
        assertEquals(30, snapFrameRate(40f, 60))
        // 105 is midway between 90 and 120; 67.5 between 60 and 75.
        assertEquals(90, snapFrameRate(105f, 144))
        assertEquals(60, snapFrameRate(67.5f, 75))
        // Just past the midpoint picks the upper stop.
        assertEquals(30, snapFrameRate(27.1f, 60))
        assertEquals(75, snapFrameRate(67.6f, 75))
    }

    @Test
    fun `snapping on a 24 Hz panel always returns the ceiling`() {
        assertEquals(24, snapFrameRate(24f, 24))
        assertEquals(24, snapFrameRate(60f, 24))
    }

    @Test
    fun `the displayed value is the stored cap or the ceiling for MAX`() {
        assertEquals(144, frameRateDisplayed(null, 144))
        assertEquals(60, frameRateDisplayed(null, 60))
        assertEquals(24, frameRateDisplayed(null, 24))
        assertEquals(60, frameRateDisplayed(60, 144))
    }

    @Test
    fun `a manually entered non-stop value keeps its displayed position`() {
        assertEquals(75, frameRateDisplayed(75, 144))
        assertEquals(45, frameRateDisplayed(45, 60))
    }

    @Test
    fun `a stored value outside the range is clamped for display`() {
        assertEquals(24, frameRateDisplayed(15, 60))
        assertEquals(60, frameRateDisplayed(120, 60))
        assertEquals(144, frameRateDisplayed(165, 144))
    }

    @Test
    fun `the top stop stores null so MAX follows the display`() {
        assertEquals(null, frameRateSettingFor(144, 144))
        assertEquals(null, frameRateSettingFor(60, 60))
        assertEquals(null, frameRateSettingFor(120, 120))
        assertEquals(null, frameRateSettingFor(24, 24))
    }

    @Test
    fun `non-ceiling values store themselves including non-stops`() {
        assertEquals(120, frameRateSettingFor(120, 144))
        assertEquals(24, frameRateSettingFor(24, 60))
        assertEquals(75, frameRateSettingFor(75, 144))
        assertEquals(30, frameRateSettingFor(30, 60))
    }

    @Test
    fun `typing any whole number in range commits including non-stops`() {
        assertEquals(FrameRateCommit.Save(75), commitFrameRateText("75", 144))
        assertEquals(FrameRateCommit.Save(24), commitFrameRateText("24", 60))
        assertEquals(FrameRateCommit.Save(120), commitFrameRateText("120", 144))
        assertEquals(FrameRateCommit.Save(30), commitFrameRateText(" 30 ", 60))
    }

    @Test
    fun `typing the display ceiling stores null`() {
        assertEquals(FrameRateCommit.Save(null), commitFrameRateText("60", 60))
        assertEquals(FrameRateCommit.Save(null), commitFrameRateText("144", 144))
        assertEquals(FrameRateCommit.Save(null), commitFrameRateText("24", 24))
    }

    @Test
    fun `blank non-numeric and decimal text reverts`() {
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("", 60))
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("   ", 60))
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("abc", 60))
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("60fps", 60))
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("59.5", 60))
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("1e2", 60))
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("99999999999999999999", 60))
    }

    @Test
    fun `negative out-of-range and below-floor text reverts`() {
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("-60", 60))
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("+60", 60))
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("0", 60))
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("23", 60))
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("25", 24))
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("61", 60))
        assertEquals(FrameRateCommit.Revert, commitFrameRateText("145", 144))
    }

    @Test
    fun `the stops stay distinct and ascending for every ceiling`() {
        for (maxFps in listOf(24, 30, 40, 50, 60, 75, 90, 120, 144, 240)) {
            val stops = frameRateStops(maxFps)
            assertTrue("stops for $maxFps: $stops", stops == stops.sorted().distinct())
            assertEquals("floor first for $maxFps", FRAME_RATE_MIN, stops.first())
            assertEquals("ceiling last for $maxFps", maxFps, stops.last())
            assertTrue("all stops fit for $maxFps: $stops", stops.all { it <= maxFps })
        }
    }
}
