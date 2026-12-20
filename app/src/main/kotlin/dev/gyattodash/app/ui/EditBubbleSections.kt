package dev.gyattodash.app

/**
 * The collapsible sections of the selection-driven Edit bubble pages
 * (issue #136). Root, Transform and Paste special stay uncollapsed; Gauge
 * actions and Selection open with their primary sections expanded and keep
 * the rest collapsed so the panel stays compact.
 */
internal enum class BubbleSectionId(val title: String) {
    Gauge("Gauge"),
    AlignGroup("Align & group"),
    Clipboard("Clipboard"),
    CopyPaste("Copy & paste"),
    Arrange("Arrange"),
    Placement("Placement"),
}

/** One section on a page, in display order, with its session-opening default. */
internal data class BubbleSectionSpec(
    val id: BubbleSectionId,
    val expanded: Boolean,
)

/**
 * Pure section layout/default rules for the Edit bubble. The order is the
 * page's existing order; the titles are the canonical section labels.
 */
internal object EditBubbleSections {

    /** Gauge actions: Gauge + Clipboard open; Copy & paste, Arrange, Placement closed. */
    val gaugeActions: List<BubbleSectionSpec> = listOf(
        BubbleSectionSpec(BubbleSectionId.Gauge, expanded = true),
        BubbleSectionSpec(BubbleSectionId.CopyPaste, expanded = false),
        BubbleSectionSpec(BubbleSectionId.Clipboard, expanded = true),
        BubbleSectionSpec(BubbleSectionId.Arrange, expanded = false),
        BubbleSectionSpec(BubbleSectionId.Placement, expanded = false),
    )

    /** Selection: Align & group + Clipboard open; Copy & paste, Arrange, Placement closed. */
    val selection: List<BubbleSectionSpec> = listOf(
        BubbleSectionSpec(BubbleSectionId.AlignGroup, expanded = true),
        BubbleSectionSpec(BubbleSectionId.Clipboard, expanded = true),
        BubbleSectionSpec(BubbleSectionId.CopyPaste, expanded = false),
        BubbleSectionSpec(BubbleSectionId.Arrange, expanded = false),
        BubbleSectionSpec(BubbleSectionId.Placement, expanded = false),
    )

    /** The sections a page draws, in order; pages without collapsible sections answer empty. */
    fun specsFor(page: EditBubblePage): List<BubbleSectionSpec> = when (page) {
        EditBubblePage.GaugeActions -> gaugeActions
        EditBubblePage.Selection -> selection
        EditBubblePage.Root, EditBubblePage.Transform, EditBubblePage.PasteSpecial -> emptyList()
    }

    /** One page's spec for [section], or null when the page does not draw it. */
    fun specFor(page: EditBubblePage, section: BubbleSectionId): BubbleSectionSpec? =
        specsFor(page).firstOrNull { it.id == section }

    /** Whether [section] opens expanded on [page]; false when the page does not draw it. */
    fun defaultExpanded(page: EditBubblePage, section: BubbleSectionId): Boolean =
        specFor(page, section)?.expanded == true
}

/**
 * Pure model of the Edit bubble's section expansion, remembered per page for
 * the edit session (issue #136).
 *
 * It is deliberately neither Saveable nor part of the persisted session, and a
 * fresh instance starts from [EditBubbleSections]' defaults.
 */
internal data class BubbleSectionState(
    private val overrides: Map<EditBubblePage, Map<BubbleSectionId, Boolean>> = emptyMap(),
) {
    /** Whether [section] is expanded on [page] right now (override, else default). */
    fun isExpanded(page: EditBubblePage, section: BubbleSectionId): Boolean {
        val pageOverrides = overrides[page]
        if (pageOverrides != null && section in pageOverrides) {
            return pageOverrides.getValue(section)
        }
        return EditBubbleSections.defaultExpanded(page, section)
    }

    /**
     * Flips [section] on [page] alone: other sections and the same section on
     * another page keep their own state. A section the page does not draw is
     * ignored.
     */
    fun toggled(page: EditBubblePage, section: BubbleSectionId): BubbleSectionState {
        if (EditBubbleSections.specFor(page, section) == null) return this
        val next = !isExpanded(page, section)
        val pageOverrides = overrides[page].orEmpty()
        return copy(overrides = overrides + (page to (pageOverrides + (section to next))))
    }
}

/**
 * Target-aware in-memory model of the Edit bubble's section expansion (issue
 * #136 review).
 *
 * The dashboard opens a fresh per-orientation edit session when the edit
 * layout target changes (an explicit Portrait | Landscape switch and a sensor
 * rotation both call `performTargetSwitch`), while the Edit bubble stays
 * composed. This model keys the remembered state to one layout target:
 * [stateFor] returns the remembered [BubbleSectionState] only for the same
 * target and fresh defaults for any other target, and [toggled] records the
 * toggle against the target being toggled, dropping the previous target's
 * overrides when the target changed. Returning to an earlier target therefore
 * starts from defaults instead of reviving its old toggles.
 *
 * The Compose layer keeps one instance in plain `remember` (keyed by the
 * current target) above the expanded panel - never `rememberSaveable` and
 * never in the persisted session. Toggles survive panel collapse/reopen, page
 * changes and same-target recompositions. They reset on an orientation-layout
 * target switch (explicit or sensor), on leaving/re-entering edit mode, on a
 * recovery draft or process death, and on any Activity-recreating
 * configuration change such as font scale (by design, since the state is not
 * saved).
 */
internal data class BubbleSectionSession(
    private val target: String? = null,
    private val state: BubbleSectionState = BubbleSectionState(),
) {
    /** The target's remembered state, or fresh defaults when it is a new target. */
    fun stateFor(target: String): BubbleSectionState =
        if (target == this.target) state else BubbleSectionState()

    /**
     * Records a toggle in [target]'s state. A different target starts from
     * fresh defaults and replaces the previously remembered target; a section
     * the page does not draw leaves the state unchanged.
     */
    fun toggled(
        target: String,
        page: EditBubblePage,
        section: BubbleSectionId,
    ): BubbleSectionSession =
        BubbleSectionSession(
            target = target,
            state = stateFor(target).toggled(page, section),
        )
}
