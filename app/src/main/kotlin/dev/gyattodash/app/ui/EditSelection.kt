package dev.gyattodash.app

/**
 * The Edit bubble's pages. Root holds the global controls; the rest are the
 * selection-driven pages reached by holding a gauge or tapping actions within
 * those pages. A page is named (not ordinal) when the session saves it, so a
 * Bundle written by another build restores Root instead of failing.
 */
internal enum class EditBubblePage(val id: String) {
    Root("root"),
    GaugeActions("gauge_actions"),
    Selection("selection"),
    Transform("transform"),
    PasteSpecial("paste_special"),
    ;

    val isSelectionPage: Boolean get() = this != Root

    companion object {
        fun fromSaved(value: Any?): EditBubblePage =
            entries.firstOrNull { it.id == value } ?: Root
    }
}

/**
 * Pure selection and Edit-bubble-page transitions. The first key in the
 * ordered list is the anchor: holding a gauge outside multi-select mode
 * promotes it to the single selection and enters the mode, tapping or holding
 * inside the mode appends/removes it, and removing the anchor leaves the next
 * selected key first.
 */
internal object EditSelection {

    /** Drops blank keys and duplicates while preserving the first-seen order. */
    fun clean(keys: List<String>): List<String> {
        val seen = LinkedHashSet<String>()
        for (key in keys) {
            if (key.isNotBlank()) seen.add(key)
        }
        return seen.toList()
    }

    /** A fresh single selection; a blank key selects nothing. */
    fun single(key: String?): List<String> =
        if (key.isNullOrBlank()) emptyList() else listOf(key)

    /**
     * Tap-body toggle: an unselected key appends, a selected key is removed,
     * and if the anchor was removed the next selected key becomes the anchor.
     */
    fun toggle(selected: List<String>, key: String): List<String> {
        val current = clean(selected)
        if (key.isBlank()) return current
        return if (key in current) current.filterNot { it == key } else current + key
    }

    /** Keeps every selected key the host still reports, in selection order. */
    fun retainValid(keys: List<String>, valid: Collection<String>): List<String> {
        val available = valid.toSet()
        return clean(keys).filter { it in available }
    }

    /**
     * A page is only drawable for a selection that can produce it. An empty
     * selection goes back to Root; a single selection turns Selection into
     * GaugeActions and a multi selection turns the single-only pages into
     * Selection. Root and the Paste-special chooser stay put for any
     * non-empty selection.
     */
    fun normalizePage(page: EditBubblePage, selectedCount: Int): EditBubblePage = when (page) {
        EditBubblePage.Root -> EditBubblePage.Root
        EditBubblePage.GaugeActions -> when {
            selectedCount <= 0 -> EditBubblePage.Root
            selectedCount == 1 -> EditBubblePage.GaugeActions
            else -> EditBubblePage.Selection
        }
        EditBubblePage.Selection -> when {
            selectedCount <= 0 -> EditBubblePage.Root
            selectedCount == 1 -> EditBubblePage.GaugeActions
            else -> EditBubblePage.Selection
        }
        EditBubblePage.Transform -> when {
            selectedCount <= 0 -> EditBubblePage.Root
            selectedCount == 1 -> EditBubblePage.Transform
            else -> EditBubblePage.Selection
        }
        EditBubblePage.PasteSpecial -> if (selectedCount <= 0) {
            EditBubblePage.Root
        } else {
            EditBubblePage.PasteSpecial
        }
    }

    /** Back's parent page: sub-pages retreat, GaugeActions/Selection to Root. */
    fun parentOf(page: EditBubblePage, selectedCount: Int): EditBubblePage = when (page) {
        EditBubblePage.Root -> EditBubblePage.Root
        EditBubblePage.GaugeActions, EditBubblePage.Selection -> EditBubblePage.Root
        EditBubblePage.Transform -> EditBubblePage.GaugeActions
        EditBubblePage.PasteSpecial -> when {
            selectedCount <= 0 -> EditBubblePage.Root
            selectedCount == 1 -> EditBubblePage.GaugeActions
            else -> EditBubblePage.Selection
        }
    }

    /** Rewrites a gauge ref inside every selection key on any page. */
    fun replaceRef(keys: List<String>, oldRef: String, newRef: String): List<String> =
        clean(keys).map { key ->
            val split = key.indexOf("::")
            if (split >= 0 && key.substring(split + 2) == oldRef) {
                key.substring(0, split + 2) + newRef
            } else {
                key
            }
        }

    /**
     * The ordered keys of freshly created copies on [pageId]: every copy is
     * selected, in the order the sources were selected, so the first copy is
     * the anchor.
     */
    fun copyKeys(pageId: String, refs: List<String>): List<String> =
        refs.filter { it.isNotBlank() }.map { "$pageId::$it" }

    /**
     * The Edit bubble page for the current selection count: Gauge actions for
     * one selected gauge, Selection for two or more, Root when nothing is
     * selected. Used when the handle expands and when a gauge selection
     * changes on an open selection-driven page, so the expanded Edit bubble
     * always matches the selection.
     */
    fun pageForSelection(selectedCount: Int): EditBubblePage = when {
        selectedCount <= 0 -> EditBubblePage.Root
        selectedCount == 1 -> EditBubblePage.GaugeActions
        else -> EditBubblePage.Selection
    }

    /**
     * The Edit bubble page shown after creating [copyCount] copies: Selection
     * for two or more copies, Gauge actions for one. The result is never Root,
     * so Paste/Duplicate always reveal the new selection's page.
     */
    fun pageAfterCopies(copyCount: Int): EditBubblePage =
        if (copyCount >= 2) EditBubblePage.Selection else EditBubblePage.GaugeActions

    /** Whether every selected placement is locked (an empty selection is not). */
    fun allLocked(keys: List<String>, locked: Set<String>): Boolean =
        keys.isNotEmpty() && keys.all { it in locked }

    /** Whether any selected placement is locked (an empty selection is not). */
    fun anyLocked(keys: List<String>, locked: Set<String>): Boolean =
        keys.any { it in locked }
}
