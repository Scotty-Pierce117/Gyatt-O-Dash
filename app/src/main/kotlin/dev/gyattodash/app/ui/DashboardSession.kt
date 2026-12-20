package dev.gyattodash.app

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import dev.gyattodash.decoder.OrientationLayouts

/**
 * The dashboard's transient session: what the user was doing, as opposed to
 * what the documents say.
 *
 * A day/night switch from the headlights, and a font-scale change, both
 * recreate the activity. Edits now land in the buffered edit session (issue
 * #62), whose recovery draft survives the recreation — but before this object
 * existed every bit of the *session* evaporated: edit mode off, selection
 * gone, sheets shut, settings closed. That is exactly the half a recreation
 * has to bring back (ADR 0004); the buffer comes back from its scratch draft.
 *
 * The flags live together so [normalized] can reason about them together: a
 * gauge editor whose gauge is gone, a picker over no gauge editor, or
 * settings on top of the edit surface are not states a tap could have produced,
 * and a restore must not invent them. The selection is an ordered list whose
 * first key is the anchor; the sheets belong to a single selection only.
 *
 * Deliberately absent:
 * - an in-flight gesture. The finger is gone and only a completed action
 *   reaches the buffer and its draft, so the drag's preview is dropped; the
 *   buffered geometry stands.
 * - the page the host was showing. The WebView is rebuilt from the document
 *   and opens on page one, so the session follows it rather than disagreeing.
 * - the edit-session clipboard, the aspect mode and the multi-select mode:
 *   transient edit-surface memory, never part of this saved session and
 *   cleared on leave. The Snap toggle also clears on leave, but keeps its own
 *   `rememberSaveable` state across an Activity recreation.
 */
internal data class DashboardSession(
    /** The edit surface is up, as if Edit had just been tapped. */
    val editMode: Boolean = false,
    /** Ordered `pageId::gaugeRef` selection; the first key is the anchor. */
    val selectedKeys: List<String> = emptyList(),
    /** The gauge editor (issues #37, #60) is up for the single selection. */
    val editorOpen: Boolean = false,
    /** The group editor is the gauge editor's current surface (issue #60). */
    val groupEditorOpen: Boolean = false,
    val pickerOpen: Boolean = false,
    /** The page whose Background sheet is open; the sheet re-reads its draft. */
    val backgroundPageId: String? = null,
    /** The app-scoped settings surface, opened from the chrome bar. */
    val settingsOpen: Boolean = false,
    /** The orientation layout being edited (portrait or landscape); null outside edit. */
    val editTarget: String? = null,
    /**
     * The orientation requested while an edit target is selected: an explicit
     * Portrait | Landscape tap or Stay locks the window to the target; null
     * follows the sensor (and outside edit the global setting applies).
     */
    val editOrientationLock: String? = null,
    /** The Edit bubble page currently shown while the bubble is expanded. */
    val bubblePage: EditBubblePage = EditBubblePage.Root,
) {
    /** The anchor of the selection, or null for none. */
    val selectedKey: String? get() = selectedKeys.firstOrNull()

    /**
     * The same session cut back to what the screen can actually show.
     *
     * Restored flags can outlive their meaning: the selected keys may name
     * gauges the rebuilt document no longer carries, a picker is only ever
     * opened from the gauge editor that stays up beneath it, and settings
     * opens from chrome, which edit mode hides. The dashboard takes Back's
     * precedence from these flags, so a flag that cannot be drawn must not be
     * true — otherwise Back is swallowed by a sheet nobody can see.
     */
    fun normalized(): DashboardSession {
        if (!editMode) {
            // Settings is the one part of the session that lives outside edit.
            return DashboardSession(settingsOpen = settingsOpen)
        }
        val selection = EditSelection.clean(selectedKeys)
        val single = selection.size == 1
        val picker = single && pickerOpen
        val target = OrientationLayouts.normalizeOrientation(editTarget)
        val lock = OrientationLayouts.normalizeOrientation(editOrientationLock)
        return DashboardSession(
            editMode = true,
            selectedKeys = selection,
            editorOpen = single && (editorOpen || picker),
            groupEditorOpen = single && editorOpen && groupEditorOpen,
            pickerOpen = picker,
            backgroundPageId = backgroundPageId?.takeIf { it.isNotBlank() },
            settingsOpen = false,
            editTarget = target,
            editOrientationLock = lock,
            bubblePage = EditSelection.normalizePage(bubblePage, selection.size),
        )
    }

    /** The saved form; every value is a primitive or array a Bundle can hold. */
    fun saved(): Map<String, Any?> = mapOf(
        KEY_EDIT to editMode,
        KEY_SELECTION to ArrayList(EditSelection.clean(selectedKeys)),
        KEY_EDITOR to editorOpen,
        KEY_GROUP_EDITOR to groupEditorOpen,
        KEY_PICKER to pickerOpen,
        KEY_BACKGROUND to (backgroundPageId ?: ""),
        KEY_SETTINGS to settingsOpen,
        KEY_EDIT_TARGET to (editTarget ?: ""),
        KEY_EDIT_LOCK to (editOrientationLock ?: ""),
        KEY_BUBBLE_PAGE to bubblePage.id,
    )

    /**
     * Whether a sheet this session holds is actually on screen, which is what
     * Back's precedence must ask. A restored selection is only real once the
     * rebuilt surface reports the instance (`surfaceHasSelection`); the
     * Background sheet needs no selection, only a page the document still has
     * (`backgroundDraft`). The palette window is its own Activity (issue #71),
     * so it is not part of this session's Back route.
     */
    fun editSheetOpen(surfaceHasSelection: Boolean, backgroundDraft: Boolean): Boolean =
        backgroundDraft || (surfaceHasSelection && (editorOpen || pickerOpen))

    companion object {
        /** Nothing open: the state a dashboard starts in. */
        val EMPTY = DashboardSession()

        /**
         * Reads a session a previous incarnation saved, cut back to a coherent
         * one. A missing or mistyped key reads as "not set": a Bundle written
         * by another build must never crash the launch, and a dropped flag is
         * only a session the user opens again.
         */
        fun fromSaved(saved: Map<String, Any?>): DashboardSession {
            val rawSelection = saved[KEY_SELECTION]
            val keys: List<String> = when (rawSelection) {
                is List<*> -> rawSelection.filterIsInstance<String>()
                is Array<*> -> rawSelection.filterIsInstance<String>()
                is String -> listOf(rawSelection)
                else -> {
                    // A Bundle written before the ordered multi selection used
                    // the single "selectedKey" entry; keep it when readable.
                    (saved[KEY_SELECTED] as? String)?.let(::listOf) ?: emptyList()
                }
            }
            return DashboardSession(
                editMode = saved[KEY_EDIT] as? Boolean ?: false,
                selectedKeys = keys,
                editorOpen = saved[KEY_EDITOR] as? Boolean ?: false,
                groupEditorOpen = saved[KEY_GROUP_EDITOR] as? Boolean ?: false,
                pickerOpen = saved[KEY_PICKER] as? Boolean ?: false,
                backgroundPageId = saved[KEY_BACKGROUND] as? String,
                settingsOpen = saved[KEY_SETTINGS] as? Boolean ?: false,
                editTarget = saved[KEY_EDIT_TARGET] as? String,
                editOrientationLock = saved[KEY_EDIT_LOCK] as? String,
                bubblePage = EditBubblePage.fromSaved(saved[KEY_BUBBLE_PAGE]),
            ).normalized()
        }

        /** What `rememberSaveable` keeps across a recreation. */
        val Saver: Saver<DashboardSession, Any> = mapSaver(
            save = { it.saved() },
            restore = { fromSaved(it) },
        )

        private const val KEY_EDIT = "editMode"
        private const val KEY_SELECTION = "selectedKeys"
        private const val KEY_SELECTED = "selectedKey"
        private const val KEY_EDITOR = "editorOpen"
        private const val KEY_GROUP_EDITOR = "groupEditorOpen"
        private const val KEY_PICKER = "pickerOpen"
        private const val KEY_BACKGROUND = "backgroundPageId"
        private const val KEY_SETTINGS = "settingsOpen"
        private const val KEY_EDIT_TARGET = "editTarget"
        private const val KEY_EDIT_LOCK = "editOrientationLock"
        private const val KEY_BUBBLE_PAGE = "bubblePage"
    }
}
