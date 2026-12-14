package dev.gyattodash.app

/**
 * What system Back does while a dashboard is on screen.
 *
 * One route at a time, in this order: settings, an edit sheet, the edit
 * surface itself, a visible chrome bar, then the dashboard — which closes to
 * the library. Only the library screen lets Back finish the activity.
 */
internal enum class DashboardBack {
    /** Close settings and show what was under it. */
    CloseSettings,

    /**
     * The unsaved-changes warning owns Back, like a sheet: Back answers Stay
     * and leaves the edit surface exactly where it was.
     */
    DismissWarning,

    /** Leave the edit surface; the live dash comes back. */
    LeaveEdit,

    /** Hide the chrome bar a swipe revealed; the dash stays open. */
    DismissChrome,

    /** Close the dashboard and land on the library. */
    CloseDashboard,
}

/**
 * The precedence above as one answer, so the handlers in [DashboardScreen]
 * cannot disagree about it. `null` means an edit sheet owns Back itself: a
 * sheet is a dialog window, so its own dismissal runs and the handlers here
 * stay out of the way.
 *
 * A chrome bar the user swiped down takes the first Back (so one stray press
 * does not leave the dash), and the next Back closes to the library.
 *
 * The unsaved-changes warning sits **above** the edit-exit step (issue #62):
 * while it is up, Back dismisses the warning (Stay) rather than leaving edit
 * or dropping a dirty buffer.
 */
internal fun dashboardBack(
    editMode: Boolean,
    editSheetOpen: Boolean,
    settingsOpen: Boolean,
    chromeVisible: Boolean,
    warningOpen: Boolean = false,
): DashboardBack? = when {
    settingsOpen -> DashboardBack.CloseSettings
    warningOpen -> DashboardBack.DismissWarning
    editMode && editSheetOpen -> null
    editMode -> DashboardBack.LeaveEdit
    chromeVisible -> DashboardBack.DismissChrome
    else -> DashboardBack.CloseDashboard
}
