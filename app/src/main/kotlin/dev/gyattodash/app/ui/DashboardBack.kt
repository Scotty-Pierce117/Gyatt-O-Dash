package dev.gyattodash.app

/**
 * What system Back does while a dashboard is on screen.
 *
 * One route at a time, in this order: settings, an edit sheet, the edit
 * surface itself, then the dashboard — which closes to the library. Only the
 * library screen lets Back finish the activity.
 */
internal enum class DashboardBack {
    /** Close settings and show what was under it. */
    CloseSettings,

    /** Leave the edit surface; the live dash comes back. */
    LeaveEdit,

    /** Close the dashboard and land on the library. */
    CloseDashboard,
}

/**
 * The precedence above as one answer, so the handlers in [DashboardScreen]
 * cannot disagree about it. `null` means an edit sheet owns Back itself: a
 * sheet is a dialog window, so its own dismissal runs and the handlers here
 * stay out of the way.
 */
internal fun dashboardBack(
    editMode: Boolean,
    editSheetOpen: Boolean,
    settingsOpen: Boolean,
): DashboardBack? = when {
    settingsOpen -> DashboardBack.CloseSettings
    editMode && editSheetOpen -> null
    editMode -> DashboardBack.LeaveEdit
    else -> DashboardBack.CloseDashboard
}
