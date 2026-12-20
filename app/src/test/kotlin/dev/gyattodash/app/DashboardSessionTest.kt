package dev.gyattodash.app

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The session a recreation restores (`DashboardSession`). The recreate itself
 * is a device behaviour — a headlight day/night switch or a font-scale change —
 * so what is pinned here is the decision: which flags come back, and which are
 * dropped because the screen could never show them.
 */
class DashboardSessionTest {

    private val bundle = object : SaverScope {
        override fun canBeSaved(value: Any): Boolean = true
    }

    @Test
    fun `a recreation brings back edit mode, the selection and its sheets`() {
        val live = DashboardSession(
            editMode = true,
            selectedKeys = listOf("p1::g1"),
            editorOpen = true,
            backgroundPageId = "p1",
        )
        assertEquals(live, live.normalized())
    }

    @Test
    fun `an ordered multi selection restores with its anchor first and closes single-only sheets`() {
        val live = DashboardSession(
            editMode = true,
            selectedKeys = listOf("p1::b", "p1::a"),
            editorOpen = true,
            pickerOpen = true,
            bubblePage = EditBubblePage.Selection,
        )
        val restored = live.normalized()
        assertEquals(listOf("p1::b", "p1::a"), restored.selectedKeys)
        assertEquals("p1::b", restored.selectedKey)
        assertEquals(false, restored.editorOpen)
        assertEquals(false, restored.pickerOpen)
        assertEquals(EditBubblePage.Selection, restored.bubblePage)
    }

    @Test
    fun `selection dedupes and filters blanks while preserving order`() {
        val restored = DashboardSession(
            editMode = true,
            selectedKeys = listOf("  ", "p1::b", "p1::a", "p1::b"),
        ).normalized()
        assertEquals(listOf("p1::b", "p1::a"), restored.selectedKeys)
    }

    @Test
    fun `the bubble page normalizes to the selection that can produce it`() {
        assertEquals(
            EditBubblePage.GaugeActions,
            DashboardSession(
                editMode = true,
                selectedKeys = listOf("p1::a"),
                bubblePage = EditBubblePage.Selection,
            ).normalized().bubblePage,
        )
        assertEquals(
            EditBubblePage.Selection,
            DashboardSession(
                editMode = true,
                selectedKeys = listOf("p1::a", "p1::b"),
                bubblePage = EditBubblePage.GaugeActions,
            ).normalized().bubblePage,
        )
        assertEquals(
            EditBubblePage.Root,
            DashboardSession(
                editMode = true,
                bubblePage = EditBubblePage.Transform,
            ).normalized().bubblePage,
        )
        assertEquals(
            EditBubblePage.Root,
            DashboardSession(
                editMode = false,
                selectedKeys = listOf("p1::a"),
                bubblePage = EditBubblePage.Transform,
            ).normalized().bubblePage,
        )
    }

    @Test
    fun `a legacy saved group editor flag is ignored and never written back`() {
        // Issue #146 removed the nested group editor; a Bundle from an older
        // build carrying its flag restores the plain edit session and the
        // saved map carries no group-editor key.
        val restored = DashboardSession.fromSaved(
            mapOf(
                "editMode" to true,
                "selectedKeys" to listOf("p1::g1"),
                "editorOpen" to true,
                "groupEditorOpen" to true,
            ),
        )
        assertEquals(
            DashboardSession(
                editMode = true,
                selectedKeys = listOf("p1::g1"),
                editorOpen = true,
            ),
            restored,
        )
        assertEquals(false, "groupEditorOpen" in restored.saved())
    }

    @Test
    fun `leaving edit drops the edit session but keeps settings`() {
        // Settings hangs off the dashboard chrome, so it lives outside edit.
        val restored = DashboardSession(
            editMode = false,
            selectedKeys = listOf("p1::g1"),
            editorOpen = true,
            pickerOpen = true,
            backgroundPageId = "p1",
            settingsOpen = true,
            bubblePage = EditBubblePage.Transform,
        ).normalized()
        assertEquals(DashboardSession(settingsOpen = true), restored)
    }

    @Test
    fun `a sheet without a selection is not restored`() {
        val restored = DashboardSession(
            editMode = true,
            editorOpen = true,
            pickerOpen = true,
        ).normalized()
        assertEquals(DashboardSession(editMode = true), restored)
    }

    @Test
    fun `a restored picker brings the gauge editor it covers`() {
        // The picker is opened from the gauge editor, which stays up under
        // it: one without the other is not a state a tap can make.
        val restored = DashboardSession(
            editMode = true,
            selectedKeys = listOf("p1::g1"),
            pickerOpen = true,
        ).normalized()
        assertEquals(
            DashboardSession(
                editMode = true,
                selectedKeys = listOf("p1::g1"),
                editorOpen = true,
                pickerOpen = true,
            ),
            restored,
        )
    }

    @Test
    fun `settings cannot survive on top of the edit surface`() {
        val restored = DashboardSession(
            editMode = true,
            selectedKeys = listOf("p1::g1"),
            settingsOpen = true,
        ).normalized()
        assertEquals(
            DashboardSession(editMode = true, selectedKeys = listOf("p1::g1")),
            restored,
        )
    }

    @Test
    fun `a blank selection is no selection`() {
        val restored = DashboardSession(
            editMode = true,
            selectedKeys = listOf("   "),
            editorOpen = true,
            backgroundPageId = " ",
        ).normalized()
        assertEquals(DashboardSession(editMode = true), restored)
    }

    @Test
    fun `the background sheet needs only the page it was opened on`() {
        val restored = DashboardSession(
            editMode = true,
            backgroundPageId = "p2",
        ).normalized()
        assertEquals(
            DashboardSession(editMode = true, backgroundPageId = "p2"),
            restored,
        )
        assertEquals(
            "a draft the document still carries",
            true,
            restored.editSheetOpen(surfaceHasSelection = false, backgroundDraft = true),
        )
        assertEquals(
            "a page the rebuilt document no longer has",
            false,
            restored.editSheetOpen(surfaceHasSelection = false, backgroundDraft = false),
        )
    }

    @Test
    fun `a saved session round-trips through the saver`() {
        val live = DashboardSession(
            editMode = true,
            selectedKeys = listOf("p1::g1"),
            editorOpen = true,
            pickerOpen = true,
            backgroundPageId = "p2",
        )
        val saved = with(DashboardSession.Saver) { with(bundle) { save(live) } }
        assertEquals(live, DashboardSession.Saver.restore(saved!!))
    }

    @Test
    fun `an ordered selection and bubble page round-trip through the saver`() {
        val live = DashboardSession(
            editMode = true,
            selectedKeys = listOf("p2::b", "p1::a"),
            bubblePage = EditBubblePage.PasteSpecial,
        )
        val saved = with(DashboardSession.Saver) { with(bundle) { save(live) } }
        val restored = checkNotNull(DashboardSession.Saver.restore(saved!!))
        assertEquals(live, restored)
        assertEquals(listOf("p2::b", "p1::a"), restored.selectedKeys)
        assertEquals(EditBubblePage.PasteSpecial, restored.bubblePage)
    }

    @Test
    fun `a session with nothing selected round-trips too`() {
        // The common case saves "no selection"/"no background" as blanks; the
        // restore must read both back as absent, not as a key of "".
        val live = DashboardSession(editMode = true)
        val saved = with(DashboardSession.Saver) { with(bundle) { save(live) } }
        assertEquals(live, DashboardSession.Saver.restore(saved!!))
        assertEquals(DashboardSession.EMPTY, DashboardSession.fromSaved(DashboardSession.EMPTY.saved()))
    }

    @Test
    fun `a saved map from another build restores only what makes sense`() {
        // A Bundle written by a different build must never crash the launch;
        // an unreadable flag is a closed sheet, not a broken screen.
        assertEquals(
            DashboardSession(editMode = true),
            DashboardSession.fromSaved(
                mapOf(
                    "editMode" to true,
                    "selectedKey" to 7,
                    "editorOpen" to "yes",
                    "pickerOpen" to null,
                    "backgroundPageId" to false,
                    "settingsOpen" to true,
                ),
            ),
        )
        assertEquals(
            DashboardSession.EMPTY,
            DashboardSession.fromSaved(
                mapOf("editMode" to "yes", "pickerOpen" to true, "settingsOpen" to 1),
            ),
        )
        assertEquals(DashboardSession.EMPTY, DashboardSession.fromSaved(emptyMap()))
    }

    @Test
    fun `a legacy single-key saved map still restores its selection`() {
        assertEquals(
            DashboardSession(editMode = true, selectedKeys = listOf("p1::g1")),
            DashboardSession.fromSaved(
                mapOf("editMode" to true, "selectedKey" to "p1::g1"),
            ),
        )
    }
}
