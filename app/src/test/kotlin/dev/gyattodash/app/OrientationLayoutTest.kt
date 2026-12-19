package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Portrait/landscape layout decisions across the non-dashboard surfaces
 * (issue #115): which arrangement each surface picks from its window size and
 * the keyboard, pinned off-device so the Compose wiring stays thin.
 */
class OrientationLayoutTest {

    // -- Palette window -------------------------------------------------------

    @Test
    fun `palette keeps the 40-60 split in landscape`() {
        assertEquals(PaletteArrangement.Split, paletteArrangementFor(891f, 411f))
        assertEquals(PaletteArrangement.Split, paletteArrangementFor(800f, 360f))
    }

    @Test
    fun `palette stacks preview above catalogue in portrait`() {
        assertEquals(PaletteArrangement.Stacked, paletteArrangementFor(411f, 891f))
        assertEquals(PaletteArrangement.Stacked, paletteArrangementFor(360f, 800f))
    }

    @Test
    fun `palette treats a square window as portrait`() {
        assertEquals(PaletteArrangement.Stacked, paletteArrangementFor(500f, 500f))
    }

    // -- Two-pane landscape surfaces -----------------------------------------

    @Test
    fun `preview and paste use two panes in phone landscape`() {
        assertTrue(landscapeTwoPaneFor(891f, 411f))
        assertTrue(landscapeTwoPaneFor(800f, 360f))
    }

    @Test
    fun `preview and paste stack in portrait and on narrow windows`() {
        assertFalse(landscapeTwoPaneFor(411f, 891f))
        assertFalse(landscapeTwoPaneFor(500f, 400f))
        assertFalse(landscapeTwoPaneFor(500f, 500f))
    }

    // -- Compact-with-keyboard decisions -------------------------------------

    @Test
    fun `portrait has room with or without the keyboard`() {
        // 411 x 891 dp portrait; even with the keyboard open the height stays
        // well above the compact threshold (or the window is not landscape).
        assertFalse(compactSurfaceFor(411f, 891f, imeVisible = false))
        assertFalse(compactSurfaceFor(411f, 560f, imeVisible = true))
    }

    @Test
    fun `landscape with the keyboard is compact`() {
        assertTrue(compactSurfaceFor(891f, 411f, imeVisible = true))
        assertTrue(compactSurfaceFor(800f, 360f, imeVisible = true))
    }

    @Test
    fun `landscape without the keyboard is not compact unless the height is short`() {
        assertFalse(compactSurfaceFor(891f, 411f, imeVisible = false))
        assertFalse(compactSurfaceFor(800f, 360f, imeVisible = false))
        assertTrue(compactSurfaceFor(800f, 180f, imeVisible = false))
    }

    @Test
    fun `an already short surface is compact in any orientation`() {
        assertTrue(compactSurfaceFor(411f, 280f, imeVisible = false))
        assertTrue(compactSurfaceFor(1400f, 260f, imeVisible = false))
    }

    @Test
    fun `authoring chat keeps the top bar and multi-line composer when there is room`() {
        val portrait = authoringChatLayoutFor(411f, 891f, imeVisible = false)
        assertFalse(portrait.compact)
        assertTrue(portrait.showTopBar)
        assertEquals(6, portrait.composerMaxLines)
        assertEquals(64, portrait.photoChipSizeDp)
    }

    @Test
    fun `authoring chat hides the top bar and caps the composer with the landscape keyboard`() {
        val compact = authoringChatLayoutFor(891f, 411f, imeVisible = true)
        assertTrue(compact.compact)
        assertFalse(compact.showTopBar)
        assertEquals(1, compact.composerMaxLines)
        assertEquals(32, compact.photoChipSizeDp)
    }

    @Test
    fun `wizard headers compact in landscape and stay full in portrait`() {
        assertFalse(wizardCompactHeaderFor(411f, 891f, imeVisible = false))
        assertFalse(wizardCompactHeaderFor(411f, 891f, imeVisible = true))
        assertTrue(wizardCompactHeaderFor(891f, 411f, imeVisible = false))
        assertTrue(wizardCompactHeaderFor(800f, 360f, imeVisible = true))
    }

    // -- Page background preview ---------------------------------------------

    @Test
    fun `background preview keeps its full height on a tall sheet`() {
        assertEquals(150f, backgroundPreviewHeightDp(891f), 0.001f)
        assertEquals(150f, backgroundPreviewHeightDp(600f), 0.001f)
    }

    @Test
    fun `background preview shrinks with the sheet but never below its floor`() {
        assertEquals(411f * 0.3f, backgroundPreviewHeightDp(411f), 0.001f)
        assertEquals(72f, backgroundPreviewHeightDp(180f), 0.001f)
        assertEquals(72f, backgroundPreviewHeightDp(0f), 0.001f)
    }
}
