package dev.gyattodash.app

/**
 * One authored surface of the gauge editor (issue #87, full-screen surface
 * issue #146), in display order. The enum also carries the jump-chip /
 * section-heading wording so the editor and its navigation cannot drift apart.
 */
internal enum class GaugeEditorSection(val title: String, val chipTitle: String = title) {
    Binding("Binding"),
    GaugeResponse("Gauge response", "Response"),
    Thresholds("Thresholds"),
    Group("Group"),
    StateColours("State colours", "Colours"),
    Geometry("Geometry"),
    FaceAndBezel("Face & bezel", "Face"),
    ScaleAndTicks("Scale & ticks", "Scale"),
    LabelsAndText("Labels & text", "Text"),
    ZonesAndMarkers("Zones & markers", "Zones"),
    NeedleAndIndicator("Needle & indicator", "Needle"),
    Typography("Typography"),
    LabelTypography("Label typography", "Label"),
    PictogramArt("Pictogram art", "Pictogram"),
    Palette("Palette"),
}

/** The gauge editor's two visibility modes (ADR 0012): Basic opens every time; Advanced reveals look and feel. */
internal enum class GaugeEditorMode { Basic, Advanced }

/** The top-bar action label that flips to [mode]'s opposite (destination action, ADR 0012). */
internal fun gaugeEditorModeActionLabel(mode: GaugeEditorMode): String = when (mode) {
    GaugeEditorMode.Basic -> "Advanced"
    GaugeEditorMode.Advanced -> "Basic"
}

/**
 * The section the editor keeps after a mode switch: [current] when it exists
 * in [next], otherwise the first section (the top of the list).
 */
internal fun modeSwitchLandingSection(
    current: GaugeEditorSection?,
    next: List<GaugeEditorSection>,
): GaugeEditorSection? = current?.takeIf { it in next } ?: next.firstOrNull()

/** The sections Basic mode exposes wherever the gauge type has them (ADR 0012). */
internal val BASIC_CORE_SECTIONS: Set<GaugeEditorSection> = setOf(
    GaugeEditorSection.Binding,
    GaugeEditorSection.GaugeResponse,
    GaugeEditorSection.Thresholds,
    GaugeEditorSection.Group,
)

/**
 * The ordered sections and view-only flags for one gauge-editor opening.
 * Pure so the renderer/factory/transient/mode rule set is testable off-device.
 */
internal data class GaugeEditorLayout(
    val sections: List<GaugeEditorSection>,
    /** Show the factory read-only banner (first edit forks a copy). */
    val showFactoryNotice: Boolean,
    /** The mode this layout was built for. */
    val mode: GaugeEditorMode = GaugeEditorMode.Advanced,
    /**
     * True when Basic has no core section for this gauge type (e.g. a label):
     * no chips or title bar; the body is the one empty-state note plus any
     * available Palette actions.
     */
    val basicEmpty: Boolean = false,
    /** True when the Palette save/reset actions are available for this gauge. */
    val paletteActions: Boolean = false,
)

/**
 * One LazyColumn entry in the gauge editor. The editor emits its items
 * from [GaugeEditorSections.listItems] so every item has a unique Compose key
 * and the trailing filler is emitted once, never per section.
 */
internal sealed interface GaugeEditorListItem {
    val key: String

    object MissingDocument : GaugeEditorListItem {
        override val key = "missing-document"
    }

    object FactoryNotice : GaugeEditorListItem {
        override val key = "factory-notice"
    }

    /** Basic mode for a gauge type with no core sections: one note, no section chrome. */
    object BasicEmptyNote : GaugeEditorListItem {
        override val key = "basic-empty"
    }

    data class Content(val section: GaugeEditorSection) : GaugeEditorListItem {
        override val key get() = "content:${section.name}"
    }

    object BottomFiller : GaugeEditorListItem {
        override val key = "bottom-filler"
    }
}

/**
 * Which sections the gauge editor shows for a gauge variant, preserving the
 * existing renderer-family rules:
 *
 * - `label` binds nothing and has no thresholds, group, colours or art; only
 *   its own text/typography (and palette save when allowed).
 * - `digital-readout` adds value typography; `pictogram` adds its per-state
 *   art. Other renderers stay to binding, response, thresholds, group, state
 *   colours and palette. The five curated circular renderer ids also add
 *   Geometry, Face & bezel, Scale & ticks, Labels & text, Zones & markers and
 *   Needle & indicator after State colours; custom and other renderers never
 *   get them (explicit id gate).
 * - A transient pre-place copy hides Group and Palette (nothing is stored in
 *   the dashboard yet) and never shows the factory banner.
 * - A factory gauge hides Palette/Reset because its copy forks on first edit.
 * - Group membership never removes or makes Thresholds read-only: a member
 *   edits its group's thresholds inline in the editor (issue #146).
 * - Basic mode (ADR 0012) keeps only the core sections ([BASIC_CORE_SECTIONS])
 *   plus the Palette actions; every look-and-feel section and the advanced
 *   Binding/Response controls stay in Advanced mode. A gauge type with no core
 *   section (a label) yields an empty Basic body with the note and Palette
 *   actions only.
 */
/**
 * The five curated circular renderers whose preset documents sheathe the
 * shared analog model (Spec #194). This is an explicit id gate, never a
 * renderer-family fallback: custom, unknown and other renderers keep today's
 * section plan.
 */
internal val CURATED_CIRCULAR_RENDERER_IDS: Set<String> = setOf(
    "analog-dial",
    "tach",
    "fuel-meter",
    "arc-sweep",
    "round",
)

/** True only for the five curated circular renderer ids (Spec #194). */
internal fun isCuratedCircularRenderer(rendererId: String?): Boolean =
    rendererId in CURATED_CIRCULAR_RENDERER_IDS

internal object GaugeEditorSections {
    fun forGauge(
        gauge: GaugeInfo,
        readOnly: Boolean = false,
        transient: Boolean = false,
        mode: GaugeEditorMode = GaugeEditorMode.Advanced,
    ): GaugeEditorLayout {
        val curatedCircular = isCuratedCircularRenderer(gauge.rendererId)
        val allSections = buildList {
            if (!gauge.isLabel) {
                add(GaugeEditorSection.Binding)
                add(GaugeEditorSection.GaugeResponse)
                add(GaugeEditorSection.Thresholds)
                if (!transient) add(GaugeEditorSection.Group)
                add(GaugeEditorSection.StateColours)
                if (curatedCircular) {
                    add(GaugeEditorSection.Geometry)
                    add(GaugeEditorSection.FaceAndBezel)
                    add(GaugeEditorSection.ScaleAndTicks)
                    add(GaugeEditorSection.LabelsAndText)
                    add(GaugeEditorSection.ZonesAndMarkers)
                    add(GaugeEditorSection.NeedleAndIndicator)
                }
            }
            if (gauge.isReadout) add(GaugeEditorSection.Typography)
            if (gauge.isLabel) add(GaugeEditorSection.LabelTypography)
            if (gauge.isPictogram) add(GaugeEditorSection.PictogramArt)
            if (!readOnly && !transient) add(GaugeEditorSection.Palette)
        }
        val paletteActions = GaugeEditorSection.Palette in allSections
        val sections = when (mode) {
            GaugeEditorMode.Advanced -> allSections
            GaugeEditorMode.Basic -> {
                val core = allSections.filter { it in BASIC_CORE_SECTIONS }
                if (core.isEmpty()) {
                    emptyList()
                } else {
                    core + if (paletteActions) listOf(GaugeEditorSection.Palette) else emptyList()
                }
            }
        }
        return GaugeEditorLayout(
            sections = sections,
            showFactoryNotice = readOnly && !transient,
            mode = mode,
            basicEmpty = mode == GaugeEditorMode.Basic && sections.isEmpty(),
            paletteActions = paletteActions,
        )
    }

    /**
     * The complete ordered LazyColumn item plan for one gauge-editor opening.
     * Every section is one scrolling content item; the current section title
     * is a pinned bar outside the list (never a Compose `stickyHeader`, whose
     * pinned-header choice picks a focused, pinned item's section and shows
     * the wrong title after a jump). Pure so every variant's item keys can be
     * pinned unique off-device: the bottom filler is a single trailing entry,
     * never emitted inside the per-section loop (duplicate Compose keys crash
     * the editor on scroll).
     */
    fun listItems(
        sections: List<GaugeEditorSection>,
        hasMissingDocument: Boolean,
        showFactoryNotice: Boolean,
        basicEmpty: Boolean = false,
    ): List<GaugeEditorListItem> = buildList {
        if (hasMissingDocument) add(GaugeEditorListItem.MissingDocument)
        if (showFactoryNotice) add(GaugeEditorListItem.FactoryNotice)
        if (basicEmpty) add(GaugeEditorListItem.BasicEmptyNote)
        sections.forEach { section -> add(GaugeEditorListItem.Content(section)) }
        add(GaugeEditorListItem.BottomFiller)
    }

    /**
     * The list index of [section]'s scrolling content item, or null when the
     * section is not shown for this gauge. The jump chips and section menu
     * scroll to this index; shared with [listItems] so the two cannot drift.
     */
    fun itemIndexForSection(
        sections: List<GaugeEditorSection>,
        hasMissingDocument: Boolean,
        showFactoryNotice: Boolean,
        section: GaugeEditorSection,
    ): Int? {
        val position = sections.indexOf(section)
        if (position < 0) return null
        val leading = (if (hasMissingDocument) 1 else 0) + (if (showFactoryNotice) 1 else 0)
        return leading + position
    }

    /**
     * Maps a list item key (`content:<Section>`, and legacy `header:<Section>`)
     * back to the section it belongs to. Unknown keys (e.g. the factory notice)
     * return null so the caller can keep the nearest/current section highlighted.
     */
    fun sectionForKey(
        sections: List<GaugeEditorSection>,
        key: Any?,
    ): GaugeEditorSection? {
        val name = (key as? String)?.substringAfter(':', missingDelimiterValue = "") ?: return null
        if (name.isEmpty()) return null
        return sections.firstOrNull { it.name == name }
    }

    /**
     * The section the jump chips and sticky headers highlight, derived from the
     * LazyColumn's visible items (key to offset) rather than the first visible
     * item alone: the last section header at/above the viewport top wins, and
     * at the list's end ([atEnd] only when a scrollable list is clamped at its
     * bottom) the last visible section wins even if the final header cannot
     * reach the top. Pure so the chip/header sync is pinned off-device.
     */
    fun activeSection(
        sections: List<GaugeEditorSection>,
        visibleItems: List<Pair<Any?, Int>>,
        viewportStartOffset: Int = 0,
        atEnd: Boolean = false,
    ): GaugeEditorSection? {
        if (sections.isEmpty()) return null
        val visibleSections = visibleItems.mapNotNull { (key, offset) ->
            sectionForKey(sections, key)?.let { it to offset }
        }
        // At the list's end the scroll is clamped: a short trailing section's
        // header may sit below the viewport top while the preceding header is
        // still partially above it or pinned. The last visible section wins.
        if (atEnd) return visibleSections.lastOrNull()?.first ?: sections.last()
        val atOrAbove = visibleSections.lastOrNull { it.second <= viewportStartOffset }
        if (atOrAbove != null) return atOrAbove.first
        return visibleSections.firstOrNull()?.first ?: sections.first()
    }

    /**
     * The single section a refusal message is shown in (G-07): only the
     * section whose action caused it, never duplicated across the editor.
     */
    fun messageForSection(
        message: String?,
        origin: GaugeEditorSection?,
        section: GaugeEditorSection,
    ): String? = message?.takeIf { origin == section }
}
