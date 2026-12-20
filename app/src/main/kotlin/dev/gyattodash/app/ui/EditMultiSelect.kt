package dev.gyattodash.app

/**
 * Pure transitions for gauge selection, the transient multi-select mode and
 * the Edit bubble's expansion/page (Spec #140, issue #141).
 *
 * Selection is the ordered `pageId::gaugeRef` list whose first key is the
 * anchor. Outside multi-select mode a tap or hold replaces the selection with
 * that one gauge; a hold turns the mode on with that gauge as the anchor.
 * Inside the mode taps and holds toggle using [EditSelection]'s anchor rules,
 * and removing the last selected gauge ends the mode. Gauge selection never
 * expands or collapses the Edit bubble: closed stays closed, an open Root
 * stays Root, and an open selection-driven page follows
 * [EditSelection.pageForSelection].
 */
internal data class SelectionModeState(
    val selectedKeys: List<String> = emptyList(),
    val multiSelectMode: Boolean = false,
)

/** The Edit bubble's expansion and page as one value. */
internal data class EditBubbleViewState(
    val expanded: Boolean = false,
    val page: EditBubblePage = EditBubblePage.Root,
)

/** The selection, mode and bubble state after Paste or Duplicate. */
internal data class CopiedSelectionState(
    val selectedKeys: List<String>,
    val multiSelectMode: Boolean,
    val bubble: EditBubbleViewState,
)

/**
 * Edit-surface lifetime boundaries for the transient multi-select mode. The
 * mode survives panel/page changes and in-place rotation; every exit, target
 * switch and restore/recreate boundary drops it.
 */
internal enum class MultiSelectBoundary {
    PanelChange,
    PageChange,
    InPlaceRotation,
    LeaveEdit,
    ReenterEdit,
    TargetSwitch,
    ProcessDeath,
    RecoveryDraft,
    ActivityRecreation,
}

/** The mode's value after [boundary], given whether it was [current]ly active. */
internal fun multiSelectModeAfter(boundary: MultiSelectBoundary, current: Boolean): Boolean =
    when (boundary) {
        MultiSelectBoundary.PanelChange,
        MultiSelectBoundary.PageChange,
        MultiSelectBoundary.InPlaceRotation -> current
        MultiSelectBoundary.LeaveEdit,
        MultiSelectBoundary.ReenterEdit,
        MultiSelectBoundary.TargetSwitch,
        MultiSelectBoundary.ProcessDeath,
        MultiSelectBoundary.RecoveryDraft,
        MultiSelectBoundary.ActivityRecreation -> false
    }

internal object EditMultiSelect {

    /**
     * Gauge-body tap: outside multi-select mode the tapped gauge replaces the
     * selection as the single anchor; inside the mode it toggles. Toggling the
     * last selected gauge out leaves the selection empty and exits the mode.
     */
    fun tap(selected: List<String>, multiSelectMode: Boolean, key: String): SelectionModeState {
        val current = EditSelection.clean(selected)
        if (!multiSelectMode) {
            return SelectionModeState(EditSelection.single(key), multiSelectMode = false)
        }
        val next = EditSelection.toggle(current, key)
        return SelectionModeState(next, multiSelectMode = next.isNotEmpty())
    }

    /**
     * Gauge-body hold: outside multi-select mode it replaces the selection
     * with that gauge (the anchor) and enters the mode; inside the mode it
     * toggles like a tap, exiting when the last selected gauge is removed.
     */
    fun hold(selected: List<String>, multiSelectMode: Boolean, key: String): SelectionModeState {
        if (!multiSelectMode) {
            val next = EditSelection.single(key)
            return SelectionModeState(next, multiSelectMode = next.isNotEmpty())
        }
        return tap(selected, multiSelectMode = true, key = key)
    }

    /** Dragging a gauge still selects it singly for that gesture; mode resets only if empty. */
    fun dragStart(selected: List<String>, multiSelectMode: Boolean, key: String): SelectionModeState {
        val next = EditSelection.single(key)
        return SelectionModeState(next, multiSelectMode && next.isNotEmpty())
    }

    /** An empty-frame tap clears the selection and exits the mode. */
    fun emptyTap(): SelectionModeState = SelectionModeState()

    /** Back's mode-exit step clears the selection, exits the mode and stays in edit. */
    fun exitMultiSelect(): SelectionModeState = SelectionModeState()

    /** Keeps an active mode only while some gauge remains selected. */
    fun retained(selected: List<String>, multiSelectMode: Boolean): SelectionModeState {
        val keys = EditSelection.clean(selected)
        return SelectionModeState(keys, multiSelectMode && keys.isNotEmpty())
    }

    /**
     * Paste/Duplicate: every new copy is selected in copy order (first copy
     * anchors) and the Edit bubble opens on the selection-driven page for them.
     * The action never enters multi-select mode; it leaves the current mode as
     * it was.
     */
    fun afterCopies(
        pageId: String,
        refs: List<String>,
        multiSelectMode: Boolean,
    ): CopiedSelectionState? {
        val keys = EditSelection.copyKeys(pageId, refs)
        if (keys.isEmpty()) return null
        return CopiedSelectionState(
            selectedKeys = keys,
            multiSelectMode = multiSelectMode,
            bubble = EditBubbleViewState(
                expanded = true,
                page = EditSelection.pageAfterCopies(keys.size),
            ),
        )
    }

    /**
     * The Edit bubble after a gauge selection change: expansion is never
     * touched. Closed stays closed; an open Root stays Root; an open
     * selection-driven page follows the selection count.
     */
    fun bubbleForSelection(
        expanded: Boolean,
        page: EditBubblePage,
        selectedCount: Int,
    ): EditBubbleViewState {
        if (!expanded) {
            return EditBubbleViewState(
                expanded = false,
                page = EditSelection.normalizePage(page, selectedCount),
            )
        }
        val next = if (page == EditBubblePage.Root) {
            EditBubblePage.Root
        } else {
            EditSelection.pageForSelection(selectedCount)
        }
        return EditBubbleViewState(expanded = true, page = next)
    }

    /**
     * The handle's explicit expand/collapse: expanding shows the page for the
     * current selection, collapsing returns to Root. The mode is untouched.
     */
    fun bubbleAfterHandle(expanded: Boolean, selectedCount: Int): EditBubbleViewState =
        EditBubbleViewState(
            expanded = expanded,
            page = if (expanded) {
                EditSelection.pageForSelection(selectedCount)
            } else {
                EditBubblePage.Root
            },
        )

    /** An empty-frame tap keeps the bubble's expansion and returns its page to Root. */
    fun bubbleAfterEmptyTap(expanded: Boolean): EditBubbleViewState =
        EditBubbleViewState(expanded = expanded, page = EditBubblePage.Root)

    /** Pressing, tapping, holding or dragging a gauge never touches the bubble. */
    fun bubbleAfterGaugeTouch(current: EditBubbleViewState): EditBubbleViewState = current

    // -- Whole-surface transitions -------------------------------------------

    /** The selection, mode and bubble together, as the edit surface holds them. */
    fun surfaceTap(surface: EditSurfaceState, key: String): EditSurfaceState {
        val next = tap(surface.selectedKeys, surface.multiSelectMode, key)
        return surface.copy(
            selectedKeys = next.selectedKeys,
            multiSelectMode = next.multiSelectMode,
            bubblePage = bubbleForSelection(
                surface.bubbleExpanded,
                surface.bubblePage,
                next.selectedKeys.size,
            ).page,
        )
    }

    fun surfaceHold(surface: EditSurfaceState, key: String): EditSurfaceState {
        val next = hold(surface.selectedKeys, surface.multiSelectMode, key)
        return surface.copy(
            selectedKeys = next.selectedKeys,
            multiSelectMode = next.multiSelectMode,
            bubblePage = bubbleForSelection(
                surface.bubbleExpanded,
                surface.bubblePage,
                next.selectedKeys.size,
            ).page,
        )
    }

    fun surfaceDragStart(surface: EditSurfaceState, key: String): EditSurfaceState {
        val next = dragStart(surface.selectedKeys, surface.multiSelectMode, key)
        return surface.copy(
            selectedKeys = next.selectedKeys,
            multiSelectMode = next.multiSelectMode,
            bubblePage = bubbleForSelection(
                surface.bubbleExpanded,
                surface.bubblePage,
                next.selectedKeys.size,
            ).page,
        )
    }

    fun surfaceEmptyTap(surface: EditSurfaceState): EditSurfaceState {
        val next = emptyTap()
        val bubble = bubbleAfterEmptyTap(surface.bubbleExpanded)
        return surface.copy(
            selectedKeys = next.selectedKeys,
            multiSelectMode = next.multiSelectMode,
            bubbleExpanded = bubble.expanded,
            bubblePage = bubble.page,
        )
    }

    fun surfaceBackExit(surface: EditSurfaceState): EditSurfaceState {
        val next = exitMultiSelect()
        val bubble = bubbleAfterEmptyTap(surface.bubbleExpanded)
        return surface.copy(
            selectedKeys = next.selectedKeys,
            multiSelectMode = next.multiSelectMode,
            bubbleExpanded = bubble.expanded,
            bubblePage = bubble.page,
        )
    }

    fun surfaceHandle(
        surface: EditSurfaceState,
        expanded: Boolean,
        selectedCount: Int = surface.selectedKeys.size,
    ): EditSurfaceState {
        val bubble = bubbleAfterHandle(expanded, selectedCount)
        return surface.copy(bubbleExpanded = bubble.expanded, bubblePage = bubble.page)
    }

    fun surfaceAfterCopies(
        surface: EditSurfaceState,
        pageId: String,
        refs: List<String>,
    ): EditSurfaceState? {
        val copied = afterCopies(pageId, refs, surface.multiSelectMode) ?: return null
        return surface.copy(
            selectedKeys = copied.selectedKeys,
            multiSelectMode = copied.multiSelectMode,
            bubbleExpanded = copied.bubble.expanded,
            bubblePage = copied.bubble.page,
        )
    }

    fun surfaceGaugeTouch(surface: EditSurfaceState): EditSurfaceState = surface.copy(
        bubbleExpanded = bubbleAfterGaugeTouch(
            EditBubbleViewState(surface.bubbleExpanded, surface.bubblePage),
        ).expanded,
    )
}

/** The whole transient edit-surface state the pure surface transitions model. */
internal data class EditSurfaceState(
    val selectedKeys: List<String> = emptyList(),
    val multiSelectMode: Boolean = false,
    val bubbleExpanded: Boolean = false,
    val bubblePage: EditBubblePage = EditBubblePage.Root,
)
