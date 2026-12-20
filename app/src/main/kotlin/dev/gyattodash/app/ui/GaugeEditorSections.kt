package dev.gyattodash.app

/**
 * One authored surface of the gauge editor (issue #87), in display order.
 * The enum also carries the jump-chip / section-heading wording so the sheet
 * and its navigation cannot drift apart.
 */
internal enum class GaugeEditorSection(val title: String, val chipTitle: String = title) {
    Binding("Binding"),
    GaugeResponse("Gauge response", "Response"),
    Thresholds("Thresholds"),
    Group("Group"),
    StateColours("State colours", "Colours"),
    Typography("Typography"),
    LabelTypography("Label typography", "Label"),
    PictogramArt("Pictogram art", "Pictogram"),
    Palette("Palette"),
}

/**
 * The ordered sections and view-only flags for one gauge-editor opening.
 * Pure so the renderer/factory/transient/group-member rule set is testable off
 * the device.
 */
internal data class GaugeEditorLayout(
    val sections: List<GaugeEditorSection>,
    /** A group owns the thresholds; the sheet shows the member a read-only view. */
    val thresholdsReadOnly: Boolean,
    /** Show the factory read-only banner (first edit forks a copy). */
    val showFactoryNotice: Boolean,
)

/**
 * One LazyColumn entry in the gauge editor sheet. The sheet emits its items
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

    data class Header(val section: GaugeEditorSection) : GaugeEditorListItem {
        override val key get() = "header:${section.name}"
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
 *   colours and palette.
 * - A transient pre-place copy hides Group and Palette (nothing is stored in
 *   the dashboard yet) and never shows the factory banner.
 * - A factory gauge hides Palette/Reset because its copy forks on first edit.
 */
internal object GaugeEditorSections {
    fun forGauge(
        gauge: GaugeInfo,
        readOnly: Boolean = false,
        transient: Boolean = false,
        groupMember: Boolean = false,
    ): GaugeEditorLayout {
        val sections = buildList {
            if (!gauge.isLabel) {
                add(GaugeEditorSection.Binding)
                add(GaugeEditorSection.GaugeResponse)
                add(GaugeEditorSection.Thresholds)
                if (!transient) add(GaugeEditorSection.Group)
                add(GaugeEditorSection.StateColours)
            }
            if (gauge.isReadout) add(GaugeEditorSection.Typography)
            if (gauge.isLabel) add(GaugeEditorSection.LabelTypography)
            if (gauge.isPictogram) add(GaugeEditorSection.PictogramArt)
            if (!readOnly && !transient) add(GaugeEditorSection.Palette)
        }
        return GaugeEditorLayout(
            sections = sections,
            thresholdsReadOnly = groupMember,
            showFactoryNotice = readOnly && !transient,
        )
    }

    /**
     * The complete ordered LazyColumn item plan for one gauge-editor opening.
     * Pure so every variant's item keys can be pinned unique off-device: the
     * bottom filler is a single trailing entry, never emitted inside the
     * per-section loop (duplicate Compose keys crash the sheet on scroll).
     */
    fun listItems(
        sections: List<GaugeEditorSection>,
        hasMissingDocument: Boolean,
        showFactoryNotice: Boolean,
    ): List<GaugeEditorListItem> = buildList {
        if (hasMissingDocument) add(GaugeEditorListItem.MissingDocument)
        if (showFactoryNotice) add(GaugeEditorListItem.FactoryNotice)
        sections.forEach { section ->
            add(GaugeEditorListItem.Header(section))
            add(GaugeEditorListItem.Content(section))
        }
        add(GaugeEditorListItem.BottomFiller)
    }

    /**
     * Maps a list item key (`header:<Section>` / `content:<Section>`) back to
     * the section it belongs to. Unknown keys (e.g. the factory notice) return
     * null so the caller can keep the nearest/current section highlighted.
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
     * section whose action caused it, never duplicated across the sheet.
     */
    fun messageForSection(
        message: String?,
        origin: GaugeEditorSection?,
        section: GaugeEditorSection,
    ): String? = message?.takeIf { origin == section }
}
