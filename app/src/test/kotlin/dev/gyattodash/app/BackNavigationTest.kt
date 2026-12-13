package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * System Back's route on the dashboard surface (issue #46): a plain dashboard
 * closes to the library, a chrome bar a swipe revealed takes the first Back,
 * and the edit and settings routes keep the precedence they already had. The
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
        // Properties, the channel picker, the background sheet and the remap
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
    fun `every state without a sheet answers with a route`() {
        for (editMode in listOf(false, true)) {
            for (settingsOpen in listOf(false, true)) {
                for (chromeVisible in listOf(false, true)) {
                    assertNotNull(
                        "Back must always have somewhere to go",
                        dashboardBack(editMode, editSheetOpen = false, settingsOpen, chromeVisible),
                    )
                }
            }
        }
    }
}
