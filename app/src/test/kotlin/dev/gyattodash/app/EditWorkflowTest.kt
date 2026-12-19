package dev.gyattodash.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure decisions behind the gauge-editing overhaul's UI workflow: lock-aware
 * command enablement, Edit-bubble selection/page history across Undo/Redo,
 * clipboard lifetime boundaries, root Paste targeting, and recovery restore of
 * the saved selection/page.
 */
class EditWorkflowTest {

    @Test
    fun `layout command enablement blocks every moving command for locked gauges`() {
        val none = EditLayoutCommands.of(emptyList(), emptySet())
        assertFalse(none.selectionLocked)
        assertFalse(none.anchorLocked)
        assertFalse(none.canFrameAlign)
        assertFalse(none.canTransform)
        assertFalse(none.canAlignToAnchor)
        assertFalse(none.canMatchSize)
        assertFalse(none.canDistribute)

        val single = EditLayoutCommands.of(listOf("p1::a"), emptySet())
        assertFalse(single.selectionLocked)
        assertFalse(single.anchorLocked)
        assertTrue(single.canFrameAlign)
        assertTrue(single.canTransform)
        assertFalse(single.canAlignToAnchor)
        assertFalse(single.canDistribute)

        val singleLocked = EditLayoutCommands.of(listOf("p1::a"), setOf("p1::a"))
        assertTrue(singleLocked.selectionLocked)
        assertTrue(singleLocked.anchorLocked)
        assertFalse("frame Align is disabled for a locked selection", singleLocked.canFrameAlign)
        assertFalse("Transform fields/Apply/Reset are disabled for a locked anchor", singleLocked.canTransform)
        assertFalse(singleLocked.canMatchSize)
        assertFalse(singleLocked.canAlignToAnchor)
        assertFalse(singleLocked.canDistribute)

        val pair = EditLayoutCommands.of(listOf("p1::a", "p1::b"), emptySet())
        assertTrue(pair.canAlignToAnchor)
        assertTrue(pair.canMatchSize)
        assertFalse(pair.canDistribute)
        assertFalse("Transform is single-selection only", pair.canTransform)

        val tripleOneLocked = EditLayoutCommands.of(
            listOf("p1::a", "p1::b", "p1::c"),
            setOf("p1::b"),
        )
        assertTrue(tripleOneLocked.selectionLocked)
        assertFalse(tripleOneLocked.anchorLocked)
        assertFalse("multi align must not move a locked selection", tripleOneLocked.canAlignToAnchor)
        assertFalse("multi match must not resize a locked selection", tripleOneLocked.canMatchSize)
        assertFalse("distribute must not move a locked selection", tripleOneLocked.canDistribute)

        val triple = EditLayoutCommands.of(
            listOf("p1::a", "p1::b", "p1::c"),
            emptySet(),
        )
        assertTrue(triple.canAlignToAnchor)
        assertTrue(triple.canMatchSize)
        assertTrue(triple.canDistribute)

        assertTrue(EditSelection.anyLocked(listOf("p1::a", "p1::b"), setOf("p1::b")))
        assertFalse(EditSelection.anyLocked(emptyList(), setOf("p1::a")))
    }

    @Test
    fun `selection history mirrors undo redo depth redo clearing and clear`() {
        val history = EditSelectionHistory(maxDepth = 2)
        val s0 = EditSelectionSnapshot(emptyList(), EditBubblePage.Root)
        val s1 = EditSelectionSnapshot(listOf("p1::a"), EditBubblePage.GaugeActions)
        val s2 = EditSelectionSnapshot(listOf("p1::a", "p1::b"), EditBubblePage.Selection)
        val s3 = EditSelectionSnapshot(listOf("p1::b"), EditBubblePage.GaugeActions)
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        history.record(s0)
        history.record(s1)
        history.record(s2)
        assertEquals("depth is bounded like the edit session", 2, history.undoDepth)
        assertFalse(history.canRedo)

        // Undo pops the newest pre-action snapshot and keeps the current one for redo.
        assertEquals(s2, history.undo(s3))
        assertEquals(s1, history.undo(s2))
        assertNull("evicted oldest snapshot is gone", history.undo(s1))
        assertTrue(history.canRedo)
        assertEquals(s2, history.redo(s1))
        assertEquals(s3, history.redo(s2))
        assertNull(history.redo(s3))
        assertTrue(history.canUndo)

        // A new action clears the redo trail.
        assertEquals(s2, history.undo(s3))
        assertTrue(history.canRedo)
        history.record(s1)
        assertFalse(history.canRedo)
        history.clear()
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)
    }

    @Test
    fun `restoring a selection snapshot revalidates keys and normalizes the bubble page`() {
        val pairSelection = EditSelectionSnapshot(
            listOf("p1::a", "p1::b"),
            EditBubblePage.Selection,
        )
        assertEquals(
            pairSelection,
            restoreEditSelection(pairSelection, setOf("p1::a", "p1::b")),
        )
        // Dropping one key normalizes Selection to GaugeActions, keeping order/anchor.
        assertEquals(
            EditSelectionSnapshot(listOf("p1::a"), EditBubblePage.GaugeActions),
            restoreEditSelection(pairSelection, setOf("p1::a")),
        )
        // Vanished selection returns to Root.
        assertEquals(
            EditSelectionSnapshot(emptyList(), EditBubblePage.Root),
            restoreEditSelection(pairSelection, emptySet()),
        )
        val transform = EditSelectionSnapshot(listOf("p1::a", "p1::b"), EditBubblePage.Transform)
        assertEquals(EditBubblePage.Selection, restoreEditSelection(transform, setOf("p1::a", "p1::b")).bubblePage)
        assertEquals(EditBubblePage.Transform, restoreEditSelection(transform, setOf("p1::a")).bubblePage)
        assertEquals(EditBubblePage.Root, restoreEditSelection(transform, emptySet()).bubblePage)
        val pasteSpecial = EditSelectionSnapshot(listOf("p1::a"), EditBubblePage.PasteSpecial)
        assertEquals(
            EditBubblePage.PasteSpecial,
            restoreEditSelection(pasteSpecial, setOf("p1::a")).bubblePage,
        )
        assertEquals(
            EditBubblePage.Root,
            restoreEditSelection(pasteSpecial, emptySet()).bubblePage,
        )
    }

    @Test
    fun `clipboard clears on Save Discard leave edit and dirty switches but a clean switch keeps it`() {
        assertTrue(EditClipboardPolicy.clearsAt(ClipboardBoundary.Save))
        assertTrue(EditClipboardPolicy.clearsAt(ClipboardBoundary.Discard))
        assertTrue(EditClipboardPolicy.clearsAt(ClipboardBoundary.LeaveEdit))
        assertTrue(EditClipboardPolicy.clearsAt(ClipboardBoundary.TargetSwitchSave))
        assertTrue(EditClipboardPolicy.clearsAt(ClipboardBoundary.TargetSwitchDiscard))
        assertFalse(
            "a clean layout-target switch inside edit keeps the clipboards",
            EditClipboardPolicy.clearsAt(ClipboardBoundary.TargetSwitchClean),
        )
    }

    @Test
    fun `root title and paste row copy keep the settled labels`() {
        assertEquals("Edit layout", editBubbleRootTitle(null))
        assertEquals("Editing Tach", editBubbleRootTitle("Tach"))
        assertEquals("Paste gauge", pasteRowLabel(1))
        assertEquals("Paste 2 gauges", pasteRowLabel(2))
        assertEquals("Paste 5 gauges", pasteRowLabel(5))
        assertEquals("Locked placements — unlock to align, match or distribute.", LOCKED_SELECTION_CAPTION)
        assertEquals("Locked placement — unlock to move or resize.", LOCKED_TRANSFORM_CAPTION)
    }

    @Test
    fun `paste target page prefers the selection then the current host page then the first page`() {
        val dash = Json.parseToJsonElement(
            """{"pages":[{"id":"p1","items":[]},{"id":"p2","items":[]}]}""",
        ).jsonObject
        assertEquals("p2", resolvePastePageId("p2", dash, 0))
        assertEquals("p2", resolvePastePageId(null, dash, 1))
        assertEquals("p1", resolvePastePageId(null, dash, 0))
        assertEquals("p1", resolvePastePageId(null, dash, 9))
        assertNull(resolvePastePageId(null, null, 0))
    }

    @Test
    fun `saved DashboardSession selection page and target survive process-death restore`() {
        val live = DashboardSession(
            editMode = true,
            selectedKeys = listOf("p2::b", "p1::a"),
            backgroundPageId = "p2",
            editTarget = "portrait",
            bubblePage = EditBubblePage.Selection,
        )
        // Bundle-style map: the selection comes back as an ArrayList, like a saved Bundle.
        val persisted = live.saved().toMutableMap().apply {
            put("selectedKeys", ArrayList(listOf("p2::b", "p1::a")))
        }
        val restored = DashboardSession.fromSaved(persisted)
        assertEquals(listOf("p2::b", "p1::a"), restored.selectedKeys)
        assertEquals(EditBubblePage.Selection, restored.bubblePage)

        val afterRestore = restoredEditTargetSession(
            restored,
            target = "portrait",
            windowOrientation = "landscape",
        )
        assertTrue(afterRestore.editMode)
        assertEquals("portrait", afterRestore.editTarget)
        assertEquals("portrait", afterRestore.editOrientationLock)
        assertEquals(listOf("p2::b", "p1::a"), afterRestore.selectedKeys)
        assertEquals("p2::b", afterRestore.selectedKey)
        assertEquals(EditBubblePage.Selection, afterRestore.bubblePage)
    }

    @Test
    fun `enterEdit keeps a restored selection and page for a recovered draft and clears a fresh entry`() {
        val previous = DashboardSession(
            editMode = true,
            selectedKeys = listOf("p1::a", "p1::b"),
            editTarget = "portrait",
            bubblePage = EditBubblePage.Transform,
        )
        val recovered = enterEditSession(
            previous = previous,
            target = "landscape",
            windowOrientation = "landscape",
            restoredDraft = true,
        )
        assertTrue(recovered.editMode)
        assertEquals("landscape", recovered.editTarget)
        assertNull(recovered.editOrientationLock)
        assertEquals(listOf("p1::a", "p1::b"), recovered.selectedKeys)
        assertEquals("multi selection normalizes Transform to Selection", EditBubblePage.Selection, recovered.bubblePage)

        val singleRecovered = enterEditSession(
            previous = DashboardSession(
                editMode = true,
                selectedKeys = listOf("p1::a"),
                bubblePage = EditBubblePage.Transform,
            ),
            target = "landscape",
            windowOrientation = "landscape",
            restoredDraft = true,
        )
        assertEquals(listOf("p1::a"), singleRecovered.selectedKeys)
        assertEquals(EditBubblePage.Transform, singleRecovered.bubblePage)

        val fresh = enterEditSession(
            previous = previous,
            target = "landscape",
            windowOrientation = "portrait",
            restoredDraft = false,
        )
        assertTrue(fresh.editMode)
        assertTrue(fresh.selectedKeys.isEmpty())
        assertEquals(EditBubblePage.Root, fresh.bubblePage)
        assertEquals("landscape", fresh.editTarget)
        assertEquals("landscape", fresh.editOrientationLock)

        val recoveredEmpty = enterEditSession(
            previous = DashboardSession.EMPTY,
            target = "portrait",
            windowOrientation = "portrait",
            restoredDraft = true,
        )
        assertNotNull(recoveredEmpty)
        assertTrue(recoveredEmpty.selectedKeys.isEmpty())
        assertEquals(EditBubblePage.Root, recoveredEmpty.bubblePage)
    }

    @Test
    fun `paste or duplicate selects every new copy in order with the first copy as anchor and the matching page`() {
        // Two or more copies: every copy is selected, originals are not, the
        // first copy (source-selection order) is the anchor, and the bubble
        // opens Selection.
        val keys = EditSelection.copyKeys("p2", listOf("copyB", "copyA", "copyC"))
        assertEquals(listOf("p2::copyB", "p2::copyA", "p2::copyC"), keys)
        assertEquals(EditBubblePage.Selection, EditSelection.pageAfterCopies(keys.size))
        val multi = DashboardSession(
            editMode = true,
            selectedKeys = keys,
            bubblePage = EditSelection.pageAfterCopies(keys.size),
        ).normalized()
        assertEquals(keys, multi.selectedKeys)
        assertEquals("p2::copyB", multi.selectedKey)
        assertEquals(EditBubblePage.Selection, multi.bubblePage)

        // One copy: Gauge actions page, first copy anchors.
        val singleKeys = EditSelection.copyKeys("p1", listOf("copyOnly"))
        assertEquals(listOf("p1::copyOnly"), singleKeys)
        assertEquals(EditBubblePage.GaugeActions, EditSelection.pageAfterCopies(singleKeys.size))
        val single = DashboardSession(
            editMode = true,
            selectedKeys = singleKeys,
            bubblePage = EditSelection.pageAfterCopies(singleKeys.size),
        ).normalized()
        assertEquals(singleKeys, single.selectedKeys)
        assertEquals("p1::copyOnly", single.selectedKey)
        assertEquals(EditBubblePage.GaugeActions, single.bubblePage)

        // A stale host report (old placements only) must not drop the freshly
        // pasted copies: revalidation includes the buffered dash's placements.
        val staleHostKeys = listOf("p2::sourceA", "p2::sourceB")
        val bufferedDash = """{"pages":[{"id":"p2","items":[
            {"gauge_ref":"sourceA","layout":{"x":0,"y":0,"w":0.2,"h":0.2}},
            {"gauge_ref":"sourceB","layout":{"x":0.3,"y":0,"w":0.2,"h":0.2}},
            {"gauge_ref":"copyB","layout":{"x":0.06,"y":0.06,"w":0.2,"h":0.2}},
            {"gauge_ref":"copyA","layout":{"x":0.36,"y":0.06,"w":0.2,"h":0.2}}
        ]}]}"""
        val present = dev.gyattodash.decoder.DocumentStore.placementKeysIn(bufferedDash) + staleHostKeys
        assertEquals(
            listOf("p2::copyB", "p2::copyA"),
            EditSelection.retainValid(listOf("p2::copyB", "p2::copyA"), present),
        )
    }
}
