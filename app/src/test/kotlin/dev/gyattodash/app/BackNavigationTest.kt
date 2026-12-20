package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * System Back's route on the dashboard surface (issue #46): a plain dashboard
 * closes to the library, a chrome bar a swipe revealed takes the first Back,
 * and the edit and settings routes keep the precedence they already had. An
 * open Edit bubble takes the first Back as its collapse (issue #63). The
 * `BackHandler`s themselves are Compose wiring that only a device can exercise;
 * this pins the one decision they all consult.
 */
class BackNavigationTest {

    @Test
    fun `back on a plain dashboard closes it to the library`() {
        assertEquals(
            "the library is one Back away, not the activity's end",
            DashboardBack.CloseDashboard,
            dashboardBack(
                editMode = false,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
            ),
        )
    }

    @Test
    fun `a visible chrome bar takes the first back and leaves the dash open`() {
        assertEquals(
            DashboardBack.DismissChrome,
            dashboardBack(
                editMode = false,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = true,
            ),
        )
        assertEquals(
            "the second Back closes to the library",
            DashboardBack.CloseDashboard,
            dashboardBack(
                editMode = false,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
            ),
        )
    }

    @Test
    fun `back leaves the edit surface before it leaves the dashboard`() {
        assertEquals(
            DashboardBack.LeaveEdit,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
            ),
        )
        assertEquals(
            "a chrome bar cannot take Back while editing",
            DashboardBack.LeaveEdit,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = true,
            ),
        )
    }

    @Test
    fun `an edit sheet owns back itself`() {
        // The gauge editor, the channel picker, the background sheet and the remap
        // warning are dialog windows: they dismiss themselves and the dashboard
        // must not close under them.
        assertNull(
            dashboardBack(
                editMode = true,
                editSheetOpen = true,
                settingsOpen = false,
                chromeVisible = true,
            ),
        )
    }

    @Test
    fun `settings close before whatever is under them`() {
        assertEquals(
            DashboardBack.CloseSettings,
            dashboardBack(
                editMode = false,
                editSheetOpen = false,
                settingsOpen = true,
                chromeVisible = true,
            ),
        )
        assertEquals(
            DashboardBack.CloseSettings,
            dashboardBack(
                editMode = true,
                editSheetOpen = true,
                settingsOpen = true,
                chromeVisible = false,
            ),
        )
    }

    @Test
    fun `the unsaved warning owns back above the edit exit`() {
        // Issue #62: with a dirty buffer, Done or Back raises Save / Discard /
        // Stay. While the warning is up, Back answers Stay (dismisses the
        // warning) — it must not leave edit or drop the buffer.
        assertEquals(
            DashboardBack.DismissWarning,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                warningOpen = true,
            ),
        )
        assertEquals(
            "the warning outranks a restored sheet too",
            DashboardBack.DismissWarning,
            dashboardBack(
                editMode = true,
                editSheetOpen = true,
                settingsOpen = false,
                chromeVisible = true,
                warningOpen = true,
            ),
        )
        // Settings still owns the first Back: it is a whole surface of its own.
        assertEquals(
            DashboardBack.CloseSettings,
            dashboardBack(
                editMode = true,
                editSheetOpen = true,
                settingsOpen = true,
                chromeVisible = false,
                warningOpen = true,
            ),
        )
    }

    @Test
    fun `an expanded edit bubble owns back above the edit exit`() {
        // Issue #63: the bubble is a sheet while its panel is open — Back
        // closes the panel and leaves the edit surface exactly where it is.
        assertEquals(
            DashboardBack.CollapseBubble,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                bubbleExpanded = true,
            ),
        )
        assertEquals(
            "the next Back leaves edit",
            DashboardBack.LeaveEdit,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                bubbleExpanded = false,
            ),
        )
        assertEquals(
            "the bubble does not exist outside edit mode",
            DashboardBack.CloseDashboard,
            dashboardBack(
                editMode = false,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                bubbleExpanded = true,
            ),
        )
    }

    @Test
    fun `a selection page in the expanded bubble owns back above collapse and exit`() {
        for (page in listOf(
            EditBubblePage.GaugeActions,
            EditBubblePage.Selection,
            EditBubblePage.Transform,
            EditBubblePage.PasteSpecial,
        )) {
            assertEquals(
                "page $page returns to its parent before collapsing",
                DashboardBack.PopBubblePage,
                dashboardBack(
                    editMode = true,
                    editSheetOpen = false,
                    settingsOpen = false,
                    chromeVisible = false,
                    bubbleExpanded = true,
                    bubblePage = page,
                ),
            )
        }
        assertEquals(
            "the Root page still collapses on back",
            DashboardBack.CollapseBubble,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                bubbleExpanded = true,
                bubblePage = EditBubblePage.Root,
            ),
        )
        assertEquals(
            "a collapsed bubble has no page to pop",
            DashboardBack.LeaveEdit,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                bubbleExpanded = false,
                bubblePage = EditBubblePage.GaugeActions,
            ),
        )
    }

    @Test
    fun `sheets, the warning and settings still outrank a bubble page`() {
        assertNull(
            dashboardBack(
                editMode = true,
                editSheetOpen = true,
                settingsOpen = false,
                chromeVisible = false,
                bubbleExpanded = true,
                bubblePage = EditBubblePage.GaugeActions,
            ),
        )
        assertEquals(
            DashboardBack.DismissWarning,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                warningOpen = true,
                bubbleExpanded = true,
                bubblePage = EditBubblePage.Selection,
            ),
        )
        assertEquals(
            DashboardBack.CloseSettings,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = true,
                chromeVisible = false,
                bubbleExpanded = true,
                bubblePage = EditBubblePage.Transform,
            ),
        )
    }

    @Test
    fun `a sheet, the warning and settings all outrank an expanded bubble`() {
        // An edit sheet is a dialog window and dismisses itself.
        assertNull(
            dashboardBack(
                editMode = true,
                editSheetOpen = true,
                settingsOpen = false,
                chromeVisible = false,
                bubbleExpanded = true,
            ),
        )
        assertEquals(
            DashboardBack.DismissWarning,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                warningOpen = true,
                bubbleExpanded = true,
            ),
        )
        assertEquals(
            DashboardBack.CloseSettings,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = true,
                chromeVisible = false,
                bubbleExpanded = true,
            ),
        )
    }

    @Test
    fun `multi-select mode exits on back after the expanded bubble and before leaving edit`() {
        // Spec #140: Back pops/collapses an expanded bubble first, then exits
        // multi-select mode clearing the selection while staying in edit, and
        // the next Back leaves edit.
        assertEquals(
            DashboardBack.ExitMultiSelect,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                bubbleExpanded = false,
                multiSelectMode = true,
            ),
        )
        assertEquals(
            "the next Back leaves edit once the mode has exited",
            DashboardBack.LeaveEdit,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                bubbleExpanded = false,
                multiSelectMode = false,
            ),
        )
        assertEquals(
            "an expanded Root bubble collapses before the mode exit",
            DashboardBack.CollapseBubble,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                bubbleExpanded = true,
                bubblePage = EditBubblePage.Root,
                multiSelectMode = true,
            ),
        )
        assertEquals(
            "an expanded selection page pops before the mode exit",
            DashboardBack.PopBubblePage,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                bubbleExpanded = true,
                bubblePage = EditBubblePage.Selection,
                multiSelectMode = true,
            ),
        )
        assertEquals(
            "multi-select mode does not exist outside edit mode",
            DashboardBack.CloseDashboard,
            dashboardBack(
                editMode = false,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                multiSelectMode = true,
            ),
        )
    }

    @Test
    fun `sheets, the warning and settings still outrank multi-select mode exit`() {
        assertNull(
            dashboardBack(
                editMode = true,
                editSheetOpen = true,
                settingsOpen = false,
                chromeVisible = false,
                multiSelectMode = true,
            ),
        )
        assertEquals(
            DashboardBack.DismissWarning,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                warningOpen = true,
                multiSelectMode = true,
            ),
        )
        assertEquals(
            DashboardBack.CloseSettings,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = true,
                chromeVisible = false,
                multiSelectMode = true,
            ),
        )
    }

    @Test
    fun `without a warning a dirty edit surface still leaves edit on back`() {
        assertEquals(
            DashboardBack.LeaveEdit,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                warningOpen = false,
            ),
        )
    }

    @Test
    fun `a More sheet takes back before the chrome and the dashboard`() {
        // Issue #87: the chrome's More ModalBottomSheet is a top layer over the
        // revealed bar. Back closes the sheet first; the chrome stays up until
        // its own Back or auto-hide, and the dashboard stays open after that.
        assertEquals(
            DashboardBack.DismissMore,
            dashboardBack(
                editMode = false,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = true,
                moreOpen = true,
            ),
        )
        assertEquals(
            "closing the sheet leaves the revealed chrome to the next Back",
            DashboardBack.DismissChrome,
            dashboardBack(
                editMode = false,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = true,
                moreOpen = false,
            ),
        )
    }

    @Test
    fun `settings and edit layers still outrank the More sheet`() {
        assertEquals(
            DashboardBack.CloseSettings,
            dashboardBack(
                editMode = false,
                editSheetOpen = false,
                settingsOpen = true,
                chromeVisible = true,
                moreOpen = true,
            ),
        )
        assertEquals(
            DashboardBack.LeaveEdit,
            dashboardBack(
                editMode = true,
                editSheetOpen = false,
                settingsOpen = false,
                chromeVisible = false,
                moreOpen = true,
            ),
        )
    }

    @Test
    fun `every state without a sheet answers with a route`() {
        for (editMode in listOf(false, true)) {
            for (settingsOpen in listOf(false, true)) {
                for (chromeVisible in listOf(false, true)) {
                    for (bubbleExpanded in listOf(false, true)) {
                        for (multiSelectMode in listOf(false, true)) {
                            assertNotNull(
                                "Back must always have somewhere to go",
                                dashboardBack(
                                    editMode,
                                    editSheetOpen = false,
                                    settingsOpen,
                                    chromeVisible,
                                    bubbleExpanded = bubbleExpanded,
                                    multiSelectMode = multiSelectMode,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `a restored edit sheet that is on screen still owns back`() {
        // The session came back from a save and the rebuilt surface reported
        // the instance: the sheet is drawn, so Back dismisses it.
        val session = DashboardSession(
            editMode = true,
            selectedKeys = listOf("p1::g1"),
            editorOpen = true,
        )
        assertNull(
            dashboardBack(
                editMode = session.editMode,
                editSheetOpen = session.editSheetOpen(
                    surfaceHasSelection = true,
                    backgroundDraft = false,
                ),
                settingsOpen = session.settingsOpen,
                chromeVisible = true,
            ),
        )
    }

    @Test
    fun `a restored sheet the rebuilt surface has not drawn lets back leave edit`() {
        // The key came back, but the WebView has not reported the instance yet
        // — or the document no longer carries it. The sheet is not on screen,
        // so it must not swallow Back and strand the user in edit.
        val session = DashboardSession(
            editMode = true,
            selectedKeys = listOf("p1::gone"),
            editorOpen = true,
            pickerOpen = true,
        )
        assertEquals(
            DashboardBack.LeaveEdit,
            dashboardBack(
                editMode = session.editMode,
                editSheetOpen = session.editSheetOpen(
                    surfaceHasSelection = false,
                    backgroundDraft = false,
                ),
                settingsOpen = session.settingsOpen,
                chromeVisible = false,
            ),
        )
    }

    @Test
    fun `a restored background sheet owns back without a selection`() {
        val session = DashboardSession(editMode = true, backgroundPageId = "p1")
        assertNull(
            dashboardBack(
                editMode = session.editMode,
                editSheetOpen = session.editSheetOpen(
                    surfaceHasSelection = false,
                    backgroundDraft = true,
                ),
                settingsOpen = session.settingsOpen,
                chromeVisible = false,
            ),
        )
    }

    @Test
    fun `a restored settings overlay closes before the dashboard`() {
        val session = DashboardSession(settingsOpen = true)
        assertEquals(
            DashboardBack.CloseSettings,
            dashboardBack(
                editMode = session.editMode,
                editSheetOpen = session.editSheetOpen(false, backgroundDraft = false),
                settingsOpen = session.settingsOpen,
                chromeVisible = true,
            ),
        )
    }
}
