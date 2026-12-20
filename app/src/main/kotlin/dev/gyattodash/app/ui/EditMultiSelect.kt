package dev.gyattodash.app

/**
 * Pure transitions for gauge selection, the transient multi-select mode and
 * the Edit bubble's expansion/page (Spec #140, issue #141).
 *
 * Selection is the ordered `pageId::gaugeRef` list whose first key is the
 * anchor. Outside multi-select mode a tap or hold replaces the selection with
 * that one gauge; a hold turns the mode on with that gauge as the anchor and
 * a tap keeps the mode off. Inside the mode taps and holds toggle using
 * [EditSelection]'s anchor rules, and removing the last selected gauge ends
 * the mode. Dragging a gauge selects it singly for the gesture and leaves an
 * active mode on. Gauge selection never expands or collapses the Edit bubble:
 * closed stays closed, an open Root stays Root, and an open selection-driven
 * page follows [EditSelection.pageForSelection].
 */
internal data class EditSurfaceState(
    val selectedKeys: List<String> = emptyList(),
    val multiSelectMode: Boolean = false,
    val bubbleExpanded: Boolean = false,
    val bubblePage: EditBubblePage = EditBubblePage.Root,
)

/**
 * Edit-surface lifetime boundaries that reset the transient multi-select mode
 * in production. Panel/page changes are not boundaries: the transition
 * helpers below carry the mode through handle expand/collapse and selection
 * changes, and the mode is never in [DashboardSession], so process death, a
 * recovery draft or a recreated Activity necessarily starts with it off.
 */
internal enum class MultiSelectBoundary {
    LeaveEdit,
    ReenterEdit,
    TargetSwitch,
}

/** The mode's value after [boundary], given whether it was [current]ly active. */
internal fun multiSelectModeAfter(boundary: MultiSelectBoundary, current: Boolean): Boolean =
    when (boundary) {
        MultiSelectBoundary.LeaveEdit,
        MultiSelectBoundary.ReenterEdit,
        MultiSelectBoundary.TargetSwitch -> false
    }

internal object EditMultiSelect {

    /** Keeps an active mode only while some gauge remains selected. */
    fun modeRetained(selected: List<String>, multiSelectMode: Boolean): Boolean =
        multiSelectMode && EditSelection.clean(selected).isNotEmpty()

    /**
     * Gauge-body tap: outside multi-select mode the tapped gauge replaces the
     * selection as the single anchor and the mode stays off; inside the mode
     * it toggles. Toggling the last selected gauge out leaves the selection
     * empty and exits the mode.
     */
    fun surfaceTap(surface: EditSurfaceState, key: String): EditSurfaceState {
        val current = EditSelection.clean(surface.selectedKeys)
        val next: List<String>
        val mode: Boolean
        if (!surface.multiSelectMode) {
            next = EditSelection.single(key)
            mode = false
        } else {
            next = EditSelection.toggle(current, key)
            mode = next.isNotEmpty()
        }
        return surface.copy(
            selectedKeys = next,
            multiSelectMode = mode,
            bubblePage = selectionPage(surface, next.size),
        )
    }

    /**
     * Gauge-body hold: outside multi-select mode it replaces the selection
     * with that gauge (the anchor) and enters the mode; inside the mode it
     * toggles like a tap, exiting when the last selected gauge is removed.
     */
    fun surfaceHold(surface: EditSurfaceState, key: String): EditSurfaceState {
        if (surface.multiSelectMode) return surfaceTap(surface, key)
        val next = EditSelection.single(key)
        return surface.copy(
            selectedKeys = next,
            multiSelectMode = next.isNotEmpty(),
            bubblePage = selectionPage(surface, next.size),
        )
    }

    /**
     * Dragging a gauge still selects it singly for that gesture: outside the
     * mode it stays off, while an active mode stays on (unless the key is
     * blank and leaves no selection).
     */
    fun surfaceDragStart(surface: EditSurfaceState, key: String): EditSurfaceState {
        val next = EditSelection.single(key)
        return surface.copy(
            selectedKeys = next,
            multiSelectMode = modeRetained(next, surface.multiSelectMode),
            bubblePage = selectionPage(surface, next.size),
        )
    }

    /** An empty-frame tap clears the selection and exits the mode; page becomes Root. */
    fun surfaceEmptyTap(surface: EditSurfaceState): EditSurfaceState = surface.copy(
        selectedKeys = emptyList(),
        multiSelectMode = false,
        bubblePage = EditBubblePage.Root,
    )

    /** Back's mode-exit step clears the selection, exits the mode and stays in edit. */
    fun surfaceBackExit(surface: EditSurfaceState): EditSurfaceState = surfaceEmptyTap(surface)

    /**
     * The handle's explicit expand/collapse: expanding shows the page for the
     * current selection, collapsing returns to Root. The selection and mode
     * are untouched, so an active mode stays active.
     */
    fun surfaceHandle(surface: EditSurfaceState, expanded: Boolean): EditSurfaceState =
        surface.copy(
            bubbleExpanded = expanded,
            bubblePage = if (expanded) {
                EditSelection.pageForSelection(surface.selectedKeys.size)
            } else {
                EditBubblePage.Root
            },
        )

    /**
     * Paste/Duplicate: every new copy is selected in copy order (first copy
     * anchors) and the Edit bubble opens on the selection-driven page for them.
     * The action never enters multi-select mode; it leaves the current mode as
     * it was.
     */
    fun surfaceAfterCopies(
        surface: EditSurfaceState,
        pageId: String,
        refs: List<String>,
    ): EditSurfaceState? {
        val keys = EditSelection.copyKeys(pageId, refs)
        if (keys.isEmpty()) return null
        return surface.copy(
            selectedKeys = keys,
            multiSelectMode = modeRetained(keys, surface.multiSelectMode),
            bubbleExpanded = true,
            bubblePage = EditSelection.pageAfterCopies(keys.size),
        )
    }

    /**
     * The Edit bubble's page after a gauge selection change: expansion is never
     * touched. Closed stays closed; an open Root stays Root; an open
     * selection-driven page follows the selection count.
     */
    private fun selectionPage(surface: EditSurfaceState, selectedCount: Int): EditBubblePage =
        when {
            !surface.bubbleExpanded ->
                EditSelection.normalizePage(surface.bubblePage, selectedCount)
            surface.bubblePage == EditBubblePage.Root -> EditBubblePage.Root
            else -> EditSelection.pageForSelection(selectedCount)
        }
}
