package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure navigation/header contract for the Edit bubble (Spec #150 and its
 * follow-up): the Root selection-page entry's exact labels and target mapping,
 * the pinned header's Undo/Redo actions and enabled states on every page, and
 * the width-aware single-row/stacked header thresholds that keep every action
 * at 48 dp. Compose layout and scroll wiring are phone-checked; these pin the
 * decisions they consult.
 */
class EditBubbleNavigationTest {

    // -- Root selection-page entry (Spec #150) -------------------------------

    @Test
    fun `root selection entry is hidden with nothing selected`() {
        assertEquals(RootSelectionEntry.Hidden, rootSelectionEntry(0))
        assertEquals(RootSelectionEntry.Hidden, rootSelectionEntry(-1))
    }

    @Test
    fun `root selection entry labels one selection Gauge actions and opens that page`() {
        val entry = rootSelectionEntry(1) as RootSelectionEntry.Visible
        assertEquals("Gauge actions", entry.label)
        assertEquals(EditBubblePage.GaugeActions, entry.targetPage)
    }

    @Test
    fun `root selection entry labels two or more with the dynamic count and opens Selection`() {
        for (count in listOf(2, 3, 5, 12)) {
            val entry = rootSelectionEntry(count) as RootSelectionEntry.Visible
            assertEquals("Selection \u00B7 $count selected", entry.label)
            assertEquals(EditBubblePage.Selection, entry.targetPage)
        }
    }

    @Test
    fun `root selection entry target matches handle expansion mapping and Back returns to Root`() {
        for (count in 1..5) {
            val entry = rootSelectionEntry(count) as RootSelectionEntry.Visible
            val target = entry.targetPage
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
                val header = editBubbleHeaderModel(ui.copy(page = page))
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
        assertEquals("Editing Tach", editBubbleHeaderModel(anchored).title)
        assertEquals(
            "Editing Tach",
            editBubbleHeaderModel(anchored.copy(page = EditBubblePage.GaugeActions)).title,
        )
        assertEquals(
            "2 selected \u00B7 anchor Tach",
            editBubbleHeaderModel(anchored.copy(page = EditBubblePage.Selection)).title,
        )
        assertEquals(
            "Transform Tach",
            editBubbleHeaderModel(anchored.copy(page = EditBubblePage.Transform)).title,
        )
        assertEquals(
            "Paste special",
            editBubbleHeaderModel(anchored.copy(page = EditBubblePage.PasteSpecial)).title,
        )

        val unanchored = EditBubbleUi(selectionCount = 0, anchorName = null)
        assertEquals("Edit layout", editBubbleHeaderModel(unanchored).title)
        assertEquals(
            "Gauge actions",
            editBubbleHeaderModel(unanchored.copy(page = EditBubblePage.GaugeActions)).title,
        )
        assertEquals(
            "0 selected \u00B7 anchor gauge",
            editBubbleHeaderModel(unanchored.copy(page = EditBubblePage.Selection)).title,
        )
        assertEquals(
            "Transform gauge",
            editBubbleHeaderModel(unanchored.copy(page = EditBubblePage.Transform)).title,
        )
        assertEquals(
            "Paste special",
            editBubbleHeaderModel(unanchored.copy(page = EditBubblePage.PasteSpecial)).title,
        )
    }

    // -- Pinned header width-aware layout (Spec #150 follow-up) --------------

    @Test
    fun `pinned header keeps one 48 dp row at the preferred panel width`() {
        val preferred = BUBBLE_PANEL_PREFERRED_WIDTH_DP
        assertEquals(240f, preferred)
        assertEquals(48f, BUBBLE_HEADER_TITLE_MIN_WIDTH_DP)
        assertEquals(48f, BUBBLE_TOUCH_TARGET_DP)
        assertEquals(144f, editBubbleHeaderRequiredWidthDp(showsBack = false))
        assertEquals(192f, editBubbleHeaderRequiredWidthDp(showsBack = true))
        assertEquals(224f, editBubblePanelContentWidthDp(preferred))
        assertEquals(BubbleHeaderLayout.SingleRow, editBubbleHeaderLayout(preferred, showsBack = false))
        assertEquals(BubbleHeaderLayout.SingleRow, editBubbleHeaderLayout(preferred, showsBack = true))
        // The preferred panel reserves the title minimum and every 48 dp button.
        assertTrue(
            editBubblePanelContentWidthDp(preferred) >= editBubbleHeaderRequiredWidthDp(showsBack = false),
        )
        assertTrue(
            editBubblePanelContentWidthDp(preferred) >= editBubbleHeaderRequiredWidthDp(showsBack = true),
        )
    }

    @Test
    fun `pinned header falls back to stacked below each single-row panel threshold`() {
        // Root: 48 dp title minimum + two 48 dp buttons = 144 dp inner (160 dp panel).
        assertEquals(BubbleHeaderLayout.SingleRow, editBubbleHeaderLayout(160f, showsBack = false))
        assertEquals(BubbleHeaderLayout.Stacked, editBubbleHeaderLayout(159.99f, showsBack = false))
        // Subpage: 48 dp Back + 48 dp title minimum + two 48 dp buttons = 192 dp inner
        // (208 dp panel).
        assertEquals(BubbleHeaderLayout.SingleRow, editBubbleHeaderLayout(208f, showsBack = true))
        assertEquals(BubbleHeaderLayout.Stacked, editBubbleHeaderLayout(207.99f, showsBack = true))
    }

    @Test
    fun `nominal panel floor stacks subpage header and keeps every action 48 dp`() {
        val floor = BUBBLE_PANEL_MIN_WIDTH_DP
        val content = editBubblePanelContentWidthDp(floor)
        assertEquals(180f, floor)
        assertEquals(164f, content)
        // Root still fits its title minimum + Undo + Redo in one 48 dp row.
        assertEquals(BubbleHeaderLayout.SingleRow, editBubbleHeaderLayout(floor, showsBack = false))
        assertTrue(
            content >= BUBBLE_HEADER_TITLE_MIN_WIDTH_DP + 2f * BUBBLE_TOUCH_TARGET_DP,
        )
        // A subpage stacks Back/title above Undo/Redo, and both 48 dp buttons fit
        // side by side in the 164 dp stacked FlowRow line.
        assertEquals(BubbleHeaderLayout.Stacked, editBubbleHeaderLayout(floor, showsBack = true))
        assertEquals(2, editBubbleHeaderActionsPerRow(floor))
        assertTrue(content >= 2f * BUBBLE_TOUCH_TARGET_DP)
    }

    @Test
    fun `narrow split-screen panel stacks and wraps each 48 dp action below 96 dp`() {
        val splitPanel = 98f
        val content = editBubblePanelContentWidthDp(splitPanel)
        assertEquals(82f, content)
        assertEquals(BubbleHeaderLayout.Stacked, editBubbleHeaderLayout(splitPanel, showsBack = false))
        assertEquals(BubbleHeaderLayout.Stacked, editBubbleHeaderLayout(splitPanel, showsBack = true))
        // 82 dp inner < 96 dp for two 48 dp buttons: FlowRow puts each button on its
        // own line, and each 48 dp button still fits inside the 82 dp content width.
        assertEquals(1, editBubbleHeaderActionsPerRow(splitPanel))
        assertTrue(content >= BUBBLE_TOUCH_TARGET_DP)
        assertTrue(content < 2f * BUBBLE_TOUCH_TARGET_DP)

        // Inner width 96 dp is the exact two-button threshold (112 dp panel).
        assertEquals(96f, editBubblePanelContentWidthDp(112f))
        assertEquals(2, editBubbleHeaderActionsPerRow(112f))
        assertEquals(1, editBubbleHeaderActionsPerRow(111.99f))
    }
}
