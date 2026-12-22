package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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

    /**
     * Replace the previewed document with an edited transient copy while
     * keeping the row identity (key and title) that selected it.
     */
    fun withDocument(document: JsonObject): PaletteSelection {
        val current = preview ?: return this
        return copy(preview = current.copy(document = document))
    }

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

/**
 * The palette window's **transient edit copy** (issue #72).
 *
 * **Edit** beside Place opens the gauge editor against one of these instead of
 * a library entry or a dashboard session. The draft starts as the previewed
 * document, and every edit returns a new draft: nothing is written to the
 * library, nothing forks into Your gauges, and no dashboard session document
 * changes until Place sends [document] through the existing add path.
 *
 * Once a factory-origin document is actually edited, the copy gets a fresh
 * ordinary user id. That makes the placed result an ordinary user gauge: the
 * factory entry stays pristine, [FactoryFork]'s content match no longer
 * recognises it as the factory document, and touching the placement again in
 * the dashboard edits it directly instead of forking it.
 */
class PaletteDraft private constructor(
    /** The document as selected from the palette; never changed by an edit. */
    val source: JsonObject,
    /** The working copy served to the preview and sent to Place. */
    val document: JsonObject,
) {
    /** Whether any edit has moved the working copy away from the source. */
    val edited: Boolean get() = document != source

    /** What one transient edit did: the new draft, or why it was refused. */
    sealed interface Result {
        data class Edited(val draft: PaletteDraft) : Result

        data class Refused(val message: String) : Result
    }

    private fun commit(next: JsonObject): PaletteDraft {
        if (next == document) return this
        val id = GaugeFiles.id(next)
        val identified = if (id != null && id.startsWith(GaugeLibrary.FACTORY_ID_PREFIX)) {
            GaugeFiles.withId(next, GaugeFiles.newId())
        } else {
            next
        }
        return PaletteDraft(source, identified)
    }

    private fun accept(next: JsonObject): Result = Result.Edited(commit(next))

    /** The channel binding in the gauge document (`data.channel`). */
    fun withChannel(channel: String): Result {
        val clean = channel.trim()
        if (clean.isEmpty()) return Result.Refused("A gauge needs a channel.")
        val data = (document["data"] as? JsonObject) ?: JsonObject(emptyMap())
        val next = JsonObject(
            document + ("data" to JsonObject(data + ("channel" to JsonPrimitive(clean)))),
        )
        return accept(next)
    }

    /** The display range (`data.range`), validated like the store's write. */
    fun withRange(min: Double, max: Double): Result {
        GaugeEdits.rangeProblem(min, max)?.let { return Result.Refused(it) }
        return accept(GaugeEdits.withRange(document, min, max))
    }

    /** The units (`data.units`); blank removes them. */
    fun withUnits(units: String?): Result = accept(GaugeEdits.withUnits(document, units))

    /** Range and units as one edit, the way the editor's Apply button runs. */
    fun withRangeAndUnits(min: Double, max: Double, units: String?): Result {
        GaugeEdits.rangeProblem(min, max)?.let { return Result.Refused(it) }
        val next = GaugeEdits.withUnits(GaugeEdits.withRange(document, min, max), units)
        return accept(next)
    }

    /** The gauge response preset (`motion.preset`). */
    fun withMotionPreset(preset: String): Result {
        val clean = preset.trim()
        if (clean.isEmpty()) return Result.Refused("Choose a gauge response preset.")
        val motion = (document["motion"] as? JsonObject) ?: JsonObject(emptyMap())
        val next = JsonObject(
            document + ("motion" to JsonObject(motion + ("preset" to JsonPrimitive(clean)))),
        )
        return accept(next)
    }

    /** The standalone thresholds, zone jitter and fade. */
    fun withThresholds(
        thresholds: Thresholds.Values,
        jitter: Double?,
        fadeMs: Double?,
    ): Result {
        Thresholds.problem(thresholds)?.let { return Result.Refused(it) }
        Thresholds.marginProblem(jitter, "Jitter")?.let { return Result.Refused(it) }
        Thresholds.fadeProblem(fadeMs)?.let { return Result.Refused(it) }
        return accept(GaugeEdits.withThresholds(document, thresholds, jitter, fadeMs))
    }

    /** One base state colour of the gauge's palette. */
    fun withStateColour(token: String, colour: String?): Result {
        StateColours.problem(token, colour)?.let { return Result.Refused(it) }
        return accept(GaugeEdits.withStateColour(document, token, colour))
    }

    /** The readout family's typography and digit count. */
    fun withTypography(typography: GaugeEdits.Typography): Result {
        GaugeEdits.typographyProblem(typography)?.let { return Result.Refused(it) }
        return accept(GaugeEdits.withTypography(document, typography))
    }

    /** The label renderer's authored text and typography. */
    fun withLabelTypography(label: GaugeEdits.LabelTypography): Result {
        GaugeEdits.labelProblem(label)?.let { return Result.Refused(it) }
        return accept(GaugeEdits.withLabelTypography(document, label))
    }

    /**
     * One validated analog document edit on the transient working copy. The
     * [problem] validator runs against the current draft; a refusal leaves the
     * draft untouched. Nothing is written to the library or a dashboard session.
     */
    fun withAnalogEdit(
        problem: (JsonObject) -> String?,
        edit: (JsonObject) -> JsonObject,
    ): Result {
        problem(document)?.let { return Result.Refused(it) }
        return accept(edit(document))
    }

    /** One pictogram state's artwork; a null asset removes the slot. */
    fun withPictogramImage(state: String, asset: JsonObject?): Result {
        GaugeEdits.pictogramImageProblem(state)?.let { return Result.Refused(it) }
        return accept(GaugeEdits.withPictogramImage(document, state, asset))
    }

    /**
     * Replaces the working copy with a whole validated gauge document (issue
     * #146 Edit with AI pending draft). The source stays untouched, an edited
     * factory-origin copy still mints a fresh ordinary user id, and no library
     * entry is written.
     */
    fun withReplacedDocument(next: JsonObject): Result {
        GaugeFiles.problem(next, "That gauge")?.let { return Result.Refused(it) }
        return accept(next)
    }

    companion object {
        /** Start a transient copy of [document]; the source is not modified. */
        fun of(document: JsonObject): PaletteDraft = PaletteDraft(document, document)

        /**
         * Restores a transient draft across Activity recreation (issue #146):
         * [source] is the selected row's document and [document] the working
         * copy; neither is written anywhere by restoring.
         */
        fun restore(source: JsonObject, document: JsonObject): PaletteDraft =
            PaletteDraft(source, document)
    }
}
