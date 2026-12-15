package dev.gyattodash.app

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver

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
 * and a restore must not invent them.
 *
 * Deliberately absent:
 * - an in-flight gesture. The finger is gone and only a completed action
 *   reaches the buffer and its draft, so the drag's preview is dropped; the
 *   buffered geometry stands.
 * - the page the host was showing. The WebView is rebuilt from the document
 *   and opens on page one, so the session follows it rather than disagreeing.
 */
internal data class DashboardSession(
    /** The edit surface is up, as if Edit had just been tapped. */
    val editMode: Boolean = false,
    /** `pageId::gaugeRef` of the selected instance, or null for none. */
    val selectedKey: String? = null,
    /** The gauge editor (issues #37, #60) is up for the selection. */
    val editorOpen: Boolean = false,
    /** The group editor is the gauge editor's current surface (issue #60). */
    val groupEditorOpen: Boolean = false,
    val pickerOpen: Boolean = false,
    /** The page whose Background sheet is open; the sheet re-reads its draft. */
    val backgroundPageId: String? = null,
    /** The Add-gauge palette sheet is up (issue #65). */
    val paletteOpen: Boolean = false,
    /** The app-scoped settings surface, opened from the chrome bar. */
    val settingsOpen: Boolean = false,
) {
    /**
     * The same session cut back to what the screen can actually show.
     *
     * Restored flags can outlive their meaning: the selected key may name a
     * gauge the rebuilt document no longer carries, a picker is only ever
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
        val selection = selectedKey?.takeIf { it.isNotBlank() }
        val picker = selection != null && pickerOpen
        return DashboardSession(
            editMode = true,
            selectedKey = selection,
            editorOpen = selection != null && (editorOpen || picker),
            groupEditorOpen = selection != null && editorOpen && groupEditorOpen,
            pickerOpen = picker,
            backgroundPageId = backgroundPageId?.takeIf { it.isNotBlank() },
            // The palette is a sheet over edit and needs no selection: it is
            // how a from-scratch dash gets its first gauge (issue #65).
            paletteOpen = paletteOpen,
            settingsOpen = false,
        )
    }

    /** The saved form; every value is a primitive a Bundle can hold. */
    fun saved(): Map<String, Any?> = mapOf(
        KEY_EDIT to editMode,
        // Blank means "none": a saved Bundle carries only plain values.
        KEY_SELECTED to (selectedKey ?: ""),
        KEY_EDITOR to editorOpen,
        KEY_GROUP_EDITOR to groupEditorOpen,
        KEY_PICKER to pickerOpen,
        KEY_BACKGROUND to (backgroundPageId ?: ""),
        KEY_PALETTE to paletteOpen,
        KEY_SETTINGS to settingsOpen,
    )

    /**
     * Whether a sheet this session holds is actually on screen, which is what
     * Back's precedence must ask. A restored selection is only real once the
     * rebuilt surface reports the instance (`surfaceHasSelection`); the
     * Background sheet needs no selection, only a page the document still has
     * (`backgroundDraft`), and the Add-gauge palette needs none at all.
     */
    fun editSheetOpen(surfaceHasSelection: Boolean, backgroundDraft: Boolean): Boolean =
        paletteOpen || backgroundDraft || (surfaceHasSelection && (editorOpen || pickerOpen))

    companion object {
        /** Nothing open: the state a dashboard starts in. */
        val EMPTY = DashboardSession()

        /**
         * Reads a session a previous incarnation saved, cut back to a coherent
         * one. A missing or mistyped key reads as "not set": a Bundle written
         * by another build must never crash the launch, and a dropped flag is
         * only a session the user opens again.
         */
        fun fromSaved(saved: Map<String, Any?>): DashboardSession = DashboardSession(
            editMode = saved[KEY_EDIT] as? Boolean ?: false,
            selectedKey = saved[KEY_SELECTED] as? String,
            editorOpen = saved[KEY_EDITOR] as? Boolean ?: false,
            groupEditorOpen = saved[KEY_GROUP_EDITOR] as? Boolean ?: false,
            pickerOpen = saved[KEY_PICKER] as? Boolean ?: false,
            backgroundPageId = saved[KEY_BACKGROUND] as? String,
            paletteOpen = saved[KEY_PALETTE] as? Boolean ?: false,
            settingsOpen = saved[KEY_SETTINGS] as? Boolean ?: false,
        ).normalized()

        /** What `rememberSaveable` keeps across a recreation. */
        val Saver: Saver<DashboardSession, Any> = mapSaver(
            save = { it.saved() },
            restore = { fromSaved(it) },
        )

        private const val KEY_EDIT = "editMode"
        private const val KEY_SELECTED = "selectedKey"
        private const val KEY_EDITOR = "editorOpen"
        private const val KEY_GROUP_EDITOR = "groupEditorOpen"
        private const val KEY_PICKER = "pickerOpen"
        private const val KEY_BACKGROUND = "backgroundPageId"
        private const val KEY_PALETTE = "paletteOpen"
        private const val KEY_SETTINGS = "settingsOpen"
    }
}
