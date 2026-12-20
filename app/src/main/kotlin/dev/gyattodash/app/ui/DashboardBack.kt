package dev.gyattodash.app

/**
 * What system Back does while a dashboard is on screen.
 *
 * One route at a time, in this order: settings, the unsaved-changes warning,
 * an edit sheet, the expanded Edit bubble's selection-page pop, the expanded
 * bubble's collapse, multi-select mode exit, LeaveEdit, the More sheet, the
 * visible chrome bar, then the dashboard — which closes to the library. Only
 * the library screen lets Back finish the activity.
 */
internal enum class DashboardBack {
    /** Close settings and show what was under it. */
    CloseSettings,

    /**
     * The unsaved-changes warning owns Back, like a sheet: Back answers Stay
     * and leaves the edit surface exactly where it was.
     */
    DismissWarning,

    /**
     * A sub-page of the expanded Edit bubble owns Back: Back returns to its
     * parent page (GaugeActions/Selection to Root) and leaves the selection
     * and edit surface where they were.
     */
    PopBubblePage,

    /**
     * The expanded Edit bubble's Root page owns Back like a sheet (issue
     * #63): Back collapses the panel and leaves the edit surface exactly
     * where it was.
     */
    CollapseBubble,

    /**
     * Multi-select mode owns Back once the Edit bubble is collapsed: Back
     * clears the selection, exits the mode and stays in edit (Spec #140).
     */
    ExitMultiSelect,

    /** Leave the edit surface; the live dash comes back. */
    LeaveEdit,

    /** Close the chrome's More sheet; the revealed chrome stays for the next Back. */
    DismissMore,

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
 *
 * The expanded Edit bubble sits **above** the edit-exit step too (issue #63):
 * a panel on screen takes the first Back as its collapse, the next one leaves
 * edit. An edit sheet still owns Back itself while it is up, and the bubble
 * does not exist outside edit mode.
 *
 * Multi-select mode (Spec #140) sits between the expanded bubble and leaving
 * edit: Back pops/collapses an expanded bubble first, then exits the mode by
 * clearing the selection and staying in edit, and the next Back leaves edit.
 */
internal fun dashboardBack(
    editMode: Boolean,
    editSheetOpen: Boolean,
    settingsOpen: Boolean,
    chromeVisible: Boolean,
    warningOpen: Boolean = false,
    bubbleExpanded: Boolean = false,
    moreOpen: Boolean = false,
    bubblePage: EditBubblePage = EditBubblePage.Root,
    multiSelectMode: Boolean = false,
): DashboardBack? = when {
    settingsOpen -> DashboardBack.CloseSettings
    warningOpen -> DashboardBack.DismissWarning
    editMode && editSheetOpen -> null
    editMode && bubbleExpanded && bubblePage.isSelectionPage -> DashboardBack.PopBubblePage
    editMode && bubbleExpanded -> DashboardBack.CollapseBubble
    editMode && multiSelectMode -> DashboardBack.ExitMultiSelect
    editMode -> DashboardBack.LeaveEdit
    moreOpen -> DashboardBack.DismissMore
    chromeVisible -> DashboardBack.DismissChrome
    else -> DashboardBack.CloseDashboard
}
