package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure navigation/header contract for the Edit bubble (Spec #150): the Root
 * selection-page entry's visibility, exact labels and target mapping, and the
 * pinned header's Undo/Redo actions and enabled states on every page. Compose
 * layout and scroll wiring are phone-checked; these pin the decisions they
 * consult.
 */
class EditBubbleNavigationTest {

    // -- Root selection-page entry (Spec #150) -------------------------------

    @Test
    fun `root selection entry is hidden with nothing selected`() {
        val hidden = rootSelectionEntry(0)
        assertFalse(hidden.visible)
        assertNull(hidden.targetPage)
        assertEquals("", hidden.label)
        assertEquals(hidden, rootSelectionEntry(-1))
    }

    @Test
    fun `root selection entry labels one selection Gauge actions and opens that page`() {
        val entry = rootSelectionEntry(1)
        assertTrue(entry.visible)
        assertEquals("Gauge actions", entry.label)
        assertEquals(EditBubblePage.GaugeActions, entry.targetPage)
    }

    @Test
    fun `root selection entry labels two or more with the dynamic count and opens Selection`() {
        for (count in listOf(2, 3, 5, 12)) {
            val entry = rootSelectionEntry(count)
            assertTrue(entry.visible)
            assertEquals("Selection \u00B7 $count selected", entry.label)
            assertEquals(EditBubblePage.Selection, entry.targetPage)
        }
    }

    @Test
    fun `root selection entry target matches handle expansion mapping and Back returns to Root`() {
        for (count in 1..5) {
            val entry = rootSelectionEntry(count)
            val target = checkNotNull(entry.targetPage)
            // Same mapping as expanding the handle with this selection.
            assertEquals(EditSelection.pageForSelection(count), target)
            assertEquals(
                target,
                EditMultiSelect.surfaceHandle(
                    EditSurfaceState(selectedKeys = List(count) { "p$it::g$it" }),
                    expanded = true,
                ).bubblePage,
            )
            // Only the shown page changes; normalization keeps it for this count.
            assertEquals(target, EditSelection.normalizePage(target, count))
            // Back's precedence still returns the selection-driven page to Root.
            assertEquals(EditBubblePage.Root, EditSelection.parentOf(target, count))
        }
    }

    // -- Pinned header actions (Spec #150) -----------------------------------

    @Test
    fun `pinned header shows Undo and Redo on every page with enabled states`() {
        val states = listOf(
            EditBubbleUi(canUndo = false, canRedo = false),
            EditBubbleUi(canUndo = true, canRedo = false),
            EditBubbleUi(canUndo = false, canRedo = true),
            EditBubbleUi(canUndo = true, canRedo = true),
        )
        for (page in EditBubblePage.entries) {
            for (ui in states) {
                val header = editBubbleHeaderModel(page, ui)
                assertTrue("$page must pin Undo", header.showsUndo)
                assertTrue("$page must pin Redo", header.showsRedo)
                assertEquals("$page Undo enabled state", ui.canUndo, header.canUndo)
                assertEquals("$page Redo enabled state", ui.canRedo, header.canRedo)
                assertEquals(
                    "$page Back visibility",
                    page != EditBubblePage.Root,
                    header.showsBack,
                )
                val expected = if (page == EditBubblePage.Root) {
                    listOf(BubbleHeaderAction.Undo, BubbleHeaderAction.Redo)
                } else {
                    listOf(
                        BubbleHeaderAction.Back,
                        BubbleHeaderAction.Undo,
                        BubbleHeaderAction.Redo,
                    )
                }
                assertEquals("$page pinned header actions", expected, header.actions)
            }
        }
    }

    @Test
    fun `pinned header titles preserve the page labels for anchored and empty states`() {
        val anchored = EditBubbleUi(selectionCount = 2, anchorName = "Tach")
        assertEquals("Editing Tach", editBubbleHeaderModel(EditBubblePage.Root, anchored).title)
        assertEquals("Editing Tach", editBubbleHeaderModel(EditBubblePage.GaugeActions, anchored).title)
        assertEquals(
            "2 selected \u00B7 anchor Tach",
            editBubbleHeaderModel(EditBubblePage.Selection, anchored).title,
        )
        assertEquals("Transform Tach", editBubbleHeaderModel(EditBubblePage.Transform, anchored).title)
        assertEquals("Paste special", editBubbleHeaderModel(EditBubblePage.PasteSpecial, anchored).title)

        val unanchored = EditBubbleUi(selectionCount = 0, anchorName = null)
        assertEquals("Edit layout", editBubbleHeaderModel(EditBubblePage.Root, unanchored).title)
        assertEquals("Gauge actions", editBubbleHeaderModel(EditBubblePage.GaugeActions, unanchored).title)
        assertEquals(
            "0 selected \u00B7 anchor gauge",
            editBubbleHeaderModel(EditBubblePage.Selection, unanchored).title,
        )
        assertEquals("Transform gauge", editBubbleHeaderModel(EditBubblePage.Transform, unanchored).title)
        assertEquals("Paste special", editBubbleHeaderModel(EditBubblePage.PasteSpecial, unanchored).title)
    }
}
