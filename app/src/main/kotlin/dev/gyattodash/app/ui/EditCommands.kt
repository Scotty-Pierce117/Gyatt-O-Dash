package dev.gyattodash.app

import dev.gyattodash.decoder.EditSession
import kotlinx.serialization.json.JsonObject

/**
 * Pure enablement for the layout-changing edit-bubble commands (Transform,
 * frame Align, anchor Align, Match size, Distribute). A placement lock blocks
 * every command that would move or resize that placement, not only gestures:
 * locked placements stay selectable and can still be copied, duplicated,
 * deleted, grouped, re-ordered, attribute-pasted and locked/unlocked.
 */
internal data class EditLayoutCommands(
    val anchorLocked: Boolean = false,
    val canFrameAlign: Boolean = false,
    val canTransform: Boolean = false,
    val canAlignToAnchor: Boolean = false,
    val canDistribute: Boolean = false,
    val canMatchSize: Boolean = false,
    val selectionLocked: Boolean = false,
) {
    companion object {
        fun of(selectedKeys: List<String>, locked: Set<String>): EditLayoutCommands {
            val keys = EditSelection.clean(selectedKeys)
            val anchor = keys.firstOrNull()
            val anyLocked = EditSelection.anyLocked(keys, locked)
            val anchorLocked = anchor != null && anchor in locked
            return EditLayoutCommands(
                anchorLocked = anchorLocked,
                canFrameAlign = anchor != null && !anchorLocked,
                canTransform = keys.size == 1 && !anchorLocked,
                canAlignToAnchor = keys.size >= 2 && !anyLocked,
                canDistribute = keys.size >= 3 && !anyLocked,
                canMatchSize = keys.size >= 2 && !anyLocked,
                selectionLocked = anyLocked,
            )
        }
    }
}

/** Concise captions shown beside disabled layout commands when a lock applies. */
internal const val LOCKED_SELECTION_CAPTION =
    "Locked placements — unlock to align, match or distribute."
internal const val LOCKED_TRANSFORM_CAPTION =
    "Locked placement — unlock to move or resize."

/** Baseline Root bubble header: names the anchor gauge when one is selected. */
internal fun editBubbleRootTitle(anchorName: String?): String =
    anchorName?.let { "Editing $it" } ?: "Edit layout"

/** Root layout panel's contextual paste row label for [count] copied gauges. */
internal fun pasteRowLabel(count: Int): String =
    if (count == 1) "Paste gauge" else "Paste $count gauges"

/** Edit-surface boundaries at which the transient clipboards clear or survive. */
internal enum class ClipboardBoundary {
    Save,
    Discard,
    LeaveEdit,
    TargetSwitchSave,
    TargetSwitchDiscard,
    TargetSwitchClean,
}

/**
 * The Edit clipboard lifetime: Save, Discard and leaving edit clear both
 * clipboards; a dirty target switch clears when answered Save or Discard, while
 * a clean target switch inside edit keeps them.
 */
internal object EditClipboardPolicy {
    fun clearsAt(boundary: ClipboardBoundary): Boolean =
        boundary != ClipboardBoundary.TargetSwitchClean
}

/** One edit-session action's selected keys and bubble page, captured before it. */
internal data class EditSelectionSnapshot(
    val selectedKeys: List<String> = emptyList(),
    val bubblePage: EditBubblePage = EditBubblePage.Root,
)

/**
 * UI-side mirror of the edit session's undo/redo history: one selection and
 * bubble-page snapshot per action. The session remains the source of truth for
 * what an undo restores; this log only says which selection/page matched each
 * completed action, bounded to the same depth and cleared on target switch or
 * leaving edit.
 */
internal class EditSelectionHistory(
    private val maxDepth: Int = EditSession.MAX_HISTORY,
) {
    private val undoStack = ArrayDeque<EditSelectionSnapshot>()
    private val redoStack = ArrayDeque<EditSelectionSnapshot>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoDepth: Int get() = undoStack.size
    val redoDepth: Int get() = redoStack.size

    fun record(snapshot: EditSelectionSnapshot) {
        undoStack.addLast(snapshot)
        if (undoStack.size > maxDepth.coerceAtLeast(1)) undoStack.removeFirst()
        redoStack.clear()
    }

    fun undo(current: EditSelectionSnapshot): EditSelectionSnapshot? {
        val previous = undoStack.removeLastOrNull() ?: return null
        redoStack.addLast(current)
        return previous
    }

    fun redo(current: EditSelectionSnapshot): EditSelectionSnapshot? {
        val next = redoStack.removeLastOrNull() ?: return null
        undoStack.addLast(current)
        if (undoStack.size > maxDepth.coerceAtLeast(1)) undoStack.removeFirst()
        return next
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }
}

/**
 * Revalidates a restored snapshot against [validKeys] (the placements the live
 * restored document carries), preserving selection order and normalizing the
 * bubble page when keys vanished.
 */
internal fun restoreEditSelection(
    snapshot: EditSelectionSnapshot,
    validKeys: Collection<String>,
): EditSelectionSnapshot {
    val valid = EditSelection.retainValid(snapshot.selectedKeys, validKeys)
    return EditSelectionSnapshot(
        selectedKeys = valid,
        bubblePage = EditSelection.normalizePage(snapshot.bubblePage, valid.size),
    )
}

/**
 * Where Paste lands: the selected page when there is a selection, else the
 * current host page by index, else the document's first page.
 */
internal fun resolvePastePageId(
    selectedPageId: String?,
    dash: JsonObject?,
    currentPageIndex: Int,
): String? = selectedPageId?.takeIf { it.isNotBlank() }
    ?: pageIdAt(dash, currentPageIndex)
    ?: pageIdAt(dash, 0)

/**
 * Applies an opened session's target to a saved/recreated [session] without
 * discarding its selection or bubble page: the recreated surface revalidates
 * the keys once the host reports instances, and the bubble page is normalized
 * to whatever selection survives.
 */
internal fun restoredEditTargetSession(
    session: DashboardSession,
    target: String,
    windowOrientation: String,
): DashboardSession {
    val lock = when {
        session.editOrientationLock != null -> session.editOrientationLock
        target != windowOrientation -> target
        else -> null
    }
    return session.copy(editTarget = target, editOrientationLock = lock).normalized()
}

/**
 * The session state Enter Edit adopts. A fresh entry clears to the empty edit
 * session; opening a recovery draft ([restoredDraft]) keeps a restored
 * selection/bubble page that the screen already held instead of wiping it.
 */
internal fun enterEditSession(
    previous: DashboardSession,
    target: String,
    windowOrientation: String,
    restoredDraft: Boolean,
): DashboardSession {
    val lock = if (target != windowOrientation) target else null
    val fresh = DashboardSession(
        editMode = true,
        editTarget = target,
        editOrientationLock = lock,
    )
    if (!restoredDraft) return fresh
    val preserved = previous.copy(
        editMode = true,
        editTarget = target,
        editOrientationLock = lock,
        settingsOpen = false,
    ).normalized()
    return if (
        preserved.selectedKeys.isEmpty() &&
        preserved.bubblePage == EditBubblePage.Root
    ) {
        fresh
    } else {
        preserved
    }
}
