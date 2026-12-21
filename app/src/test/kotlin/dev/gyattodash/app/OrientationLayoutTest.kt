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
        assertEquals(4, portrait.composerMaxLines)
        assertEquals(64, portrait.photoChipSizeDp)
    }

    @Test
    fun `authoring chat composer field keeps a 48 dp touch target below the M3 default`() {
        val normal = authoringChatLayoutFor(411f, 891f, imeVisible = false)
        val compact = authoringChatLayoutFor(891f, 411f, imeVisible = true)

        // At least the 48 dp minimum touch target, but shorter than the 56 dp
        // Material 3 TextField default the composer replaces.
        assertTrue(normal.composerFieldMinHeightDp >= 48)
        assertTrue(normal.composerFieldMinHeightDp < 56)
        assertTrue(compact.composerFieldMinHeightDp >= 48)
        assertTrue(compact.composerFieldMinHeightDp < 56)
    }

    @Test
    fun `authoring chat packs the idle composer tighter than the old Material 3 field`() {
        val normal = authoringChatLayoutFor(411f, 891f, imeVisible = false)
        val compact = authoringChatLayoutFor(891f, 411f, imeVisible = true)

        // Before the shorter composer: a 56 dp Material 3 field plus a 4 dp
        // field wrapper on each side (normal only), 4 dp row padding on each
        // side (normal only), and 8 dp / 2 dp surface padding on each side.
        val oldNormalIdleHeightDp = 56 + (4 + 4 + 8) * 2
        val oldCompactIdleHeightDp = 56 + 2 * 2
        fun idleHeightDp(layout: AuthoringChatLayout): Int =
            layout.composerFieldMinHeightDp +
                (layout.composerRowVerticalPaddingDp + layout.composerSurfaceVerticalPaddingDp) * 2

        assertTrue(idleHeightDp(normal) < oldNormalIdleHeightDp)
        assertTrue(idleHeightDp(compact) < oldCompactIdleHeightDp)
        assertTrue(idleHeightDp(compact) < idleHeightDp(normal))

        // Field content padding tighter than Material 3's 16 dp default, and
        // the row/surface chrome trimmed from the old 4/8 dp (normal) values.
        assertTrue(normal.composerFieldVerticalPaddingDp < 16)
        assertTrue(compact.composerFieldVerticalPaddingDp < 16)
        assertTrue(normal.composerRowVerticalPaddingDp < 4)
        assertTrue(compact.composerRowVerticalPaddingDp <= 0)
        assertTrue(normal.composerSurfaceVerticalPaddingDp < 8)
        assertTrue(compact.composerSurfaceVerticalPaddingDp <= 2)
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

    // -- Staged whole-dashboard preview --------------------------------------

    @Test
    fun `staged preview is compact in landscape and short windows`() {
        val landscape = stagedPreviewLayoutFor(891f, 411f, imeVisible = false)
        assertTrue(landscape.compact)
        assertTrue(landscape.showHeader)
        assertTrue(landscape.showCardStatusRow)

        val short = stagedPreviewLayoutFor(800f, 360f, imeVisible = false)
        assertTrue(short.compact)
        assertTrue(short.showHeader)
        assertTrue(short.showCardStatusRow)

        val shortPortrait = stagedPreviewLayoutFor(360f, 400f, imeVisible = false)
        assertTrue(shortPortrait.compact)
    }

    @Test
    fun `staged preview keeps full chrome in portrait`() {
        val portrait = stagedPreviewLayoutFor(411f, 891f, imeVisible = false)
        assertFalse(portrait.compact)
        assertTrue(portrait.showHeader)
        assertTrue(portrait.showCardStatusRow)

        val portraitIme = stagedPreviewLayoutFor(411f, 891f, imeVisible = true)
        assertFalse(portraitIme.compact)
        assertTrue(portraitIme.showHeader)
        assertTrue(portraitIme.showCardStatusRow)
    }

    @Test
    fun `staged preview hides chrome for the landscape keyboard`() {
        val ime = stagedPreviewLayoutFor(891f, 411f, imeVisible = true)
        assertTrue(ime.compact)
        assertFalse(ime.showHeader)
        assertFalse(ime.showCardStatusRow)

        val shortIme = stagedPreviewLayoutFor(800f, 360f, imeVisible = true)
        assertTrue(shortIme.compact)
        assertFalse(shortIme.showHeader)
        assertFalse(shortIme.showCardStatusRow)
    }

    @Test
    fun `staged preview docks the Accept card below the code pane only in compact landscape`() {
        assertTrue(stagedPreviewDocksCard(compact = true, showsCode = true))
        assertFalse(stagedPreviewDocksCard(compact = true, showsCode = false))
        assertFalse(stagedPreviewDocksCard(compact = false, showsCode = true))
        assertFalse(stagedPreviewDocksCard(compact = false, showsCode = false))
    }

    @Test
    fun `read-only staged preview keeps its status row even if IME is reported`() {
        val readOnly = stagedPreviewLayoutFor(
            widthDp = 891f,
            heightDp = 411f,
            imeVisible = true,
            readOnly = true,
        )
        assertTrue(readOnly.compact)
        assertTrue(readOnly.showCardStatusRow)
        assertTrue(readOnly.showHeader)

        // The editable preview still steps aside for the landscape keyboard.
        val editable = stagedPreviewLayoutFor(
            widthDp = 891f,
            heightDp = 411f,
            imeVisible = true,
            readOnly = false,
        )
        assertFalse(editable.showCardStatusRow)
    }

    // -- Dashboard safe insets -----------------------------------------------

    @Test
    fun `dashboard safe insets keep the top inset and take side cutouts`() {
        val insets = dashboardSafeInsetsFor(
            barsTopPx = 24,
            barsLeftPx = 0,
            barsRightPx = 0,
            cutoutTopPx = 0,
            cutoutLeftPx = 40,
            cutoutRightPx = 48,
            density = 2.5f,
        )
        assertEquals(9.6f, insets.topCssPx, 0.001f)
        assertEquals(16f, insets.leftCssPx, 0.001f)
        assertEquals(19.2f, insets.rightCssPx, 0.001f)
    }

    @Test
    fun `dashboard side insets use the larger of bars and cutout`() {
        val insets = dashboardSafeInsetsFor(
            barsTopPx = 30,
            barsLeftPx = 36,
            barsRightPx = 8,
            cutoutTopPx = 48,
            cutoutLeftPx = 20,
            cutoutRightPx = 30,
            density = 2.5f,
        )
        assertEquals(19.2f, insets.topCssPx, 0.001f)
        assertEquals(14.4f, insets.leftCssPx, 0.001f)
        assertEquals(12f, insets.rightCssPx, 0.001f)
    }

    @Test
    fun `dashboard safe insets are zero without density`() {
        val insets = dashboardSafeInsetsFor(
            barsTopPx = 24,
            barsLeftPx = 40,
            barsRightPx = 40,
            cutoutTopPx = 24,
            cutoutLeftPx = 40,
            cutoutRightPx = 40,
            density = 0f,
        )
        assertEquals(DashboardSafeInsets(0f, 0f, 0f), insets)
    }

    // -- Edit bubble panel ----------------------------------------------------

    @Test
    fun `edit bubble panel is bounded to the window between its margins`() {
        assertEquals(2368f, editBubblePanelMaxHeightPx(2400f, 16f), 0.001f)
        assertEquals(379f, editBubblePanelMaxHeightPx(411f, 16f), 0.001f)
        assertEquals(0f, editBubblePanelMaxHeightPx(10f, 16f), 0.001f)
        assertEquals(0f, editBubblePanelMaxHeightPx(0f, 16f), 0.001f)
    }
}
