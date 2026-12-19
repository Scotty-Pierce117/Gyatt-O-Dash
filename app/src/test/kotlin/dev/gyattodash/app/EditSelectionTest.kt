package dev.gyattodash.app

import dev.gyattodash.decoder.GroupEdits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure decisions behind multi-select, the Edit bubble's page tree and the
 * Transform page's numeric entry: ordered selection toggling with the anchor
 * first, page normalization and parent navigation, and transforming field
 * text. Compose gesture wiring and canvases are phone-checked.
 */
class EditSelectionTest {

    @Test
    fun `toggling appends unselected keys and removes selected ones in order`() {
        val start = listOf("p1::a")
        assertEquals(listOf("p1::a", "p1::b"), EditSelection.toggle(start, "p1::b"))
        // Removing the anchor promotes the next selected key; re-adding appends it.
        val removedAnchor = EditSelection.toggle(listOf("p1::a", "p1::b"), "p1::a")
        assertEquals(listOf("p1::b"), removedAnchor)
        assertEquals(listOf("p1::b", "p1::a"), EditSelection.toggle(removedAnchor, "p1::a"))
        assertEquals(emptyList<String>(), EditSelection.toggle(listOf("p1::a"), "p1::a"))
    }

    @Test
    fun `selection cleaning drops blanks and duplicates while preserving order`() {
        assertEquals(
            listOf("p1::b", "p1::a"),
            EditSelection.clean(listOf(" ", "p1::b", "p1::a", "p1::b", "")),
        )
    }

    @Test
    fun `retaining valid keys keeps every still-present selection in order`() {
        val keys = listOf("p1::a", "p1::b", "p1::c")
        assertEquals(
            listOf("p1::a", "p1::c"),
            EditSelection.retainValid(keys, setOf("p1::c", "p1::a", "p1::gone")),
        )
    }

    @Test
    fun `page for the current selection count is selection-driven`() {
        assertEquals(EditBubblePage.Root, EditSelection.pageForSelection(0))
        assertEquals(EditBubblePage.GaugeActions, EditSelection.pageForSelection(1))
        assertEquals(EditBubblePage.Selection, EditSelection.pageForSelection(2))
        assertEquals(EditBubblePage.Selection, EditSelection.pageForSelection(5))
    }

    @Test
    fun `a single selection helper rejects blanks`() {
        assertEquals(listOf("p1::a"), EditSelection.single("p1::a"))
        assertEquals(emptyList<String>(), EditSelection.single("  "))
    }

    @Test
    fun `bubble pages normalize to the selection count`() {
        // Root stays the global controls page whatever is selected.
        for (count in 0..3) {
            assertEquals(EditBubblePage.Root, EditSelection.normalizePage(EditBubblePage.Root, count))
        }
        // Single pages retreat to Root when the selection vanishes.
        for (page in EditBubblePage.entries) {
            assertEquals(EditBubblePage.Root, EditSelection.normalizePage(page, 0))
        }
        // Single actions/pages follow a multi selection to Selection and back.
        assertEquals(EditBubblePage.GaugeActions, EditSelection.normalizePage(EditBubblePage.GaugeActions, 1))
        assertEquals(EditBubblePage.Selection, EditSelection.normalizePage(EditBubblePage.GaugeActions, 2))
        assertEquals(EditBubblePage.Selection, EditSelection.normalizePage(EditBubblePage.Transform, 2))
        // Paste special serves single and multi targets, so it stays while any is selected.
        assertEquals(EditBubblePage.PasteSpecial, EditSelection.normalizePage(EditBubblePage.PasteSpecial, 1))
        assertEquals(EditBubblePage.PasteSpecial, EditSelection.normalizePage(EditBubblePage.PasteSpecial, 3))
    }

    @Test
    fun `page parents follow the tree`() {
        assertEquals(EditBubblePage.Root, EditSelection.parentOf(EditBubblePage.GaugeActions, 1))
        assertEquals(EditBubblePage.Root, EditSelection.parentOf(EditBubblePage.Selection, 2))
        assertEquals(EditBubblePage.GaugeActions, EditSelection.parentOf(EditBubblePage.Transform, 1))
        assertEquals(EditBubblePage.GaugeActions, EditSelection.parentOf(EditBubblePage.PasteSpecial, 1))
        assertEquals(EditBubblePage.Selection, EditSelection.parentOf(EditBubblePage.PasteSpecial, 2))
    }

    @Test
    fun `replacing a forked gauge ref rewrites only matching selection keys`() {
        assertEquals(
            listOf("p1::new", "p1::keep", "p2::new"),
            EditSelection.replaceRef(
                listOf("p1::old", "p1::keep", "p2::old"),
                oldRef = "old",
                newRef = "new",
            ),
        )
    }

    @Test
    fun `all locked is true only for a non-empty all-locked selection`() {
        assertTrue(EditSelection.allLocked(listOf("p1::a", "p1::b"), setOf("p1::a", "p1::b")))
        assertFalse(EditSelection.allLocked(listOf("p1::a", "p1::b"), setOf("p1::a")))
        assertFalse(EditSelection.allLocked(emptyList(), setOf("p1::a")))
    }

    @Test
    fun `transform formats frame percentages compactly and parses both decimal marks`() {
        assertEquals("12.5", EditTransform.format(12.5))
        assertEquals("0", EditTransform.format(0.0))
        assertEquals("33.333333", EditTransform.format(33.3333333))
        assertEquals(12.5, EditTransform.parse("12.5")!!, 0.0)
        assertEquals(12.5, EditTransform.parse("12,5")!!, 0.0)
        assertEquals(12.5, EditTransform.parse(" 12.5 ")!!, 0.0)
        assertEquals(null, EditTransform.parse(""))
        assertEquals(null, EditTransform.parse("abc"))
        assertEquals(null, EditTransform.parse("Infinity"))
    }

    @Test
    fun `transform apply uses transformRect with the snap toggle and refuses bad input inline`() {
        val current = LayoutRect(0.10, 0.20, 0.30, 0.40)

        assertEquals(
            TransformOutcome.Rect(LayoutRect(0.10, 0.20, 0.30, 0.40)),
            EditTransform.apply(current, "10", "20", "30", "40", snap = true),
        )
        // Blank field keeps the current value.
        assertEquals(
            TransformOutcome.Rect(LayoutRect(0.10, 0.20, 0.50, 0.40)),
            EditTransform.apply(current, "10", "20", "50", "", snap = true),
        )
        // Snap off keeps a sub-1% position; snap on rounds it to the grid.
        assertEquals(
            TransformOutcome.Rect(LayoutRect(0.123, 0.20, 0.30, 0.40)),
            EditTransform.apply(current, "12.3", "20", "30", "40", snap = false),
        )
        assertEquals(
            TransformOutcome.Rect(LayoutRect(0.12, 0.20, 0.30, 0.40)),
            EditTransform.apply(current, "12.3", "20", "30", "40", snap = true),
        )
        // An entered origin past the right edge is pulled back, not thrown.
        assertEquals(
            TransformOutcome.Rect(LayoutRect(0.70, 0.20, 0.30, 0.40)),
            EditTransform.apply(current, "95", "20", "30", "40", snap = true),
        )
        // Bad text and non-positive sizes are refused with a message for the page.
        assertTrue(EditTransform.apply(current, "x", "20", "30", "40", true) is TransformOutcome.Refused)
        assertTrue(EditTransform.apply(current, "10", "20", "0", "40", true) is TransformOutcome.Refused)
        assertTrue(EditTransform.apply(current, "10", "20", "30", "-4", true) is TransformOutcome.Refused)
    }

    @Test
    fun `layout json carries the four stored sides as numbers`() {
        val json = LayoutRect(0.1, 0.2, 0.3, 0.4).toLayoutJson()
        assertEquals(setOf("x", "y", "w", "h"), json.keys)
        assertEquals(0.1, (json["x"] as kotlinx.serialization.json.JsonPrimitive).content.toDouble(), 0.0)
        assertEquals(0.4, (json["h"] as kotlinx.serialization.json.JsonPrimitive).content.toDouble(), 0.0)
    }

    @Test
    fun `unsnapped commit preserves a clean rect and still clamps to the page`() {
        val rect = LayoutRect(0.1234, 0.5678, 0.3333, 0.2222)
        val patch = Overrides().with("page", "gauge", InstanceOverride(layout = rect))

        assertEquals(
            rect,
            patch.normalized(snap = false).patch("page", "gauge")!!.layout,
        )
        // Snapping is still the default: the old path rounds to the 1% grid.
        assertEquals(
            0.12,
            patch.normalized().patch("page", "gauge")!!.layout!!.x,
            1e-9,
        )
        // Even with snapping off a rect past the frame is clamped onto it.
        val clamped = patch
            .with("page", "gauge", InstanceOverride(layout = LayoutRect(0.9, 0.9, 0.3, 0.3)))
            .normalized(snap = false)
            .patch("page", "gauge")!!.layout!!
        assertEquals(0.7, clamped.x, 1e-9)
        assertEquals(0.7, clamped.y, 1e-9)
    }

    @Test
    fun `bubble page labels and group captions are explicit`() {
        assertEquals("Align left", anchorAlignLabel(AnchorAlignCommand.Left))
        assertEquals("Align right", anchorAlignLabel(AnchorAlignCommand.Right))
        assertEquals("Align top", anchorAlignLabel(AnchorAlignCommand.Top))
        assertEquals("Align bottom", anchorAlignLabel(AnchorAlignCommand.Bottom))
        assertEquals("Center vertically", anchorAlignLabel(AnchorAlignCommand.CenterVertically))
        assertEquals("Center horizontally", anchorAlignLabel(AnchorAlignCommand.CenterHorizontally))
        assertEquals("Match width", matchSizeLabel(MatchSize.Width))
        assertEquals("Match height", matchSizeLabel(MatchSize.Height))
        assertEquals("Match size", matchSizeLabel(MatchSize.Size))
        assertEquals("Locked", aspectModeTitle(AspectMode.Locked))
        assertEquals("Height", aspectModeTitle(AspectMode.Height))

        assertEquals(
            "incompatible hint",
            groupCaption(
                GroupEdits.SelectionState(
                    canGroup = false,
                    canUngroup = false,
                    hint = "incompatible hint",
                ),
            ),
        )
        assertEquals(
            "Joins “coolant”",
            groupCaption(
                GroupEdits.SelectionState(
                    canGroup = true,
                    canUngroup = false,
                    anchorGroupId = "coolant",
                ),
            ),
        )
        assertNull(groupCaption(GroupEdits.SelectionState(canGroup = true, canUngroup = false)))
    }

    @Test
    fun `the readout names count locked and snap off without changing the default line`() {
        val rect = LayoutRect(0.30, 0.20, 0.40, 0.30)
        assertEquals("x 30.0  y 20.0  w 40.0  h 30.0", readoutText(rect))
        assertEquals(
            "3 selected  ·  x 30.0  y 20.0  w 40.0  h 30.0  ·  locked  ·  snap off",
            readoutText(rect, count = 3, locked = true, snap = false),
        )
    }
}
