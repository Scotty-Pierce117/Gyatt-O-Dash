package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure transitions for gauge selection, the transient multi-select mode and
 * the Edit bubble's expansion/page rules (Spec #140, issue #141). Compose
 * gesture wiring and canvases are phone-checked.
 */
class EditMultiSelectTest {

    @Test
    fun `tapping outside multi-select mode always replaces with the tapped gauge as the single anchor`() {
        // Even tapping an already-selected gauge keeps it as the single selection.
        val same = EditMultiSelect.surfaceTap(
            EditSurfaceState(selectedKeys = listOf("p1::a")),
            "p1::a",
        )
        assertEquals(listOf("p1::a"), same.selectedKeys)
        assertFalse(same.multiSelectMode)

        // A restored multi-selection with the mode off taps down to one gauge.
        val fromMulti = EditMultiSelect.surfaceTap(
            EditSurfaceState(
                selectedKeys = listOf("p1::a", "p1::b"),
                multiSelectMode = false,
            ),
            "p1::b",
        )
        assertEquals(listOf("p1::b"), fromMulti.selectedKeys)
        assertFalse(fromMulti.multiSelectMode)

        // Tapping another gauge while the bubble is open on a selection page
        // replaces the selection; the open bubble follows the new count.
        val openSelectionPage = EditMultiSelect.surfaceTap(
            EditSurfaceState(
                selectedKeys = listOf("p1::a", "p1::b"),
                bubbleExpanded = true,
                bubblePage = EditBubblePage.Selection,
            ),
            "p1::c",
        )
        assertEquals(listOf("p1::c"), openSelectionPage.selectedKeys)
        assertFalse(openSelectionPage.multiSelectMode)
        assertTrue(openSelectionPage.bubbleExpanded)
        assertEquals(EditBubblePage.GaugeActions, openSelectionPage.bubblePage)

        // Tapping the same gauge that is already the single selection still
        // keeps it single and its open Gauge actions page.
        val sameOpen = EditMultiSelect.surfaceTap(
            EditSurfaceState(
                selectedKeys = listOf("p1::a"),
                bubbleExpanded = true,
                bubblePage = EditBubblePage.GaugeActions,
            ),
            "p1::a",
        )
        assertEquals(listOf("p1::a"), sameOpen.selectedKeys)
        assertEquals(EditBubblePage.GaugeActions, sameOpen.bubblePage)
    }

    @Test
    fun `holding outside multi-select mode selects the held anchor enters mode and does not touch the bubble`() {
        val closed = EditMultiSelect.surfaceHold(
            EditSurfaceState(selectedKeys = listOf("p1::old")),
            "p1::held",
        )
        assertEquals(listOf("p1::held"), closed.selectedKeys)
        assertTrue(closed.multiSelectMode)
        assertFalse("closed bubble stays closed", closed.bubbleExpanded)
        assertEquals(EditBubblePage.Root, closed.bubblePage)

        val openRoot = EditMultiSelect.surfaceHold(
            EditSurfaceState(
                bubbleExpanded = true,
                bubblePage = EditBubblePage.Root,
            ),
            "p1::held",
        )
        assertEquals(listOf("p1::held"), openRoot.selectedKeys)
        assertTrue(openRoot.multiSelectMode)
        assertTrue("open bubble stays open", openRoot.bubbleExpanded)
        assertEquals("an open Root stays Root", EditBubblePage.Root, openRoot.bubblePage)

        val openSelectionPage = EditMultiSelect.surfaceHold(
            EditSurfaceState(
                selectedKeys = listOf("p1::a", "p1::b"),
                bubbleExpanded = true,
                bubblePage = EditBubblePage.Selection,
            ),
            "p1::held",
        )
        assertTrue(openSelectionPage.bubbleExpanded)
        assertEquals(EditBubblePage.GaugeActions, openSelectionPage.bubblePage)
    }

    @Test
    fun `inside multi-select mode taps and holds toggle with anchor promotion and last removal exits`() {
        val entered = EditMultiSelect.surfaceHold(
            EditSurfaceState(selectedKeys = listOf("p1::a")),
            "p1::a",
        )
        assertTrue(entered.multiSelectMode)
        assertEquals(listOf("p1::a"), entered.selectedKeys)

        // Add a second gauge: the original anchor stays first.
        val added = EditMultiSelect.surfaceTap(entered, "p1::b")
        assertTrue(added.multiSelectMode)
        assertEquals(listOf("p1::a", "p1::b"), added.selectedKeys)

        // Holding toggles too: removing the anchor promotes the next selected gauge.
        val removedAnchor = EditMultiSelect.surfaceHold(added, "p1::a")
        assertTrue(removedAnchor.multiSelectMode)
        assertEquals(listOf("p1::b"), removedAnchor.selectedKeys)

        // Re-adding appends after the promoted anchor.
        val readded = EditMultiSelect.surfaceTap(removedAnchor, "p1::a")
        assertTrue(readded.multiSelectMode)
        assertEquals(listOf("p1::b", "p1::a"), readded.selectedKeys)

        // Removing the last selected gauge leaves selection empty and exits mode.
        val removedLast = EditMultiSelect.surfaceTap(removedAnchor, "p1::b")
        assertFalse(removedLast.multiSelectMode)
        assertTrue(removedLast.selectedKeys.isEmpty())

        // Holding inside the mode on the last gauge also exits.
        val heldLast = EditMultiSelect.surfaceHold(entered, "p1::a")
        assertFalse(heldLast.multiSelectMode)
        assertTrue(heldLast.selectedKeys.isEmpty())
    }

    @Test
    fun `empty tap clears selection exits mode returns page to Root and keeps bubble expansion`() {
        val open = EditSurfaceState(
            selectedKeys = listOf("p1::a", "p1::b"),
            multiSelectMode = true,
            bubbleExpanded = true,
            bubblePage = EditBubblePage.Selection,
        )
        val afterOpen = EditMultiSelect.surfaceEmptyTap(open)
        assertTrue(afterOpen.selectedKeys.isEmpty())
        assertFalse(afterOpen.multiSelectMode)
        assertTrue("an open bubble stays open", afterOpen.bubbleExpanded)
        assertEquals(EditBubblePage.Root, afterOpen.bubblePage)

        val closed = EditSurfaceState(
            selectedKeys = listOf("p1::a"),
            multiSelectMode = true,
            bubbleExpanded = false,
            bubblePage = EditBubblePage.GaugeActions,
        )
        val afterClosed = EditMultiSelect.surfaceEmptyTap(closed)
        assertTrue(afterClosed.selectedKeys.isEmpty())
        assertFalse(afterClosed.multiSelectMode)
        assertFalse("a closed bubble stays closed", afterClosed.bubbleExpanded)
        assertEquals(EditBubblePage.Root, afterClosed.bubblePage)
    }

    @Test
    fun `handle expand and collapse keep multi-select mode active`() {
        val active = EditSurfaceState(
            selectedKeys = listOf("p1::a", "p1::b"),
            multiSelectMode = true,
            bubbleExpanded = false,
        )
        val expanded = EditMultiSelect.surfaceHandle(active, expanded = true)
        assertTrue(expanded.multiSelectMode)
        assertEquals(listOf("p1::a", "p1::b"), expanded.selectedKeys)
        assertTrue(expanded.bubbleExpanded)
        assertEquals(EditBubblePage.Selection, expanded.bubblePage)

        val collapsed = EditMultiSelect.surfaceHandle(expanded, expanded = false)
        assertTrue(collapsed.multiSelectMode)
        assertEquals(listOf("p1::a", "p1::b"), collapsed.selectedKeys)
        assertFalse(collapsed.bubbleExpanded)
        assertEquals(EditBubblePage.Root, collapsed.bubblePage)

        // Expanding with one gauge opens Gauge actions; with none opens Root.
        assertEquals(
            EditBubblePage.GaugeActions,
            EditMultiSelect.surfaceHandle(
                active.copy(selectedKeys = listOf("p1::a")),
                expanded = true,
            ).bubblePage,
        )
        assertEquals(
            EditBubblePage.Root,
            EditMultiSelect.surfaceHandle(
                active.copy(selectedKeys = emptyList(), multiSelectMode = false),
                expanded = true,
            ).bubblePage,
        )
    }

    @Test
    fun `paste and duplicate select copies open their page and do not enter multi-select mode`() {
        val closed = EditMultiSelect.surfaceAfterCopies(
            EditSurfaceState(bubbleExpanded = false),
            pageId = "p2",
            refs = listOf("copyB", "copyA"),
        )!!
        assertEquals(listOf("p2::copyB", "p2::copyA"), closed.selectedKeys)
        assertFalse("Paste/Duplicate do not enter multi-select mode", closed.multiSelectMode)
        assertTrue("Paste/Duplicate auto-expand the bubble", closed.bubbleExpanded)
        assertEquals(EditBubblePage.Selection, closed.bubblePage)

        val single = EditMultiSelect.surfaceAfterCopies(
            EditSurfaceState(
                bubbleExpanded = true,
                bubblePage = EditBubblePage.Root,
            ),
            pageId = "p1",
            refs = listOf("copyOnly"),
        )!!
        assertEquals(listOf("p1::copyOnly"), single.selectedKeys)
        assertFalse(single.multiSelectMode)
        assertTrue(single.bubbleExpanded)
        assertEquals(EditBubblePage.GaugeActions, single.bubblePage)

        // An already active mode is not a reset boundary for Paste/Duplicate.
        val alreadyActive = EditMultiSelect.surfaceAfterCopies(
            EditSurfaceState(multiSelectMode = true, selectedKeys = listOf("p1::a")),
            pageId = "p1",
            refs = listOf("copyA", "copyB"),
        )!!
        assertTrue(alreadyActive.multiSelectMode)

        assertNull(EditMultiSelect.surfaceAfterCopies(EditSurfaceState(), "p1", emptyList()))
    }

    @Test
    fun `multi-select mode survives in-edit changes and resets on exit target and restore boundaries`() {
        for (boundary in listOf(
            MultiSelectBoundary.PanelChange,
            MultiSelectBoundary.PageChange,
            MultiSelectBoundary.InPlaceRotation,
        )) {
            assertTrue(
                "$boundary keeps an active mode",
                multiSelectModeAfter(boundary, current = true),
            )
            assertFalse(
                "$boundary keeps an inactive mode off",
                multiSelectModeAfter(boundary, current = false),
            )
        }
        for (boundary in listOf(
            MultiSelectBoundary.LeaveEdit,
            MultiSelectBoundary.ReenterEdit,
            MultiSelectBoundary.TargetSwitch,
            MultiSelectBoundary.ProcessDeath,
            MultiSelectBoundary.RecoveryDraft,
            MultiSelectBoundary.ActivityRecreation,
        )) {
            assertFalse(
                "$boundary resets the mode",
                multiSelectModeAfter(boundary, current = true),
            )
            assertFalse(
                "$boundary starts off",
                multiSelectModeAfter(boundary, current = false),
            )
        }
    }

    @Test
    fun `a restored multi-selection starts with mode off so the next tap single-selects`() {
        // Process death / recovery draft / Activity recreation restore only the
        // saved DashboardSession selection and page; the transient mode starts off.
        val saved = DashboardSession(
            editMode = true,
            selectedKeys = listOf("p1::a", "p1::b"),
            bubblePage = EditBubblePage.Selection,
        ).saved()
        assertFalse(saved.keys.any { it.contains("multi", ignoreCase = true) })
        val restored = DashboardSession.fromSaved(saved)
        assertEquals(listOf("p1::a", "p1::b"), restored.selectedKeys)

        val surface = EditSurfaceState(
            selectedKeys = restored.selectedKeys,
            multiSelectMode = multiSelectModeAfter(
                MultiSelectBoundary.ProcessDeath,
                current = true,
            ),
            bubbleExpanded = false,
            bubblePage = restored.bubblePage,
        )
        assertFalse(surface.multiSelectMode)
        val tapped = EditMultiSelect.surfaceTap(surface, "p1::c")
        assertEquals(listOf("p1::c"), tapped.selectedKeys)
        assertFalse(tapped.multiSelectMode)
    }

    @Test
    fun `gauge selection never expands or collapses the bubble and open pages follow the count`() {
        // Closed stays closed through tap, hold, drag and empty tap.
        val closed = EditSurfaceState()
        assertFalse(EditMultiSelect.surfaceTap(closed, "p1::a").bubbleExpanded)
        assertFalse(EditMultiSelect.surfaceHold(closed, "p1::a").bubbleExpanded)
        assertFalse(EditMultiSelect.surfaceDragStart(closed, "p1::a").bubbleExpanded)
        assertFalse(EditMultiSelect.surfaceEmptyTap(closed).bubbleExpanded)

        // Open Root stays Root for tap, hold, drag, toggle and press.
        val root = EditSurfaceState(bubbleExpanded = true, bubblePage = EditBubblePage.Root)
        assertEquals(EditBubblePage.Root, EditMultiSelect.surfaceTap(root, "p1::a").bubblePage)
        assertEquals(EditBubblePage.Root, EditMultiSelect.surfaceHold(root, "p1::a").bubblePage)
        assertEquals(EditBubblePage.Root, EditMultiSelect.surfaceDragStart(root, "p1::a").bubblePage)
        assertTrue(EditMultiSelect.surfaceTap(root, "p1::a").bubbleExpanded)
        // Pressing a gauge no longer collapses an open Root panel.
        val touched = EditMultiSelect.surfaceGaugeTouch(root)
        assertTrue("gauge press must not collapse Root", touched.bubbleExpanded)
        assertEquals(EditBubblePage.Root, touched.bubblePage)

        // An open selection-driven page follows pageForSelection(count) on all
        // gauge selections: Gauge actions for one, Selection for 2+, Root for none.
        for (page in listOf(
            EditBubblePage.GaugeActions,
            EditBubblePage.Selection,
            EditBubblePage.Transform,
            EditBubblePage.PasteSpecial,
        )) {
            val openSingle = EditSurfaceState(
                selectedKeys = listOf("p1::a"),
                bubbleExpanded = true,
                bubblePage = page,
            )
            val afterTap = EditMultiSelect.surfaceTap(openSingle, "p1::b")
            assertTrue(afterTap.bubbleExpanded)
            assertEquals(EditBubblePage.GaugeActions, afterTap.bubblePage)

            val drag = EditMultiSelect.surfaceDragStart(
                EditSurfaceState(
                    selectedKeys = listOf("p1::a", "p1::b"),
                    bubbleExpanded = true,
                    bubblePage = page,
                ),
                "p1::a",
            )
            assertTrue(drag.bubbleExpanded)
            assertEquals(EditBubblePage.GaugeActions, drag.bubblePage)
        }

        // Inside multi-select mode toggling to two gauges opens Selection on an
        // open selection-driven page; toggling back to none returns to Root.
        val inMode = EditSurfaceState(
            selectedKeys = listOf("p1::a"),
            multiSelectMode = true,
            bubbleExpanded = true,
            bubblePage = EditBubblePage.GaugeActions,
        )
        val two = EditMultiSelect.surfaceTap(inMode, "p1::b")
        assertTrue(two.bubbleExpanded)
        assertEquals(EditBubblePage.Selection, two.bubblePage)
        val none = EditMultiSelect.surfaceTap(
            EditSurfaceState(
                selectedKeys = listOf("p1::a"),
                multiSelectMode = true,
                bubbleExpanded = true,
                bubblePage = EditBubblePage.GaugeActions,
            ),
            "p1::a",
        )
        assertFalse(none.multiSelectMode)
        assertTrue(none.bubbleExpanded)
        assertEquals(EditBubblePage.Root, none.bubblePage)

        // Pure bubble rules pin the expansion and page mapping directly.
        assertEquals(
            EditBubbleViewState(expanded = false, page = EditBubblePage.Root),
            EditMultiSelect.bubbleForSelection(false, EditBubblePage.Root, 1),
        )
        assertEquals(
            EditBubbleViewState(expanded = true, page = EditBubblePage.Root),
            EditMultiSelect.bubbleForSelection(true, EditBubblePage.Root, 2),
        )
        assertEquals(
            EditBubbleViewState(expanded = true, page = EditBubblePage.Selection),
            EditMultiSelect.bubbleForSelection(true, EditBubblePage.PasteSpecial, 3),
        )
        assertEquals(
            EditBubblePage.Root,
            EditMultiSelect.bubbleAfterEmptyTap(expanded = true).page,
        )
        assertTrue(EditMultiSelect.bubbleAfterEmptyTap(expanded = true).expanded)
    }

    @Test
    fun `back exit clears the selection exits the mode and stays in the edit surface`() {
        val active = EditSurfaceState(
            selectedKeys = listOf("p1::a", "p1::b"),
            multiSelectMode = true,
            bubbleExpanded = false,
            bubblePage = EditBubblePage.Root,
        )
        val exited = EditMultiSelect.surfaceBackExit(active)
        assertTrue(exited.selectedKeys.isEmpty())
        assertFalse(exited.multiSelectMode)
        assertFalse(exited.bubbleExpanded)
        assertEquals(EditBubblePage.Root, exited.bubblePage)
        assertFalse(EditMultiSelect.emptyTap().multiSelectMode)
        assertTrue(EditMultiSelect.exitMultiSelect().selectedKeys.isEmpty())
    }
}
