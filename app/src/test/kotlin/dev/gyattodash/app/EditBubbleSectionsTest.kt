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
        for (section in BubbleSectionId.entries) {
            assertTrue(section.title.isNotBlank())
        }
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
    fun `state is immutable so a remembered session value persists across panel collapse and page changes`() {
        val session = BubbleSectionState()
        val toggled = session.toggled(gaugePage, BubbleSectionId.Arrange)
        // The original value handed to the composition is untouched; the new
        // value carries the toggle, which is what hoisting one remembered
        // instance above the panel keeps while collapsing, reopening or
        // switching pages.
        assertFalse(session.isExpanded(gaugePage, BubbleSectionId.Arrange))
        assertTrue(toggled.isExpanded(gaugePage, BubbleSectionId.Arrange))
        assertNotEquals(session, toggled)
        // Reading the same state again after a simulated panel reopen or page
        // round-trip still reports the remembered expansion.
        val reopened = toggled.toggled(selectionPage, BubbleSectionId.CopyPaste)
        assertTrue(reopened.isExpanded(gaugePage, BubbleSectionId.Arrange))
        assertTrue(reopened.isExpanded(selectionPage, BubbleSectionId.CopyPaste))
        assertTrue(reopened.isExpanded(gaugePage, BubbleSectionId.Clipboard))
    }

    @Test
    fun `a fresh state resets to defaults for a new session or recovery draft`() {
        // The model has no Saver and is not part of the persisted session; a new
        // composition (leaving/re-entering edit mode or process death) creates
        // a fresh instance that starts from the documented defaults.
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
        assertEquals(BubbleSectionState(), BubbleSectionState())
    }
}
