package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The compact Edit bubble's collapsible-section contract (issue #136): which
 * sections each selection-driven page opens with, that a toggle never affects
 * another section or page, and that the in-memory session state starts fresh
 * for a new session/recovery draft rather than persisting across process death.
 */
class EditBubbleSectionsTest {

    private val gaugePage = EditBubblePage.GaugeActions
    private val selectionPage = EditBubblePage.Selection

    @Test
    fun `gauge actions opens Gauge and Clipboard expanded and the rest collapsed`() {
        assertEquals(
            listOf(
                BubbleSectionId.Gauge,
                BubbleSectionId.CopyPaste,
                BubbleSectionId.Clipboard,
                BubbleSectionId.Arrange,
                BubbleSectionId.Placement,
            ),
            EditBubbleSections.specsFor(gaugePage).map { it.id },
        )
        val state = BubbleSectionState()
        assertTrue(state.isExpanded(gaugePage, BubbleSectionId.Gauge))
        assertTrue(state.isExpanded(gaugePage, BubbleSectionId.Clipboard))
        assertFalse(state.isExpanded(gaugePage, BubbleSectionId.CopyPaste))
        assertFalse(state.isExpanded(gaugePage, BubbleSectionId.Arrange))
        assertFalse(state.isExpanded(gaugePage, BubbleSectionId.Placement))
    }

    @Test
    fun `selection opens Align and group plus Clipboard expanded and the rest collapsed`() {
        assertEquals(
            listOf(
                BubbleSectionId.AlignGroup,
                BubbleSectionId.Clipboard,
                BubbleSectionId.CopyPaste,
                BubbleSectionId.Arrange,
                BubbleSectionId.Placement,
            ),
            EditBubbleSections.specsFor(selectionPage).map { it.id },
        )
        val state = BubbleSectionState()
        assertTrue(state.isExpanded(selectionPage, BubbleSectionId.AlignGroup))
        assertTrue(state.isExpanded(selectionPage, BubbleSectionId.Clipboard))
        assertFalse(state.isExpanded(selectionPage, BubbleSectionId.CopyPaste))
        assertFalse(state.isExpanded(selectionPage, BubbleSectionId.Arrange))
        assertFalse(state.isExpanded(selectionPage, BubbleSectionId.Placement))
    }

    @Test
    fun `section titles keep the canonical labels and order`() {
        assertEquals(
            listOf("Gauge", "Copy & paste", "Clipboard", "Arrange", "Placement"),
            EditBubbleSections.specsFor(gaugePage).map { it.id.title },
        )
        assertEquals(
            listOf("Align & group", "Clipboard", "Copy & paste", "Arrange", "Placement"),
            EditBubbleSections.specsFor(selectionPage).map { it.id.title },
        )
    }

    @Test
    fun `uncollapsed pages carry no collapsible sections`() {
        for (page in listOf(
            EditBubblePage.Root,
            EditBubblePage.Transform,
            EditBubblePage.PasteSpecial,
        )) {
            assertTrue("$page has no collapsible sections", EditBubbleSections.specsFor(page).isEmpty())
            for (section in BubbleSectionId.entries) {
                assertNull(EditBubbleSections.specFor(page, section))
                assertFalse(EditBubbleSections.defaultExpanded(page, section))
            }
        }
        // Gauge/Actions own only their own sections; the other page's primary
        // section is not one of them.
        assertNotNull(EditBubbleSections.specFor(gaugePage, BubbleSectionId.Gauge))
        assertNull(EditBubbleSections.specFor(gaugePage, BubbleSectionId.AlignGroup))
        assertNotNull(EditBubbleSections.specFor(selectionPage, BubbleSectionId.AlignGroup))
        assertNull(EditBubbleSections.specFor(selectionPage, BubbleSectionId.Gauge))
    }

    @Test
    fun `sections toggle independently on the same page`() {
        val initial = BubbleSectionState()
        val expandedCopyPaste = initial.toggled(gaugePage, BubbleSectionId.CopyPaste)
        // Only Copy & paste changed; Gauge and Clipboard stay expanded and the
        // other collapsed sections stay collapsed.
        assertTrue(expandedCopyPaste.isExpanded(gaugePage, BubbleSectionId.CopyPaste))
        assertTrue(expandedCopyPaste.isExpanded(gaugePage, BubbleSectionId.Gauge))
        assertTrue(expandedCopyPaste.isExpanded(gaugePage, BubbleSectionId.Clipboard))
        assertFalse(expandedCopyPaste.isExpanded(gaugePage, BubbleSectionId.Arrange))
        assertFalse(expandedCopyPaste.isExpanded(gaugePage, BubbleSectionId.Placement))

        val collapsedGauge = expandedCopyPaste.toggled(gaugePage, BubbleSectionId.Gauge)
        assertFalse(collapsedGauge.isExpanded(gaugePage, BubbleSectionId.Gauge))
        assertTrue(collapsedGauge.isExpanded(gaugePage, BubbleSectionId.CopyPaste))
        assertTrue(collapsedGauge.isExpanded(gaugePage, BubbleSectionId.Clipboard))

        val toggledBack = collapsedGauge.toggled(gaugePage, BubbleSectionId.Gauge)
        for (section in BubbleSectionId.entries) {
            assertEquals(
                "section $section after toggling Gauge back",
                expandedCopyPaste.isExpanded(gaugePage, section),
                toggledBack.isExpanded(gaugePage, section),
            )
        }
        assertTrue(toggledBack.isExpanded(gaugePage, BubbleSectionId.Gauge))
    }

    @Test
    fun `expansion is remembered per page`() {
        val initial = BubbleSectionState()
        // Collapse Clipboard on Gauge actions and expand Copy & paste there.
        val gauge = initial
            .toggled(gaugePage, BubbleSectionId.Clipboard)
            .toggled(gaugePage, BubbleSectionId.CopyPaste)

        // Selection keeps its own defaults for the same section ids.
        assertTrue(gauge.isExpanded(selectionPage, BubbleSectionId.Clipboard))
        assertFalse(gauge.isExpanded(selectionPage, BubbleSectionId.CopyPaste))
        assertTrue(gauge.isExpanded(selectionPage, BubbleSectionId.AlignGroup))

        // Change Selection independently, then switch back and forth.
        val both = gauge.toggled(selectionPage, BubbleSectionId.Clipboard)
        assertFalse(both.isExpanded(selectionPage, BubbleSectionId.Clipboard))
        assertFalse(gauge.isExpanded(gaugePage, BubbleSectionId.Clipboard))
        assertTrue(gauge.isExpanded(gaugePage, BubbleSectionId.CopyPaste))
        // The Gauge-actions overrides remain exactly as set.
        assertFalse(gauge.isExpanded(gaugePage, BubbleSectionId.Clipboard))
        assertTrue(gauge.isExpanded(gaugePage, BubbleSectionId.CopyPaste))
        // And the Selection override does not leak back to Gauge actions.
        assertFalse(both.isExpanded(gaugePage, BubbleSectionId.Clipboard))
        assertTrue(both.isExpanded(gaugePage, BubbleSectionId.CopyPaste))
    }

    @Test
    fun `toggling a section the page does not draw is ignored`() {
        val state = BubbleSectionState()
        assertEquals(state, state.toggled(gaugePage, BubbleSectionId.AlignGroup))
        assertEquals(state, state.toggled(selectionPage, BubbleSectionId.Gauge))
        for (section in BubbleSectionId.entries) {
            assertEquals(state, state.toggled(EditBubblePage.Root, section))
            assertEquals(state, state.toggled(EditBubblePage.Transform, section))
            assertEquals(state, state.toggled(EditBubblePage.PasteSpecial, section))
        }
    }

    @Test
    fun `toggled returns a new state and leaves the previous value unchanged`() {
        val original = BubbleSectionState()
        val toggled = original.toggled(gaugePage, BubbleSectionId.Arrange)
        assertFalse(original.isExpanded(gaugePage, BubbleSectionId.Arrange))
        assertTrue(toggled.isExpanded(gaugePage, BubbleSectionId.Arrange))
        assertNotEquals(original, toggled)
        // A second toggle on another page keeps the first toggle and returns
        // yet another state while leaving `toggled` itself unchanged.
        val next = toggled.toggled(selectionPage, BubbleSectionId.CopyPaste)
        assertTrue(next.isExpanded(gaugePage, BubbleSectionId.Arrange))
        assertTrue(next.isExpanded(selectionPage, BubbleSectionId.CopyPaste))
        assertFalse(toggled.isExpanded(selectionPage, BubbleSectionId.CopyPaste))
    }

    @Test
    fun `a fresh state starts from the documented defaults`() {
        val toggled = BubbleSectionState()
            .toggled(gaugePage, BubbleSectionId.Clipboard)
            .toggled(gaugePage, BubbleSectionId.CopyPaste)
            .toggled(selectionPage, BubbleSectionId.AlignGroup)
        assertFalse(toggled.isExpanded(gaugePage, BubbleSectionId.Clipboard))
        assertTrue(toggled.isExpanded(gaugePage, BubbleSectionId.CopyPaste))
        assertFalse(toggled.isExpanded(selectionPage, BubbleSectionId.AlignGroup))

        val fresh = BubbleSectionState()
        assertTrue(fresh.isExpanded(gaugePage, BubbleSectionId.Clipboard))
        assertFalse(fresh.isExpanded(gaugePage, BubbleSectionId.CopyPaste))
        assertTrue(fresh.isExpanded(selectionPage, BubbleSectionId.AlignGroup))
        assertNotEquals(toggled, fresh)
    }

    // -- Target-aware session model (issue #136 review) -----------------------

    @Test
    fun `target-aware session keeps toggles for the same target across pages and reads`() {
        val session = BubbleSectionSession()
            .toggled("portrait", gaugePage, BubbleSectionId.Clipboard)
            .toggled("portrait", gaugePage, BubbleSectionId.CopyPaste)
            .toggled("portrait", selectionPage, BubbleSectionId.CopyPaste)
        // Every read of the same target sees the same per-page toggles.
        repeat(2) {
            val state = session.stateFor("portrait")
            assertFalse(state.isExpanded(gaugePage, BubbleSectionId.Clipboard))
            assertTrue(state.isExpanded(gaugePage, BubbleSectionId.CopyPaste))
            assertTrue(state.isExpanded(selectionPage, BubbleSectionId.CopyPaste))
            assertTrue(state.isExpanded(selectionPage, BubbleSectionId.Clipboard))
            assertTrue(state.isExpanded(gaugePage, BubbleSectionId.Gauge))
        }
    }

    @Test
    fun `a different target yields fresh defaults and drops prior overrides after toggling`() {
        val landscape = BubbleSectionSession()
            .toggled("landscape", gaugePage, BubbleSectionId.Clipboard)
            .toggled("landscape", gaugePage, BubbleSectionId.CopyPaste)
            .toggled("landscape", selectionPage, BubbleSectionId.AlignGroup)
        // Reading another target before toggling returns fresh defaults.
        val portraitDefaults = landscape.stateFor("portrait")
        assertTrue(portraitDefaults.isExpanded(gaugePage, BubbleSectionId.Clipboard))
        assertFalse(portraitDefaults.isExpanded(gaugePage, BubbleSectionId.CopyPaste))
        assertTrue(portraitDefaults.isExpanded(selectionPage, BubbleSectionId.AlignGroup))

        // Toggling in portrait records portrait's state alone and drops the
        // landscape overrides the session had carried.
        val portrait = landscape.toggled("portrait", gaugePage, BubbleSectionId.CopyPaste)
        val portraitState = portrait.stateFor("portrait")
        assertTrue(portraitState.isExpanded(gaugePage, BubbleSectionId.CopyPaste))
        assertTrue(portraitState.isExpanded(gaugePage, BubbleSectionId.Clipboard))
        assertTrue(portraitState.isExpanded(selectionPage, BubbleSectionId.AlignGroup))
        val landscapeAgain = portrait.stateFor("landscape")
        assertTrue(landscapeAgain.isExpanded(gaugePage, BubbleSectionId.Clipboard))
        assertFalse(landscapeAgain.isExpanded(gaugePage, BubbleSectionId.CopyPaste))
        assertTrue(landscapeAgain.isExpanded(selectionPage, BubbleSectionId.AlignGroup))
    }

    @Test
    fun `returning to a previous target starts from defaults instead of reviving its toggles`() {
        val switched = BubbleSectionSession()
            .toggled("landscape", gaugePage, BubbleSectionId.Gauge)
            .toggled("landscape", gaugePage, BubbleSectionId.Arrange)
            .toggled("portrait", selectionPage, BubbleSectionId.AlignGroup)
        // Landscape was switched away from; reading it now gives defaults.
        val landscapeBack = switched.stateFor("landscape")
        assertTrue(landscapeBack.isExpanded(gaugePage, BubbleSectionId.Gauge))
        assertFalse(landscapeBack.isExpanded(gaugePage, BubbleSectionId.Arrange))
        // Toggling back into landscape starts from defaults, then flips.
        val back = switched.toggled("landscape", gaugePage, BubbleSectionId.Arrange)
        val backState = back.stateFor("landscape")
        assertTrue(backState.isExpanded(gaugePage, BubbleSectionId.Arrange))
        assertTrue(backState.isExpanded(gaugePage, BubbleSectionId.Gauge))
        // The portrait state from the middle of the switch was dropped too.
        assertTrue(back.stateFor("portrait").isExpanded(selectionPage, BubbleSectionId.AlignGroup))
    }

    @Test
    fun `toggling an undrawn section in a session keeps its target and state`() {
        val session = BubbleSectionSession()
            .toggled("landscape", gaugePage, BubbleSectionId.CopyPaste)
        val unchanged = session.toggled("landscape", gaugePage, BubbleSectionId.AlignGroup)
        assertTrue(unchanged.stateFor("landscape").isExpanded(gaugePage, BubbleSectionId.CopyPaste))
    }
}
