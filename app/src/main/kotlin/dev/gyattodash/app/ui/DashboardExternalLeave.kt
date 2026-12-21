package dev.gyattodash.app

/** How a dashboard answers an external leave request (issue #171). */
internal enum class DashboardExternalLeaveDirective {
    /** A leave request is already awaiting a warning answer, or a non-dirty warning owns it. */
    Ignore,

    /** Viewer or clean edit: leave through the normal close path now. */
    CloseNow,

    /** Dirty edit buffer: raise the existing Save / Discard / Stay warning. */
    PromptUnsaved,

    /** A Save / Discard / Stay warning is already open; remember to leave once resolved. */
    WaitForWarning,
}

/** The three answers on the existing unsaved-changes dialog. */
internal enum class DashboardUnsavedAnswer { Save, Discard, Stay }

/**
 * Pure guard for routing an external Open AI authoring request through the
 * dashboard's deliberate exit guard (issue #62/#171). It never bypasses an
 * open warning, ignores duplicate requests while one is pending, and only
 * completes the leave after Save/Discard succeeds.
 */
internal class DashboardExternalLeaveGuard {
    private var pending: Boolean = false

    val awaitingAnswer: Boolean
        get() = pending

    fun request(
        editMode: Boolean,
        dirty: Boolean,
        warningOpen: Boolean,
    ): DashboardExternalLeaveDirective {
        if (pending) return DashboardExternalLeaveDirective.Ignore
        if (editMode && dirty) {
            pending = true
            return if (warningOpen) {
                DashboardExternalLeaveDirective.WaitForWarning
            } else {
                DashboardExternalLeaveDirective.PromptUnsaved
            }
        }
        if (warningOpen) return DashboardExternalLeaveDirective.Ignore
        return DashboardExternalLeaveDirective.CloseNow
    }

    /** Save/Discard resolved successfully: true means close the dashboard now. */
    fun completeLeave(): Boolean {
        if (!pending) return false
        pending = false
        return true
    }

    /** Stay/dismiss cancelled the request: true means withdraw the external open. */
    fun cancel(): Boolean {
        if (!pending) return false
        pending = false
        return true
    }
}
