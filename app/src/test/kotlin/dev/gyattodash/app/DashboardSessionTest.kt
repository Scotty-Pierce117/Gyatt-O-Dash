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
            selectedKey = "p1::g1",
            editorOpen = true,
            groupEditorOpen = true,
            backgroundPageId = "p1",
        )
        assertEquals(live, live.normalized())
    }

    @Test
    fun `a group editor is only restored on top of the gauge editor`() {
        // The group surface is reached from the gauge editor; one without the
        // other is not a state a tap can make.
        val restored = DashboardSession(
            editMode = true,
            selectedKey = "p1::g1",
            groupEditorOpen = true,
        ).normalized()
        assertEquals(DashboardSession(editMode = true, selectedKey = "p1::g1"), restored)
    }

    @Test
    fun `leaving edit drops the edit session but keeps settings`() {
        // Settings hangs off the dashboard chrome, so it lives outside edit.
        val restored = DashboardSession(
            editMode = false,
            selectedKey = "p1::g1",
            editorOpen = true,
            pickerOpen = true,
            backgroundPageId = "p1",
            settingsOpen = true,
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
            selectedKey = "p1::g1",
            pickerOpen = true,
        ).normalized()
        assertEquals(
            DashboardSession(
                editMode = true,
                selectedKey = "p1::g1",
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
            selectedKey = "p1::g1",
            settingsOpen = true,
        ).normalized()
        assertEquals(
            DashboardSession(editMode = true, selectedKey = "p1::g1"),
            restored,
        )
    }

    @Test
    fun `a blank selection is no selection`() {
        val restored = DashboardSession(
            editMode = true,
            selectedKey = "   ",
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
    fun `the palette needs no selection and owns Back while it is open`() {
        // Add gauge is how a from-scratch dash gets its first gauge, so the
        // palette is a sheet over edit with no selection behind it (issue #65).
        val restored = DashboardSession(editMode = true, paletteOpen = true).normalized()
        assertEquals(DashboardSession(editMode = true, paletteOpen = true), restored)
        assertEquals(
            "the palette is a sheet Back must let dismiss",
            true,
            restored.editSheetOpen(surfaceHasSelection = false, backgroundDraft = false),
        )
        // It lives inside edit: leaving edit drops it with no leftover route.
        assertEquals(
            DashboardSession(),
            DashboardSession(editMode = false, paletteOpen = true).normalized(),
        )
        val saved = with(DashboardSession.Saver) { with(bundle) { save(restored) } }
        assertEquals(restored, DashboardSession.Saver.restore(saved!!))
    }

    @Test
    fun `a saved session round-trips through the saver`() {
        val live = DashboardSession(
            editMode = true,
            selectedKey = "p1::g1",
            editorOpen = true,
            groupEditorOpen = true,
            pickerOpen = true,
            backgroundPageId = "p2",
        )
        val saved = with(DashboardSession.Saver) { with(bundle) { save(live) } }
        assertEquals(live, DashboardSession.Saver.restore(saved!!))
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
                    "groupEditorOpen" to "yes",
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
}
