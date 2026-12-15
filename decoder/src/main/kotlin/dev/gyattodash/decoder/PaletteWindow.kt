package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonObject

/**
 * One collapsible section of the **palette window** (ADR 0006): the factory
 * renderer-family sections in the curated order, then Your gauges, then Start
 * from type. Every section starts collapsed.
 */
sealed interface PaletteSection {
    /** Stable in-memory key; never serialized and never a file name. */
    val key: String

    /** One factory renderer family (the seven curated families). */
    data class Factory(val family: GaugeFamily) : PaletteSection {
        override val key: String get() = "factory:${family.id}"
    }

    /** The user's saved gauges, newest first. */
    data object YourGauges : PaletteSection {
        override val key: String get() = "your-gauges"
    }

    /** A blank starter per curated renderer. */
    data object StartFromType : PaletteSection {
        override val key: String get() = "start-from-type"
    }

    companion object {
        /**
         * The catalogue's collapsible sections in display order: the factory
         * families [GaugeFamilies.sections] actually carries (curated order,
         * empty families omitted — unchanged), then Your gauges and Start from
         * type (always present, even empty, so their headers can expand).
         */
        fun catalogue(entries: List<GaugeLibrary.Entry>): List<PaletteSection> =
            GaugeFamilies.sections(entries.filter { it.readOnly }).map { Factory(it.family) } +
                YourGauges +
                StartFromType
    }
}

/**
 * The palette window's collapsed-by-default expansion memory (ADR 0006):
 * every section opens collapsed and a toggle is remembered in memory for the
 * app session — the same session-only precedent as the Edit bubble's resting
 * spot. Nothing is written to disk, so a fresh app start constructs a fresh
 * instance and every section is collapsed again.
 *
 * Main-thread only: the window touches it from Compose taps; no locking.
 */
class PaletteExpansion {
    private val expanded = LinkedHashSet<String>()

    /** Whether [section] is currently expanded. */
    fun isExpanded(section: PaletteSection): Boolean = section.key in expanded

    /** Flips [section]; returns true when it is now expanded. */
    fun toggle(section: PaletteSection): Boolean =
        if (expanded.remove(section.key)) {
            false
        } else {
            expanded.add(section.key)
            true
        }

    fun expand(section: PaletteSection) {
        expanded.add(section.key)
    }

    fun collapse(section: PaletteSection) {
        expanded.remove(section.key)
    }

    /** The current snapshot, for a Compose state mirror. */
    fun expandedKeys(): Set<String> = expanded.toSet()
}

/**
 * What the palette window's preview pane is showing: one row's gauge,
 * verbatim. The same document is served to the preview mount and sent to
 * Place, so what is previewed is what lands.
 */
data class PalettePreview(
    /** Stable row identity: `entry:<entry id>` or `starter:<renderer>`. */
    val key: String,
    /** Display name above the pane and in the placement toast. */
    val title: String,
    /** The exact gauge document served to the mount and placed. */
    val document: JsonObject,
)

/** The result of tapping one catalogue row. */
sealed interface PaletteSelect {
    data class Selected(val selection: PaletteSelection) : PaletteSelect

    data class Refused(val message: String) : PaletteSelect
}

/**
 * The row-to-preview selection contract (ADR 0006): nothing is selected until
 * a row is tapped (the pane shows its empty-state hint), tapping a saved or
 * factory row previews that entry's document verbatim, tapping a starter mints
 * that renderer's blank document (an unknown renderer is refused by name), and
 * a new tap replaces the previous selection. Place reads [placeableDocument].
 */
data class PaletteSelection(val preview: PalettePreview? = null) {
    val hasPreview: Boolean get() = preview != null

    /** The document Place sends, or null while nothing is selected. */
    val placeableDocument: JsonObject? get() = preview?.document

    /** Tap a factory or saved row: preview exactly its stored document. */
    fun selectEntry(entry: GaugeLibrary.Entry): PaletteSelection =
        PaletteSelection(
            PalettePreview(
                key = "entry:${entry.id}",
                title = entry.name,
                document = entry.document,
            ),
        )

    /** Tap a Start-from-type row: mint a blank document for the renderer. */
    fun selectStarter(renderer: String): PaletteSelect {
        val document = GaugeFiles.starter(renderer)
            ?: return PaletteSelect.Refused(
                "\"$renderer\" is not a renderer this build ships a starter for.",
            )
        return PaletteSelect.Selected(
            PaletteSelection(
                PalettePreview(
                    key = "starter:$renderer",
                    title = GaugeFiles.starterLabel(renderer),
                    document = document,
                ),
            ),
        )
    }

    companion object {
        /** Nothing selected: the empty-state hint until a row is tapped. */
        val NONE = PaletteSelection()
    }
}
