package dev.gyattodash.app

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import dev.gyattodash.decoder.Backgrounds
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.BundleException
import dev.gyattodash.decoder.Bundles
import dev.gyattodash.decoder.AttributeSubset
import dev.gyattodash.decoder.ChannelManifest
import dev.gyattodash.decoder.ClipboardEntry
import dev.gyattodash.decoder.DashboardSummary
import dev.gyattodash.decoder.DefinitionConversion
import dev.gyattodash.decoder.DefinitionMatching
import dev.gyattodash.decoder.DocumentException
import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.DocumentStore.MigrationReport
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.EditSession
import dev.gyattodash.decoder.EntryDefinitionLink
import dev.gyattodash.decoder.ExportException
import dev.gyattodash.decoder.Exports
import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.OrientationLayouts
import dev.gyattodash.decoder.PastedDashboards
import dev.gyattodash.decoder.SignatureMatch
import dev.gyattodash.decoder.Thresholds
import dev.gyattodash.decoder.UnresolvedBinding
import dev.gyattodash.decoder.ZOrderCommand
import dev.gyattodash.decoder.writeAtomically
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant

/** One installed dashboard. Everything the library needs, without rendering. */
@Serializable
data class LibraryEntry(
    val id: String,
    val name: String,
    val importedAt: String,
    val pages: Int,
    val gauges: Int,
    val instances: Int = 0,
    /**
     * The phone's page-frame aspect override, width/height (issues #39, #58):
     * `null` is "match Baseline" — the aspect derived from the entry's
     * Baseline or cloned manifest (ADR 0005). Phone-side metadata; it never
     * travels in an export.
     */
    val aspect: Double? = null,
    val signature: String? = null,
    /** Linked ECU definition id (Spec #98, Ticket A item 5); null = unlinked. */
    val definitionId: String? = null,
    /** The linked definition's revision when the link was recorded. */
    val definitionVersion: Int? = null,
) {
    /** The link exposed for display, or null when the entry is unlinked. */
    val definitionLink: EntryDefinitionLink?
        get() = definitionId?.let { id -> definitionVersion?.let { EntryDefinitionLink(id, it) } }

    /** Records [link]'s definition id and version on the entry without copying its fields by hand. */
    fun withLink(link: EntryDefinitionLink?): LibraryEntry =
        copy(definitionId = link?.definitionId, definitionVersion = link?.version)
}

@Serializable
private data class LibraryIndex(
    val lastUsed: String? = null,
    val entries: List<LibraryEntry> = emptyList(),
)

/** ADR 0004's three answers to a re-import; the first is the default. */
enum class ReimportChoice {
    /** The new bundle becomes the Baseline; the phone's documents stand. */
    KeepEdits,

    /** The new bundle replaces the documents; the phone's edits are lost. */
    Adopt,

    /** The new bundle becomes a separate entry with a derived id. */
    KeepBoth,
}

/**
 * A validated bundle whose `dashboard_id` already has documents.
 *
 * Nothing has been installed when one of these is handed back: the caller
 * chooses, or dismissing the prompt drops it. [existing] is null only when the
 * index lost the entry — the documents on disk are still the truth.
 */
data class PendingImport(
    val id: String,
    val text: String,
    val existing: LibraryEntry?,
    val summary: DashboardSummary,
    val signature: String?,
)

sealed interface ImportResult {
    data class Ok(val entry: LibraryEntry, val replaced: Boolean) : ImportResult

    data class Failed(val message: String) : ImportResult

    /**
     * The bundle collides with an existing entry that has documents. ADR 0004
     * forbids installing it silently; [LibraryStore.resolve] applies the
     * user's [ReimportChoice].
     */
    data class NeedsDecision(val pending: PendingImport) : ImportResult
}

/** Creating a from-scratch dashboard: its entry, or why nothing was written. */
sealed interface CreateResult {
    data class Ok(val entry: LibraryEntry) : CreateResult

    data class Failed(val message: String) : CreateResult
}

/**
 * One pasted whole-dashboard bundle waiting in staging for Accept or Discard
 * (issue #73). Nothing is indexed yet: [entry] is the transient [LibraryEntry]
 * the dashboard screen renders read-only, and [warnings] are the channel
 * bindings the active ECU definition's manifest does not resolve (never a
 * refusal).
 */
data class StagedDashboard(
    val stagedId: String,
    val entry: LibraryEntry,
    /** The active definition cloned into staging; accept records this link. */
    val definitionLink: EntryDefinitionLink,
    val warnings: List<UnresolvedBinding>,
)

/** Staging a pasted dashboard: the staged preview, or the refusal by name. */
sealed interface StageResult {
    data class Ok(val staged: StagedDashboard) : StageResult

    data class Refused(
        val message: String,
        /**
         * Why staging was refused (Spec #172): only [RefusalReason.Validation]
         * is a validation refusal carrying **Ask AI to fix**; local/staging
         * failures stay ordinary errors.
         */
        val reason: RefusalReason,
    ) : StageResult

    /** The classification of a staging refusal (Spec #172). */
    enum class RefusalReason {
        /** Structural validation of the dashboard bundle failed. */
        Validation,

        /** No active ECU definition is selected; show the definition prompt. */
        MissingDefinition,

        /** Local storage/staging failure; an ordinary error, not a refusal notice. */
        LocalFailure,
    }
}

/** Accepting a staged dashboard into the library: the new entry, or why not. */
sealed interface AcceptResult {
    data class Ok(val entry: LibraryEntry) : AcceptResult

    data class Failed(val message: String) : AcceptResult
}

/**
 * Renaming a library entry (issue #57): the updated entry, or why nothing was
 * written. The entry is the whole record because the library sorts by name, so
 * a rename re-orders what the caller lists next.
 */
sealed interface RenameResult {
    data class Ok(val entry: LibraryEntry) : RenameResult

    data class Failed(val message: String) : RenameResult
}

/**
 * Duplicating a library entry: the independent copy just indexed, or why
 * nothing was written.
 */
sealed interface DuplicateResult {
    data class Ok(val entry: LibraryEntry) : DuplicateResult

    data class Failed(val message: String) : DuplicateResult
}

/**
 * Moving one dashboard into the durable trash for Undo: the token that names
 * it until restored or swept, or why nothing moved.
 */
sealed interface DeleteResult {
    data class Ok(val token: String) : DeleteResult

    data class Failed(val message: String) : DeleteResult
}

/**
 * Exporting a staged preview's bundle (Spec #93): the bundle text plus the
 * bindings that resolved nowhere, or the refusal (over-long preview name,
 * missing staged copy, unreadable contract).
 */
sealed interface StagedExportResult {
    data class Ok(val export: ExportText) : StagedExportResult

    data class Failed(val message: String) : StagedExportResult
}

/** Restoring a trashed dashboard: the entry put back, or why not. */
sealed interface RestoreResult {
    data class Ok(val entry: LibraryEntry) : RestoreResult

    data class Failed(val message: String) : RestoreResult
}

/** Preparing definition conversion (Spec #98 Ticket D): plan + suggested name, or why not. */
sealed interface ConversionPlanResult {
    data class Ok(
        val plan: DefinitionConversion.ConversionPlan,
        val suggestedName: String,
        val entryName: String,
        val target: EcuDefinition,
        /** The exact live dashboard document the plan was built from. */
        val dash: JsonObject,
        /** The exact live gauge documents, in document order, the plan was built from. */
        val gauges: List<JsonObject>,
        /** The dashboard's stored channel snapshot the plan was built from. */
        val sourceManifest: ChannelManifest,
    ) : ConversionPlanResult

    data class Refused(val message: String) : ConversionPlanResult
}

/** Applying conversion: the new library entry plus its mapped/left/dropped summary, or why not. */
sealed interface ConvertResult {
    data class Ok(
        val entry: LibraryEntry,
        val summary: DefinitionConversion.ConversionSummary,
    ) : ConvertResult

    data class Failed(val message: String) : ConvertResult
}

/** What a trashed entry's metadata file carries (issue #84). */
@Serializable
private data class TrashMetadata(
    val entry: LibraryEntry,
    /** Whether the index's `lastUsed` mark pointed at this entry when deleted. */
    val wasLastUsed: Boolean = false,
)

/**
 * The first-edit fork of a factory-placed gauge (issue #68 re-scope): the
 * palette entry just saved to Your gauges, the fresh gauge document id the
 * placement now uses, and the buffered session state, or the refusal.
 */
sealed interface FactoryForkOutcome {
    data class Forked(
        val gaugeId: String,
        val entry: GaugeLibrary.Entry,
        val state: EditSession.State,
    ) : FactoryForkOutcome

    data class Refused(val message: String) : FactoryForkOutcome
}

/**
 * The longest dashboard name the library accepts. It matches the 64-character
 * `dashboard_id` cap: a name and its slug travel together into every export.
 */
const val MAX_DASHBOARD_NAME_LENGTH = 64

/** A frame aspect is a positive, finite width/height; anything else is "match". */
private val USABLE_ASPECT: (Double) -> Boolean = { it.isFinite() && it > 0.0 }

/**
 * A re-bundled export before it has a destination: the bundle text and the
 * bindings that resolved nowhere. The library's save flow streams the text
 * straight into the document the user picked (issue #56), so this path needs
 * no intermediate file.
 */
data class ExportText(
    val text: String,
    val unresolved: List<Exports.Unresolved>,
)

/**
 * An export written into the app's own storage: the file a FileProvider can
 * reach, and the bindings that resolved nowhere. The latter are non-fatal —
 * their gauges travel and render unbound — but they are named so a typo'd
 * channel is discoverable.
 */
data class ExportOutcome(
    val file: File,
    val unresolved: List<Exports.Unresolved>,
)

/**
 * What opening a dashboard produced: the host's bundle, or the reason it
 * cannot be shown.
 *
 * A document that exists but does not parse is never papered over with the
 * Baseline: that would render an imported design while the library lists the
 * entry normally, with no message.
 */
sealed interface OpenResult {
    data class Ready(val bundle: Bundle, val bundleJson: String) : OpenResult

    data class Unreadable(val message: String) : OpenResult
}

/**
 * The library: each dashboard's documents plus its Baseline, under one root,
 * with a small index.
 *
 * Identity is the bundle's `dashboard_id`. The **documents** are what the
 * phone edits (ADR 0004), so a re-import of a known id never installs on its
 * own: [importText] answers [ImportResult.NeedsDecision] and [resolve] applies
 * the chosen [ReimportChoice] — swap only the Baseline (default), adopt the
 * new bundle over the documents, or keep both as separate entries. Whichever
 * is chosen, the phone's own frame-aspect setting survives on the original
 * entry; recorded orientation comes from the Baseline/source facts.
 *
 * Takes a directory rather than a `Context` so the rules below are testable on
 * the JVM; [LibraryStore] is the Android-facing wrapper.
 */
class LibraryStore(
    private val root: File,
    /**
     * The app-level gauge palette (issue #65), beside the dashboards root: one
     * `.ltgauge`-shaped JSON per saved gauge. A second root rather than a
     * subdirectory of [root] so a dashboard export/scan never mistakes the
     * palette for an entry.
     */
    private val gaugeRoot: File = File(root.absoluteFile.parentFile ?: root, "gauges"),
    /**
     * The ECU definition store (Spec #98) beside the dashboards root; entries
     * resolve their definition link against the definitions stored here.
     */
    val definitions: EcuDefinitionsStore = EcuDefinitionsStore(
        File(root.absoluteFile.parentFile ?: root, "definitions"),
    ),
    /**
     * Whether the crash-sweep maintenance runs in the constructor. MainActivity
     * defers it to the off-main launch preparation via [sweepAtLaunch] so cold
     * launch does no store maintenance on the main thread (issue #107).
     */
    private val sweepOnInit: Boolean = true,
) {

    constructor(context: Context, sweepOnInit: Boolean = true) : this(
        File(context.filesDir, "dashboards"),
        File(context.filesDir, "gauges"),
        sweepOnInit = sweepOnInit,
    )

    private val documents = DocumentStore(root)
    private val stagingDocuments = DocumentStore(documents.stagingRoot())

    /** Staged previews live in their own DocumentStore, invisible to the index. */
    private fun documentsFor(id: String): DocumentStore =
        if (documents.isStaged(id)) stagingDocuments else documents

    /** The phone's saved gauges: the palette's library half. */
    val gaugePalette = GaugeLibrary(gaugeRoot)

    /**
     * One copied gauge waiting to become a Your-gauges entry when its edit
     * session Saves. Duplicate/Paste register the copy in the session buffer
     * and queue this snapshot; no palette file is written until Save confirms
     * the gauge is still in the saved buffer (not undone, deleted or
     * discarded).
     */
    private data class PendingPaletteCopy(
        val gaugeId: String,
        val name: String,
        val document: JsonObject,
    )

    private val palettePendingLock = Any()
    private val pendingPaletteCopies = LinkedHashMap<String, MutableList<PendingPaletteCopy>>()
    private val pendingPaletteProblems = HashMap<String, String>()

    /**
     * One lock around every index read-modify-write. Index writers arrive from
     * concurrent `Dispatchers.IO` calls (`setAspect`, `markOpened`, `rename`,
     * import/resolve/create, duplicate/delete/restore);
     * without it two writers read the same snapshot and the later write drops
     * the other's update. The monitor is reentrant, so `readIndex()` may heal a
     * corrupt index under the same lock.
     */
    private val indexLock = Any()

    private val indexFile = File(root, "index.json")
    private val thumbDir = File(root, "thumbs")
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    @Volatile
    private var sweepDone = false

    init {
        if (sweepOnInit) sweepAtLaunch()
    }

    /**
     * Crash-sweep maintenance normally run by store construction, exposed so
     * launch can run it off the main thread before any read or write
     * (issue #107). Idempotent:
     * - Issue #73: a crash during a staged preview leaves a directory under the
     *   staging root; a fresh store removes it before anything reads.
     * - Spec #93: Share on a staged preview writes a temporary
     *   exports/<stagedId>.gdash copy. A crash after staging was swept must not
     *   leave that copy behind; anything still staged keeps its export.
     * - Issue #84: a fresh store settles any trash a crash left behind —
     *   committed deletions are swept, an interrupted delete is restored so the
     *   index and the documents agree again.
     */
    fun sweepAtLaunch() {
        if (sweepDone) return
        synchronized(indexLock) {
            if (sweepDone) return
            runCatching { documents.sweepStaging() }
            runCatching { sweepOrphanStagedExports() }
            runCatching { recoverTrash() }
            sweepDone = true
        }
    }

    /**
     * Removes temporary staged-preview export copies whose staged directory no
     * longer exists (Spec #93). A live staged preview keeps its copy; accept
     * and discard clean it themselves.
     */
    private fun sweepOrphanStagedExports() {
        val files = File(root, "exports").listFiles() ?: return
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(".gdash")) continue
            val id = file.name.removeSuffix(".gdash")
            if (!id.startsWith("staged-")) continue
            if (!documents.isStaged(id)) file.delete()
        }
    }

    /** Real bundles are hundreds of KB; this is a text file, not a blob store. */
    private val maxBundleBytes = 16L * 1024 * 1024

    /** A `.ltgauge` is a gauge document: a few KB, and artwork at most. */
    private val maxGaugeBytes = GaugeLibrary.MAX_DOCUMENT_BYTES

    /**
     * The one-time ADR 0004 upgrade: every frozen `<id>.gdash` +
     * `<id>.overrides.json` pair from before becomes documents with the
     * patches baked in. Idempotent and interrupt-safe; after the first run it
     * only scans for stragglers. Call once at launch, before any read.
     */
    fun migrate(): MigrationReport = documents.migrateAll()

    fun entries(): List<LibraryEntry> = readIndex().entries.sortedBy { it.name.lowercase() }

    fun lastUsed(): LibraryEntry? {
        val index = readIndex()
        return index.entries.firstOrNull { it.id == index.lastUsed }
    }

    fun entry(id: String): LibraryEntry? = readIndex().entries.firstOrNull { it.id == id }

    /** The entry's recorded definition link for display, or null when unlinked. */
    fun definitionLink(id: String): EntryDefinitionLink? = entry(id)?.definitionLink

    /**
     * The dashboards linked to definition [definitionId]. Deleting a definition
     * warns and names these; they keep their own frozen snapshots and keep
     * working unchanged.
     */
    fun linkedDashboards(definitionId: String): List<LibraryEntry> =
        entries().filter { it.definitionId == definitionId }

    /**
     * Resolves a signature against the visible stored definitions. An exact
     * match wins over trimmed, which wins over case-insensitive; the newest
     * revision wins a signature, and a tie at that revision stays unlinked
     * rather than picking silently.
     */
    private fun resolveLink(signature: String?): EntryDefinitionLink? {
        val clean = signature?.takeIf { it.isNotBlank() } ?: return null
        val stored = runCatching { definitions.definitions() }.getOrDefault(emptyList())
        return when (val matched = DefinitionMatching.match(clean, stored)) {
            is SignatureMatch.Match ->
                EntryDefinitionLink(matched.definition.id, matched.definition.revision)
            is SignatureMatch.Ambiguous, SignatureMatch.None -> null
        }
    }

    /**
     * Links existing unlinked entries to a stored definition by signature
     * (Spec #98, Ticket A item 5): exact/trimmed/case-insensitive matching,
     * newest revision, ambiguous revisions left unlinked, no stored match left
     * unlinked. Existing links are never rewritten, and the entry's frozen
     * snapshot is untouched. Returns the number of entries newly linked.
     */
    fun migrateDefinitionLinks(): Int = synchronized(indexLock) {
        val index = readIndex()
        var linked = 0
        val updated = index.entries.map { entry ->
            if (entry.definitionId != null) {
                entry
            } else {
                val link = resolveLink(entry.signature)
                if (link == null) {
                    entry
                } else {
                    linked++
                    entry.withLink(link)
                }
            }
        }
        if (linked > 0) {
            writeIndex(index.copy(entries = updated))
        }
        linked
    }

    /** Whether the entry has an imported Baseline ("Reset to Baseline" applies). */
    fun hasBaseline(id: String): Boolean =
        if (documents.isStaged(id)) false else documents.hasBaseline(id)

    /**
     * The entry's **page-frame aspect** (ADR 0005), queried at load: the
     * phone's own override when it has one (issues #39, #58), else the
     * Baseline's `viewport.aspect`, a from-scratch entry's cloned manifest, or
     * the fallback for the recorded orientation. The phone's frame-aspect
     * override ignores it.
     */
    fun frameAspect(entry: LibraryEntry): Double = frameAspect(entry, baselineAspect(entry))

    /**
     * [frameAspect] for a caller that already resolved the [baseline] — the
     * open dashboard needs both (the override for the host, the baseline for
     * the setting's "Match Baseline" label) and a Baseline can be hundreds of
     * KB, so it is read once.
     */
    fun frameAspect(entry: LibraryEntry, baseline: Double): Double =
        entry.aspect?.takeIf(USABLE_ASPECT) ?: baseline

    /**
     * The aspect the entry uses with **no override** — what "Match Baseline"
     * returns to: `viewport.aspect` from the Baseline (or the cloned
     * manifest), else the recorded orientation's fallback. Exports always
     * carry this value; the override is phone-side only.
     */
    fun baselineAspect(entry: LibraryEntry): Double =
        documentsFor(entry.id).frameAspect(entry.id)

    /**
     * The entry's **recorded orientation** (`landscape` | `portrait` |
     * `sensor`, or null when the documents record none): the Baseline hint, or
     * a phone-authored entry's cloned-manifest hint. It is a document/source
     * fact, never a phone-side entry lock.
     */
    fun recordedOrientation(entry: LibraryEntry): String? =
        documentsFor(entry.id).recordedOrientation(entry.id)

    /**
     * Sets — or, with `null`, clears — the document layout's phone-side
     * frame-aspect override. The durable copy lands in the entry's layout file
     * (so an index rebuild keeps it) and the index mirrors it for list reads. A
     * value that cannot describe a frame (zero, negative, NaN) is refused as
     * "match Baseline" rather than stored, so the host is never handed a
     * nonsense aspect.
     */
    fun setAspect(id: String, aspect: Double?) {
        val next = aspect?.takeIf(USABLE_ASPECT)
        if (!documents.isStaged(id)) {
            runCatching { documents.setDocumentFrameAspect(id, next) }
        }
        synchronized(indexLock) {
            val index = readIndex()
            writeIndex(
                index.copy(
                    entries = index.entries.map {
                        if (it.id == id) it.copy(aspect = next) else it
                    },
                ),
            )
        }
        invalidateThumbnail(id)
    }

    /**
     * Sets — or with `null`, clears — the frame-aspect override of the
     * orientation layout [orientation] currently shown on this phone. The
     * document layout's override is mirrored in the index; the alternate
     * layout's override lives only in the durable layout file. Setting the
     * alternate layout's override for the first time seeds the alternate
     * layout in the reciprocal frame (see [OrientationLayouts]).
     */
    fun setOrientationAspect(id: String, orientation: String, aspect: Double?) {
        val requested = OrientationLayouts.normalizeOrientation(orientation) ?: return
        if (documents.isStaged(id)) return
        val documentOrientation = documents.documentOrientation(id)
        // Writing an alternate override creates the layout file: carry a legacy
        // index-only document override into it first so it is not shadowed.
        if (!documents.layoutsFile(id).isFile &&
            requested != documentOrientation &&
            OrientationLayouts.usableAspect(aspect) != null
        ) {
            val legacy = entry(id)?.aspect?.takeIf(USABLE_ASPECT)
            if (legacy != null) documents.setDocumentFrameAspect(id, legacy)
        }
        documents.setOrientationFrameAspect(id, requested, aspect)
        if (requested == documentOrientation) {
            val next = aspect?.takeIf(USABLE_ASPECT)
            synchronized(indexLock) {
                val index = readIndex()
                val changed = index.entries.any { it.id == id && it.aspect != next }
                if (changed) {
                    writeIndex(
                        index.copy(
                            entries = index.entries.map {
                                if (it.id == id) it.copy(aspect = next) else it
                            },
                        ),
                    )
                }
            }
            invalidateThumbnail(id)
        }
    }

    /**
     * The entry's durable phone-side layouts: the alternate orientation layout
     * and both frame-aspect overrides. A legacy index-only document override
     * (from before the layout file existed) is still honoured until written.
     * An unreadable layout file throws [DocumentException] rather than
     * silently falling back to the unedited fit view.
     */
    fun storedLayouts(entry: LibraryEntry): OrientationLayouts.StoredLayouts =
        documentsFor(entry.id).storedLayouts(entry.id, entry.aspect)

    /** Which orientation layout the document layout belongs to. */
    fun documentOrientation(entry: LibraryEntry): String =
        OrientationLayouts.documentOrientation(recordedOrientation(entry), baselineAspect(entry))

    /** The orientation of the phone-side alternate layout. */
    fun alternateOrientation(entry: LibraryEntry): String =
        OrientationLayouts.other(documentOrientation(entry))

    /** The default frame aspect of one orientation layout (no override). */
    fun orientationAspectDefault(entry: LibraryEntry, orientation: String): Double {
        val requested = OrientationLayouts.normalizeOrientation(orientation)
            ?: documentOrientation(entry)
        val baseline = baselineAspect(entry)
        return if (requested == documentOrientation(entry)) {
            baseline
        } else {
            OrientationLayouts.reciprocal(baseline)
        }
    }

    /** The phone-side frame-aspect override of one orientation layout, or null. */
    fun orientationAspectOverride(entry: LibraryEntry, orientation: String): Double? {
        val requested = OrientationLayouts.normalizeOrientation(orientation)
            ?: documentOrientation(entry)
        val stored = storedLayouts(entry)
        return if (requested == documentOrientation(entry)) {
            stored.documentFrameAspect
        } else {
            stored.alternate?.frameAspect
        }
    }

    /** The orientation layout to render for [orientation] right now. */
    fun resolvedLayout(
        entry: LibraryEntry,
        orientation: String,
    ): OrientationLayouts.ResolvedLayout? =
        documentsFor(entry.id).resolvedLayout(entry.id, orientation, entry.aspect)

    /**
     * Resolves [id] to a visible stored ECU definition, or null when no
     * definition is active (unset, missing or hidden).
     */
    fun activeDefinition(id: String?): EcuDefinition? {
        val clean = id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val stored = runCatching { definitions.definition(clean) }.getOrNull() ?: return null
        return ActiveDefinition.resolve(clean, listOf(stored))
    }

    /**
     * Creates a phone-authored dashboard that clones [activeDefinitionId]'s
     * channels and manifest (ADR 0004, ADR 0008). The id is a
     * collision-free slug of the name; the documents are one empty page and
     * no gauges; there is no Baseline, so export re-bundles against the clone.
     * The entry records the active definition id + revision for display and
     * conversion. With no active definition, refuses with the prompt.
     */
    fun create(name: String, activeDefinitionId: String?): CreateResult {
        val clean = name.trim()
        if (clean.isEmpty()) return CreateResult.Failed("Give the dashboard a name.")
        val definition = activeDefinition(activeDefinitionId)
            ?: return CreateResult.Failed(ActiveDefinition.NONE_MESSAGE)
        return try {
            val created = documents.createAuthored(clean, definition)
            val link = EntryDefinitionLink(definition.id, definition.revision)
            val entry = LibraryEntry(
                id = created.id,
                name = created.summary.name,
                importedAt = Instant.now().toString(),
                pages = created.summary.pages,
                gauges = created.summary.gauges,
                instances = created.summary.instances,
                signature = created.signature,
            ).withLink(link)
            // On a library with no index yet, readIndex() rebuilds from the
            // documents and may already see this new entry; replace by id
            // rather than duplicating it.
            indexNewEntry(entry)
            invalidateThumbnail(entry.id)
            CreateResult.Ok(entry)
        } catch (e: BundleException) {
            CreateResult.Failed(e.message ?: "The dashboard could not be created.")
        } catch (e: Exception) {
            CreateResult.Failed("The dashboard could not be created: ${e.message}")
        }
    }

    // -- whole-dashboard authoring (issue #73) ----------------------------------

    /**
     * Structurally validates [text] and stages the pasted documents against
     * the active ECU definition ([activeDefinitionId]) under the staging root
     * — no index entry yet. The returned [StagedDashboard] carries the
     * transient [LibraryEntry] for the read-only preview and the non-blocking
     * binding warnings against that definition's manifest. With no active
     * definition, refuses with the prompt; a refusal names the failing
     * document and leaves the library and staging untouched.
     */
    fun stagePasted(text: String, activeDefinitionId: String?): StageResult {
        val dashboard = when (val checked = PastedDashboards.validate(text)) {
            is PastedDashboards.Check.Refused -> return StageResult.Refused(
                checked.message,
                StageResult.RefusalReason.Validation,
            )
            is PastedDashboards.Check.Ok -> checked.dashboard
        }
        val definition = activeDefinition(activeDefinitionId)
            ?: return StageResult.Refused(
                ActiveDefinition.NONE_MESSAGE,
                StageResult.RefusalReason.MissingDefinition,
            )
        val stagedId = documents.newStagedId()
        return try {
            val staged = documents.stagePasted(stagedId, dashboard, definition)
            val warnings = PastedDashboards.bindingWarnings(
                definition.channels,
                dashboard,
            )
            val link = EntryDefinitionLink(definition.id, definition.revision)
            val entry = LibraryEntry(
                id = stagedId,
                name = staged.summary.name,
                importedAt = Instant.now().toString(),
                pages = staged.summary.pages,
                gauges = staged.summary.gauges,
                instances = staged.summary.instances,
                signature = staged.signature,
            ).withLink(link)
            StageResult.Ok(StagedDashboard(stagedId, entry, link, warnings))
        } catch (e: BundleException) {
            documents.discardStaged(stagedId)
            StageResult.Refused(
                e.message ?: "The dashboard could not be staged.",
                StageResult.RefusalReason.LocalFailure,
            )
        } catch (e: Exception) {
            documents.discardStaged(stagedId)
            StageResult.Refused(
                "The dashboard could not be staged: ${e.message}",
                StageResult.RefusalReason.LocalFailure,
            )
        }
    }

    /**
     * Indexes a staged dashboard as a new phone-authored entry: name from
     * `dash.name`, collision-free id from its slug, orientation/viewport from
     * the pasted bundle (phone defaults when absent), signature from the
     * active definition cloned at stage time, its recorded link, and no
     * Baseline. The staged files move under the entry's own
     * directory and staging is cleaned up. A non-blank [nameOverride] (the
     * authoring Accept screen's name field) renames the accepted dash document
     * and its slug; blank keeps the dashboard's own name (#76).
     */
    fun acceptStaged(staged: StagedDashboard, nameOverride: String? = null): AcceptResult {
        val cleanOverride = nameOverride?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanOverride != null && cleanOverride.length > MAX_DASHBOARD_NAME_LENGTH) {
            return AcceptResult.Failed(
                "Names are limited to $MAX_DASHBOARD_NAME_LENGTH characters.",
            )
        }
        return try {
            val accepted = documents.acceptStaged(staged.stagedId, cleanOverride)
            val link = staged.definitionLink
            val entry = LibraryEntry(
                id = accepted.id,
                name = accepted.summary.name,
                importedAt = Instant.now().toString(),
                pages = accepted.summary.pages,
                gauges = accepted.summary.gauges,
                instances = accepted.summary.instances,
                signature = accepted.signature,
            ).withLink(link)
            // A first authored entry in an index-less library may already have
            // been rebuilt from its documents; replace by id.
            indexNewEntry(entry)
            invalidateThumbnail(staged.stagedId)
            invalidateThumbnail(entry.id)
            exportFile(staged.stagedId).delete()
            AcceptResult.Ok(entry)
        } catch (e: BundleException) {
            AcceptResult.Failed(e.message ?: "The dashboard could not be accepted.")
        } catch (e: Exception) {
            AcceptResult.Failed("The dashboard could not be accepted: ${e.message}")
        }
    }

    /** Deletes a staged dashboard's files; the library is unchanged. */
    fun discardStaged(staged: StagedDashboard): Boolean {
        invalidateThumbnail(staged.stagedId)
        exportFile(staged.stagedId).delete()
        return documents.discardStaged(staged.stagedId)
    }

    /** The live bundle: the Baseline's envelope with the current documents. */
    fun load(entry: LibraryEntry): Bundle? = when (val opened = open(entry.id)) {
        is OpenResult.Ready -> opened.bundle
        is OpenResult.Unreadable -> null
    }

    // -- definition conversion (Spec #98, Ticket D) -----------------------------

    private data class PreparedConversion(
        val entry: LibraryEntry,
        val target: EcuDefinition,
        val dash: JsonObject,
        val gauges: List<JsonObject>,
        val sourceManifest: ChannelManifest,
        val plan: DefinitionConversion.ConversionPlan,
        val suggestedName: String,
    )

    private sealed interface ConversionPrep {
        data class Ready(val value: PreparedConversion) : ConversionPrep
        data class Refused(val message: String) : ConversionPrep
    }

    private fun prepareConversion(entryId: String, activeDefinitionId: String?): ConversionPrep {
        val entry = entry(entryId)
            ?: return ConversionPrep.Refused("That dashboard is not in the library any more.")
        val target = activeDefinition(activeDefinitionId)
            ?: return ConversionPrep.Refused(ActiveDefinition.NONE_MESSAGE)
        val docs = documentsFor(entryId)
        val dash = docs.dashDocument(entryId)
            ?: return ConversionPrep.Refused("This dashboard has no readable document to convert.")
        val gauges = try {
            docs.gaugeDocumentsChecked(entryId)
        } catch (e: DocumentException) {
            return ConversionPrep.Refused(
                e.message ?: "This dashboard's gauge documents could not be read.",
            )
        } catch (e: Exception) {
            return ConversionPrep.Refused(
                "This dashboard's gauge documents could not be read: ${e.message}",
            )
        }
        try {
            docs.loadLayouts(entryId)
        } catch (e: DocumentException) {
            return ConversionPrep.Refused(
                e.message ?: "This dashboard's orientation layouts could not be read.",
            )
        } catch (e: Exception) {
            return ConversionPrep.Refused(
                "This dashboard's orientation layouts could not be read: ${e.message}",
            )
        }
        val snapshot = docs.storedManifest(entryId)
            ?: return ConversionPrep.Refused(
                "This dashboard has no readable channel snapshot to convert from.",
            )
        val plan = DefinitionConversion.plan(snapshot, target.channels, dash, gauges)
        val suggested = DefinitionConversion.convertedName(entry.name, entries().map { it.name })
        return ConversionPrep.Ready(
            PreparedConversion(entry, target, dash, gauges, snapshot, plan, suggested),
        )
    }

    /**
     * Prepares definition conversion for [entryId] against the active definition
     * [activeDefinitionId]: the mapping plan and the collision-free
     * `<Name> (converted)` suggestion. Reads only; the entry and its link are
     * untouched.
     */
    fun conversionPlan(entryId: String, activeDefinitionId: String?): ConversionPlanResult =
        when (val prep = prepareConversion(entryId, activeDefinitionId)) {
            is ConversionPrep.Refused -> ConversionPlanResult.Refused(prep.message)
            is ConversionPrep.Ready -> ConversionPlanResult.Ok(
                plan = prep.value.plan,
                suggestedName = prep.value.suggestedName,
                entryName = prep.value.entry.name,
                target = prep.value.target,
                dash = prep.value.dash,
                gauges = prep.value.gauges,
                sourceManifest = prep.value.sourceManifest,
            )
        }

    /**
     * Applies [choices] and stages a **new** library entry against the active
     * definition's frozen snapshot, named from [nameOverride] or the
     * collision-free `<Name> (converted)` suggestion. The converted dash and
     * gauges carry the mappings; left-unmapped bindings stay as written and
     * skipped bindings are dropped. The original entry, its snapshot and its
     * definition link are never modified.
     */
    fun convert(
        entryId: String,
        activeDefinitionId: String?,
        choices: Map<String, DefinitionConversion.ConversionChoice>,
        nameOverride: String? = null,
    ): ConvertResult {
        val prep = when (val prepared = prepareConversion(entryId, activeDefinitionId)) {
            is ConversionPrep.Refused -> return ConvertResult.Failed(prepared.message)
            is ConversionPrep.Ready -> prepared.value
        }
        val cleanOverride = nameOverride?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanOverride != null && cleanOverride.length > MAX_DASHBOARD_NAME_LENGTH) {
            return ConvertResult.Failed(
                "Names are limited to $MAX_DASHBOARD_NAME_LENGTH characters.",
            )
        }
        val finalName = cleanOverride
            ?: DefinitionConversion.convertedName(prep.entry.name, entries().map { it.name })
        val outcome = DefinitionConversion.apply(prep.plan, prep.dash, prep.gauges, choices)
        val convertedDash = JsonObject(outcome.dash + ("name" to JsonPrimitive(finalName)))
        // Definition conversion copies the phone-side layouts too: the
        // document override stays and the alternate layout's rects are pruned
        // to the gauges/placements the converted dash still carries.
        val sourceLayouts = try {
            storedLayouts(prep.entry)
        } catch (e: DocumentException) {
            return ConvertResult.Failed(
                e.message ?: "This dashboard's orientation layouts could not be read.",
            )
        }
        val convertedLayouts = OrientationLayouts.StoredLayouts(
            documentFrameAspect = sourceLayouts.documentFrameAspect,
            alternate = sourceLayouts.alternate?.let { alternate ->
                alternate.copy(
                    pages = OrientationLayouts.prunePages(alternate.pages, convertedDash),
                )
            },
        )
        var createdId: String? = null
        return try {
            val created = documents.createConverted(
                name = finalName,
                definition = prep.target,
                dash = convertedDash,
                gauges = outcome.gauges,
                orientation = documentsFor(entryId).recordedOrientation(entryId) ?: "sensor",
                viewport = documents.viewportHint(entryId),
                layouts = convertedLayouts.takeUnless { it.isEmpty },
            )
            createdId = created.id
            val link = EntryDefinitionLink(prep.target.id, prep.target.revision)
            val entry = LibraryEntry(
                id = created.id,
                name = created.summary.name,
                importedAt = Instant.now().toString(),
                pages = created.summary.pages,
                gauges = created.summary.gauges,
                instances = created.summary.instances,
                aspect = prep.entry.aspect,
                signature = prep.target.signature,
            ).withLink(link)
            indexNewEntry(entry)
            invalidateThumbnail(entry.id)
            ConvertResult.Ok(entry, outcome.summary)
        } catch (e: BundleException) {
            createdId?.let { documents.entryDir(it).deleteRecursively() }
            ConvertResult.Failed(e.message ?: "The dashboard could not be converted.")
        } catch (e: Exception) {
            createdId?.let { documents.entryDir(it).deleteRecursively() }
            ConvertResult.Failed("The dashboard could not be converted: ${e.message}")
        }
    }

    /**
     * Derives a Derived definition (family Derived, labelled from its
     * signature) from dashboard [entryId]'s stored manifest (Spec #98). The
     * dashboard's own snapshot is never changed.
     */
    fun deriveDefinition(entryId: String): EcuDefinitionsStore.InstallResult {
        val entry = entry(entryId)
            ?: return EcuDefinitionsStore.InstallResult.Refused(
                "That dashboard is not in the library any more.",
            )
        val manifest = documentsFor(entryId).storedManifest(entryId)
            ?: return EcuDefinitionsStore.InstallResult.Refused(
                "This dashboard has no readable channel manifest to derive a definition from.",
            )
        return definitions.deriveFromManifest(
            signature = entry.signature.orEmpty(),
            manifest = manifest,
        )
    }

    /**
     * Everything opening a dashboard needs. An entry whose documents exist but
     * cannot be read answers [OpenResult.Unreadable] **with the reason** rather
     * than falling back to a render that silently lost the user's edits.
     */
    fun open(id: String): OpenResult = try {
        // A layout file that exists and cannot be read refuses the viewer by
        // name instead of silently rendering the unedited fit view.
        documentsFor(id).loadLayouts(id)
        val text = documentsFor(id).composeBundle(id)
        if (text == null) {
            OpenResult.Unreadable(
                "This dashboard has no documents and no bundle to show. " +
                    "Re-import it to repair it.",
            )
        } else {
            OpenResult.Ready(Bundle.parse(text), text)
        }
    } catch (e: DocumentException) {
        OpenResult.Unreadable(
            e.message ?: "This dashboard could not be read. Re-import it to repair it.",
        )
    } catch (e: BundleException) {
        OpenResult.Unreadable(
            "This dashboard could not be read: ${e.message}. Re-import it to repair it.",
        )
    } catch (e: Exception) {
        // Reading the files at all can fail (a vanished directory, IO): the
        // dashboard screen must say so rather than dying in composition.
        OpenResult.Unreadable(
            "This dashboard could not be read: ${e.message ?: "the storage could not be read"}.",
        )
    }

    /**
     * What the host is served: the composed bundle, or a skipped legacy file.
     *
     * @throws DocumentException when a document exists and cannot be read.
     */
    fun bundleText(id: String): String? = documentsFor(id).composeBundle(id)

    fun markOpened(id: String) {
        synchronized(indexLock) {
            writeIndex(readIndex().copy(lastUsed = id))
        }
    }

    /**
     * Renames an entry (issue #57). The dash document's own `name` is the
     * source of truth — it is what an export carries back to LibreTune and
     * what a rebuilt index reads — so it is written first, then the index
     * entry follows through the same atomic index write as every other
     * setting. The id does not move: identity is the bundle's `dashboard_id`,
     * and renaming must not orphan the documents.
     *
     * A blank name is refused rather than repaired, and the length cap is the
     * id cap because the two travel together into every export. The library
     * sorts by name, so a rename re-orders [entries] — expected, not a bug.
     */
    fun rename(id: String, name: String): RenameResult {
        val clean = name.trim()
        if (clean.isEmpty()) return RenameResult.Failed("Give the dashboard a name.")
        if (clean.length > MAX_DASHBOARD_NAME_LENGTH) {
            return RenameResult.Failed(
                "Names are limited to $MAX_DASHBOARD_NAME_LENGTH characters.",
            )
        }
        val existing = entry(id)
            ?: return RenameResult.Failed("This dashboard is not in the library any more.")

        // The document is the source of truth and is written first. Its
        // failure means nothing happened; an index failure afterwards means
        // the document DID rename and must be reported honestly, not as if no
        // change landed.
        val stored = try {
            // A torn or missing document is refused with its repair: renaming
            // is a document write, and there is nothing readable to write to.
            documents.rename(id, clean)
                ?: return RenameResult.Failed(
                    editBlocker(id) ?: "This dashboard could not be renamed.",
                )
        } catch (e: DocumentException) {
            return RenameResult.Failed(e.message ?: "This dashboard could not be renamed.")
        } catch (e: Exception) {
            return RenameResult.Failed("The dashboard could not be renamed: ${e.message}")
        }

        return try {
            val renamed = synchronized(indexLock) {
                val index = readIndex()
                val entry = (index.entries.firstOrNull { it.id == id } ?: existing)
                    .copy(name = stored)
                writeIndex(
                    index.copy(
                        entries = index.entries.map { if (it.id == id) entry else it },
                    ),
                )
                entry
            }
            RenameResult.Ok(renamed)
        } catch (e: Exception) {
            RenameResult.Failed(
                "The dashboard's document was renamed to \"$stored\", but the " +
                    "library index could not be updated: ${e.message ?: "storage failed"}. " +
                    "Reopen the app to rebuild the list.",
            )
        }
    }

    // -- duplicate, delete-with-undo (issue #84) --------------------------------

    /**
     * Duplicates [id] into an independent entry named `"<Name> copy"`,
     * collision-suffixed inside the 64-character name cap when that name is
     * already taken. The copy gets its own fresh entry id, a rewritten dash
     * name, byte-copied gauge documents, and either a Baseline whose
     * `dashboard_id` is re-mapped to the new id (imported entries) or the
     * cloned `channels.json`/`manifest.json` (from-scratch entries). Nothing
     * links the two entries; edits and resets land in their own files.
     */
    fun duplicate(id: String): DuplicateResult = synchronized(indexLock) {
        val index = readIndex()
        val source = index.entries.firstOrNull { it.id == id }
            ?: return DuplicateResult.Failed("That dashboard is not in the library any more.")
        val name = duplicateName(source.name) { candidate ->
            index.entries.any { it.name.equals(candidate, ignoreCase = true) }
        }
        val newId = documents.freshIdForName(name)
        val summary = try {
            val layouts = storedLayouts(source)
            val copied = documents.duplicate(id, newId, name)
            if (!layouts.isEmpty) documents.saveLayouts(newId, layouts)
            copied
        } catch (e: DocumentException) {
            return DuplicateResult.Failed(e.message ?: "The dashboard could not be duplicated.")
        } catch (e: Exception) {
            return DuplicateResult.Failed(
                "The dashboard could not be duplicated: ${e.message ?: "storage failed"}",
            )
        }
        val copy = source.copy(
            id = newId,
            name = summary.name,
            importedAt = Instant.now().toString(),
            pages = summary.pages,
            gauges = summary.gauges,
            instances = summary.instances,
        )
        return try {
            invalidateThumbnail(newId)
            writeIndex(index.copy(entries = index.entries + copy))
            DuplicateResult.Ok(copy)
        } catch (e: Exception) {
            // The copy has no index row; remove its files so no orphan is left.
            runCatching { documents.entryDir(newId).deleteRecursively() }
            runCatching { documents.baselineFile(newId).delete() }
            DuplicateResult.Failed(
                "The dashboard could not be duplicated: ${e.message ?: "storage failed"}",
            )
        }
    }

    /**
     * Moves [id]'s live files (entry directory, Baseline, legacy pair,
     * thumbnail; the cached export is removed) into the durable trash under
     * the library root and removes the entry from the index atomically. Returns
     * the trash token [restoreDeleted] takes. If the index write fails the
     * files are moved back; if the process dies mid-delete, the next store's
     * init restores the files because the index still lists the id.
     */
    fun deleteForUndo(id: String): DeleteResult = synchronized(indexLock) {
        val index = readIndex()
        val entry = index.entries.firstOrNull { it.id == id }
            ?: return DeleteResult.Failed("That dashboard is not in the library any more.")
        if (!documents.isLive(id) && !documents.hasBaseline(id)) {
            return DeleteResult.Failed("This dashboard has no files to delete.")
        }
        val wasLastUsed = index.lastUsed == id
        val metadata = json.encodeToString(
            TrashMetadata.serializer(),
            TrashMetadata(entry, wasLastUsed),
        )
        val token = documents.newTrashToken()
        try {
            // Uncommitted edits are dropped with the entry; the documents
            // moved to the trash are the committed ones.
            clearPendingPaletteCopies(id)
            documents.discardSession(id)
            documents.quarantineEntry(id, metadata, token)
            movePath(thumbFile(id), trashThumbFile(token))
            movePath(thumbStampFile(id), trashThumbStampFile(token))
        } catch (e: Exception) {
            runCatching {
                movePath(trashThumbFile(token), thumbFile(id))
                movePath(trashThumbStampFile(token), thumbStampFile(id))
            }
            runCatching { documents.restoreQuarantined(token) }
            runCatching { documents.purgeQuarantined(token) }
            return DeleteResult.Failed(
                "The dashboard could not be deleted: ${e.message ?: "storage failed"}",
            )
        }
        return try {
            writeIndex(
                index.copy(
                    entries = index.entries.filterNot { it.id == id },
                    lastUsed = if (wasLastUsed) null else index.lastUsed,
                ),
            )
            runCatching { exportFile(id).delete() }
            DeleteResult.Ok(token)
        } catch (e: Exception) {
            val rolledBack = runCatching {
                documents.restoreQuarantined(token)
                movePath(trashThumbFile(token), thumbFile(id))
                movePath(trashThumbStampFile(token), thumbStampFile(id))
            }.isSuccess
            val suffix = if (rolledBack) {
                ""
            } else {
                " Its files remain in the trash."
            }
            DeleteResult.Failed(
                "The dashboard could not be deleted: ${e.message ?: "storage failed"}.$suffix",
            )
        }
    }

    /**
     * Puts a dashboard from the trash back into the library, files and index
     * exactly as deleted (same id, name, phone settings, documents, Baseline
     * and thumbnail). Unknown, malformed or already-restored tokens fail
     * cleanly. If a dashboard with that id exists again the restore refuses
     * without overwriting it, leaving the trashed copy intact.
     */
    fun restoreDeleted(token: String): RestoreResult = synchronized(indexLock) {
        val quarantined = documents.readQuarantined(token)
            ?: return RestoreResult.Failed("That deleted dashboard could not be found.")
        val metadata = try {
            json.decodeFromString(TrashMetadata.serializer(), quarantined.metadata)
        } catch (e: Exception) {
            return RestoreResult.Failed(
                "That deleted dashboard's details could not be read; its files stay in the trash.",
            )
        }
        val entry = metadata.entry
        val index = readIndex()
        if (
            index.entries.any { it.id == entry.id } ||
            documents.isLive(entry.id) ||
            documents.hasBaseline(entry.id)
        ) {
            return RestoreResult.Failed(
                "A dashboard with that id is already in the library; " +
                    "the deleted copy was left in the trash.",
            )
        }
        try {
            // Move the thumbnail out before the token directory is removed by
            // a successful restore; put it back if the restore fails.
            val trashedThumb = trashThumbFile(token)
            if (trashedThumb.isFile) movePath(trashedThumb, thumbFile(entry.id))
            val trashedStamp = trashThumbStampFile(token)
            if (trashedStamp.isFile) movePath(trashedStamp, thumbStampFile(entry.id))
            documents.restoreQuarantined(token)
        } catch (e: Exception) {
            runCatching {
                if (!documents.isLive(entry.id) && !documents.hasBaseline(entry.id)) {
                    if (thumbFile(entry.id).isFile) {
                        movePath(thumbFile(entry.id), trashThumbFile(token))
                    }
                    if (thumbStampFile(entry.id).isFile) {
                        movePath(thumbStampFile(entry.id), trashThumbStampFile(token))
                    }
                    documents.quarantineEntry(entry.id, quarantined.metadata, token)
                }
            }
            return RestoreResult.Failed(
                "The dashboard could not be restored: ${e.message ?: "storage failed"}",
            )
        }
        return try {
            writeIndex(
                index.copy(
                    entries = index.entries + entry,
                    lastUsed = if (metadata.wasLastUsed) entry.id else index.lastUsed,
                ),
            )
            RestoreResult.Ok(entry)
        } catch (e: Exception) {
            runCatching {
                if (!documents.isLive(entry.id) && !documents.hasBaseline(entry.id)) {
                    documents.quarantineEntry(entry.id, quarantined.metadata, token)
                    movePath(thumbFile(entry.id), trashThumbFile(token))
                    movePath(thumbStampFile(entry.id), trashThumbStampFile(token))
                }
            }
            RestoreResult.Failed(
                "The dashboard could not be restored: ${e.message ?: "storage failed"}",
            )
        }
    }

    /** `"<Name> copy"`, then `"<Name> copy 2"`, … within the name cap. */
    private fun duplicateName(source: String, taken: (String) -> Boolean): String {
        val trimmed = source.trim().ifEmpty { "Dashboard" }
        fun candidate(tail: String): String {
            val room = (MAX_DASHBOARD_NAME_LENGTH - tail.length).coerceAtLeast(1)
            val stem = trimmed.take(room).trimEnd().ifEmpty { "Dashboard" }
            return stem + tail
        }
        val first = candidate(" copy")
        if (!taken(first)) return first
        var n = 2
        while (true) {
            val next = candidate(" copy $n")
            if (!taken(next)) return next
            n += 1
        }
    }

    private fun trashThumbFile(token: String): File =
        File(documents.trashEntryDir(token), "thumb.png")

    private fun trashThumbStampFile(token: String): File =
        File(documents.trashEntryDir(token), "thumb.stamp")

    /**
     * Settles stale trash on store init. A token whose live entry exists again
     * is stale and swept; a token whose id is still listed by a parseable
     * index (crash before the index write) is restored so the index and its
     * documents agree; a token the index no longer lists (a committed delete
     * from a previous process) is swept because no Undo token outlives the
     * process. An unreadable or missing index restores conservatively.
     */
    private fun recoverTrash() {
        synchronized(indexLock) {
            val tokens = documents.listQuarantined()
            val known = tokens.mapTo(HashSet()) { it.token }
            // Empty/malformed trash directories were never past the metadata
            // write, so no entry files moved into them; drop them.
            documents.trashRoot().listFiles()
                ?.filter { it.isDirectory && it.name !in known }
                ?.forEach { runCatching { it.deleteRecursively() } }
            if (tokens.isEmpty()) return
            val rawIds = rawIndexIds()
            for (q in tokens) {
                val id = q.id
                val live = documents.isLive(id) || documents.hasBaseline(id)
                if (live) {
                    runCatching { documents.purgeQuarantined(q.token) }
                    continue
                }
                val interrupted = rawIds == null || id in rawIds
                if (interrupted) {
                    runCatching {
                        val trashedThumb = trashThumbFile(q.token)
                        if (trashedThumb.isFile) movePath(trashedThumb, thumbFile(id))
                        val trashedStamp = trashThumbStampFile(q.token)
                        if (trashedStamp.isFile) movePath(trashedStamp, thumbStampFile(id))
                        try {
                            documents.restoreQuarantined(q.token)
                        } catch (e: Exception) {
                            if (thumbFile(id).isFile) {
                                runCatching { movePath(thumbFile(id), trashThumbFile(q.token)) }
                            }
                            if (thumbStampFile(id).isFile) {
                                runCatching { movePath(thumbStampFile(id), trashThumbStampFile(q.token)) }
                            }
                            throw e
                        }
                    }
                } else {
                    runCatching { documents.purgeQuarantined(q.token) }
                }
            }
        }
    }

    /** The ids a parseable raw index lists, null when absent or unreadable. */
    private fun rawIndexIds(): Set<String>? {
        if (!indexFile.isFile) return null
        return try {
            val index = json.decodeFromString<LibraryIndex>(indexFile.readText())
            index.entries.mapTo(HashSet()) { it.id }
        } catch (e: Exception) {
            null
        }
    }

    // -- the dash document, the surface edits live in ---------------------------

    /** The live dash document text, or null when the entry has none. */
    fun dashJson(id: String): String? = documentsFor(id).dashJson(id)

    // -- the buffered edit session (issue #62) ----------------------------------

    /**
     * Opens the entry's buffered edit session (restoring a recovery draft when
     * one exists), or null when there is no dash document to edit.
     */
    fun openEditSession(id: String, orientation: String? = null): EditSession.State? =
        if (documents.isStaged(id)) {
            null
        } else {
            // A legacy index-only document aspect reaches the session as the
            // document layout's override so viewer and editor agree.
            documents.openSession(id, orientation, entry(id)?.aspect)
        }

    /** The committed gauge documents' text, for re-rendering after Discard. */
    fun gaugeJsonTexts(id: String): List<String> =
        documentsFor(id).gaugeDocumentsChecked(id).map { it.toString() }

    /** The session's state, or null when no session is buffering edits. */
    fun editSessionState(id: String): EditSession.State? =
        documents.sessionState(id)

    /**
     * Commits the buffer atomically, writes only the documents that changed,
     * deletes the recovery draft, and flushes queued Duplicate/Paste copies
     * into Your gauges for copies still present in the saved buffer. Returns
     * false when no session is open. A Save-time palette refusal leaves that
     * copy pending for a later Save and is surfaced through
     * [takeEditSessionPaletteProblem].
     */
    fun saveEditSession(id: String): Boolean {
        val saved = documents.saveSession(id)
        if (saved) {
            syncDocumentAspectFromLayouts(id)
            invalidateThumbnail(id)
            flushPendingPaletteCopies(id)
        }
        return saved
    }

    /**
     * Flushes queued Duplicate/Paste palette copies for [id] now that its
     * buffer is saved. A pending copy is written only when its gauge document
     * still exists in the saved buffer (an undone or deleted copy is skipped)
     * and no palette entry already carries that fresh id (a Save-to-palette
     * that happened first); a refusal leaves that copy pending so a later Save
     * can retry it, and the refusal is available through
     * [takeEditSessionPaletteProblem] for the edit surface to report.
     */
    private fun flushPendingPaletteCopies(id: String) {
        val pending = synchronized(palettePendingLock) {
            pendingPaletteCopies[id]?.toList() ?: emptyList()
        }
        if (pending.isEmpty()) {
            synchronized(palettePendingLock) { pendingPaletteProblems.remove(id) }
            return
        }
        val remaining = ArrayList<PendingPaletteCopy>()
        val problems = LinkedHashSet<String>()
        for (entry in pending) {
            val live = try {
                documents.gaugeDocument(id, entry.gaugeId)
            } catch (e: DocumentException) {
                null
            }
            if (live == null) continue
            val already = runCatching { gaugePalette.entryForGauge(entry.gaugeId) }.getOrNull()
            if (already != null) continue
            when (val saved = gaugePalette.save(entry.document, entry.name, null)) {
                is GaugeLibrary.Outcome.Ok -> Unit
                is GaugeLibrary.Outcome.Refused -> {
                    problems.add(saved.message)
                    remaining.add(entry)
                }
            }
        }
        synchronized(palettePendingLock) {
            if (remaining.isEmpty()) {
                pendingPaletteCopies.remove(id)
            } else {
                pendingPaletteCopies[id] = remaining
            }
            if (problems.isEmpty()) {
                pendingPaletteProblems.remove(id)
            } else {
                pendingPaletteProblems[id] = problems.joinToString(" ")
            }
        }
    }

    /** Reads and clears the last Save-time palette refusal for [id], if any. */
    fun takeEditSessionPaletteProblem(id: String): String? =
        synchronized(palettePendingLock) { pendingPaletteProblems.remove(id) }

    private fun clearPendingPaletteCopies(id: String) {
        synchronized(palettePendingLock) {
            pendingPaletteCopies.remove(id)
            pendingPaletteProblems.remove(id)
        }
    }

    /** Mirrors the durable document-layout override into the index entry. */
    private fun syncDocumentAspectFromLayouts(id: String) {
        // An unreadable layout file must never be read as "no override": that
        // would clear the index aspect and lose the user's frame override.
        val override = try {
            documents.loadLayouts(id).documentFrameAspect
        } catch (e: Exception) {
            return
        }
        synchronized(indexLock) {
            val index = readIndex()
            if (index.entries.none { it.id == id && it.aspect != override }) return
            writeIndex(
                index.copy(
                    entries = index.entries.map {
                        if (it.id == id) it.copy(aspect = override) else it
                    },
                ),
            )
        }
    }

    /**
     * Drops the buffer and its recovery draft; the documents were untouched.
     * Any pending Duplicate/Paste palette copies for the entry are dropped
     * with the session, so Discard never leaves copies in Your gauges.
     */
    fun discardEditSession(id: String) {
        clearPendingPaletteCopies(id)
        documents.discardSession(id)
    }

    fun undoEditSession(id: String): EditSession.State? =
        documents.undoSession(id)

    fun redoEditSession(id: String): EditSession.State? =
        documents.redoSession(id)

    /** Test seam: waits for the session's background recovery-draft write. */
    internal fun flushEditSessionScratch(id: String) {
        documents.flushScratch(id)
    }

    /** Runs [block] with every store write inside it counting as one action. */
    fun <T> batchEditSession(id: String, block: () -> T): T =
        documents.batchSession(id, block)

    /** Like [batchEditSession], but a false result restores the pre-batch buffer. */
    fun batchEditSessionOrRollback(id: String, block: () -> Boolean): Boolean =
        documents.batchSessionOrRollback(id, block)

    // -- gauge-editing overhaul actions -------------------------------------------

    /**
     * Snapshot the selected placements for the edit-session clipboard; null
     * without an open session. Pure with respect to the buffer.
     */
    fun copySelection(id: String, pageId: String, refs: List<String>): List<ClipboardEntry>? =
        documents.copySelection(id, pageId, refs)

    /**
     * Duplicate placements in one action, minting fresh independent gauge
     * documents in the dashboard and queueing each new document as its own
     * pending Your-gauges palette entry. No palette file is written here:
     * [saveEditSession] flushes the pending entries for documents still in the
     * saved buffer, and [discardEditSession] / entry deletion drop them, so a
     * Discard leaves Your gauges unchanged while a saved copy stays a
     * palette entry (and survives a later dashboard Delete). Still-invalid
     * copies are refused immediately in
     * [DocumentStore.CopyInstancesOutcome.Copied.paletteProblem] without
     * rolling back the buffered dashboard copies or source entries.
     */
    fun duplicateInstances(
        id: String,
        pageId: String,
        refs: List<String>,
    ): DocumentStore.CopyInstancesOutcome {
        val outcome = documents.duplicateInstances(id, pageId, refs)
        return queueCopiesInPalette(id, outcome)
    }

    /**
     * Paste clipboard snapshots as fresh independent gauge docs and queue
     * their pending palette entries; same buffering and failure rules as
     * [duplicateInstances].
     */
    fun pasteInstances(
        id: String,
        pageId: String,
        entries: List<ClipboardEntry>,
    ): DocumentStore.CopyInstancesOutcome {
        val outcome = documents.pasteInstances(id, pageId, entries)
        return queueCopiesInPalette(id, outcome)
    }

    private fun queueCopiesInPalette(
        id: String,
        outcome: DocumentStore.CopyInstancesOutcome,
    ): DocumentStore.CopyInstancesOutcome {
        if (outcome !is DocumentStore.CopyInstancesOutcome.Copied) return outcome
        val problems = LinkedHashSet<String>()
        val pending = ArrayList<PendingPaletteCopy>()
        for (ref in outcome.refs) {
            val document = try {
                documents.gaugeDocument(id, ref)
            } catch (e: DocumentException) {
                null
            } ?: continue
            val problem = GaugeFiles.problem(document, "That gauge")
            if (problem != null) {
                problems.add(problem)
                continue
            }
            val name = GaugeFiles.name(document) ?: ref
            pending.add(PendingPaletteCopy(ref, name, document))
        }
        if (pending.isNotEmpty()) {
            synchronized(palettePendingLock) {
                pendingPaletteCopies.getOrPut(id) { ArrayList() }.addAll(pending)
            }
        }
        return if (problems.isEmpty()) {
            outcome
        } else {
            outcome.copy(paletteProblem = problems.joinToString(" "))
        }
    }

    fun deleteInstances(
        id: String,
        pageId: String,
        refs: List<String>,
    ): DocumentStore.DeleteInstancesOutcome = documents.deleteInstances(id, pageId, refs)

    fun reorderInstances(
        id: String,
        pageId: String,
        refs: List<String>,
        command: ZOrderCommand,
    ): EditSession.State? = documents.reorderInstances(id, pageId, refs, command)

    fun canMoveInstances(
        id: String,
        pageId: String,
        refs: List<String>,
        command: ZOrderCommand,
    ): Boolean = documents.canMoveInstances(id, pageId, refs, command)

    fun groupSelected(
        id: String,
        pageId: String,
        refs: List<String>,
        anchorRef: String,
    ): DocumentStore.GroupSelectedOutcome = documents.groupSelected(id, pageId, refs, anchorRef)

    fun ungroupSelected(id: String, pageId: String, refs: List<String>): EditSession.State? =
        documents.ungroupSelected(id, pageId, refs)

    fun selectionGroupState(
        id: String,
        pageId: String,
        refs: List<String>,
    ): GroupEdits.SelectionState? = documents.selectionGroupState(id, pageId, refs)

    fun pasteGaugeAttributes(
        id: String,
        targetGaugeIds: List<String>,
        source: JsonObject,
        subset: AttributeSubset,
    ): DocumentStore.AttributePaste? {
        // A factory-placed gauge is read-only at the store until the first-edit
        // fork re-points the placement at a user copy; skip its id like a missing
        // target instead of mutating the factory placement's document.
        val editable = targetGaugeIds.filterNot { gaugePalette.isFactoryGauge(it) }
        return documents.pasteGaugeAttributes(id, editable, source, subset)
    }

    fun clearInstanceOverrides(id: String, pageId: String, gaugeRef: String): EditSession.State? =
        documents.clearInstanceOverrides(id, pageId, gaugeRef)

    fun applyLayouts(
        id: String,
        pageId: String,
        rects: Map<String, JsonObject>,
    ): EditSession.State? = documents.applyLayouts(id, pageId, rects)

    fun resetInstanceLayout(id: String, pageId: String, gaugeRef: String): EditSession.State? =
        documents.resetInstanceLayout(id, pageId, gaugeRef)

    fun setLocked(
        id: String,
        pageId: String,
        refs: List<String>,
        locked: Boolean,
    ): EditSession.State? = documents.setLocked(id, pageId, refs, locked)

    fun isInstanceLocked(id: String, pageId: String, gaugeRef: String): Boolean =
        documents.isInstanceLocked(id, pageId, gaugeRef)

    /**
     * Why the entry cannot be edited (a skipped migration, a torn document), or
     * null when its dash document is readable. The edit surface shows this
     * verbatim.
     */
    fun editBlocker(id: String): String? =
        if (documents.isStaged(id)) {
            "This pasted dashboard is a read-only preview. Accept or discard it first."
        } else {
            documents.editBlocker(id)
        }

    /** Commits a sparse patch map into the dash document; returns the new text. */
    fun patchDash(id: String, patchesJson: String): String? {
        val written = documents.patchDash(id, patchesJson)
        if (written != null) invalidateThumbnail(id)
        return written
    }

    /** The same bake in memory only — the drag preview, never persisted. */
    fun patchedDashJson(id: String, patchesJson: String): String? =
        documents.patchedDashJson(id, patchesJson)

    /** Whether the dash document has moved away from the Baseline at all. */
    fun dashDiffers(id: String): Boolean = documents.dashDiffers(id)

    /** Whether this placement resolves to a Baseline item to reset to. */
    fun canResetInstance(id: String, pageId: String, gaugeRef: String): Boolean =
        documents.canResetInstance(id, pageId, gaugeRef)

    /** "Reset to Baseline" for one instance; returns the new dash text. */
    fun resetInstance(id: String, pageId: String, gaugeRef: String): String? {
        val written = documents.resetInstance(id, pageId, gaugeRef)
        if (written != null) invalidateThumbnail(id)
        return written
    }

    /** "Reset to baseline": the whole dash document (and its gauges) from the Baseline. */
    fun resetToBaseline(id: String): Boolean {
        val reset = documents.resetToBaseline(id)
        if (reset) {
            // Reset clears the document layout's frame-aspect override too.
            val stillOpen = documents.sessionOpen(id)
            if (!stillOpen) syncDocumentAspectFromLayouts(id)
            invalidateThumbnail(id)
        }
        return reset
    }

    /**
     * The gauge editor's writes (issue #60): a gauge document's range and
     * units, atomically, through the same store the dash edits use.
     */
    fun gaugeFacts(id: String, gaugeId: String): GaugeEdits.Facts? =
        documents.gaugeFacts(id, gaugeId)

    /**
     * Refuses a gauge-document edit for a factory-placed gauge (issue #68).
     * The read-only rule is enforced at the store too, not only in the sheet:
     * a factory placement opens read-only in the editor, and no write path
     * can slip past that UI.
     */
    private fun factoryGaugeRefusal(gaugeId: String): GaugeEdits.Outcome? =
        if (gaugePalette.isFactoryGauge(gaugeId)) {
            GaugeEdits.Outcome.Refused(GaugeLibrary.FACTORY_READ_ONLY)
        } else {
            null
        }

    fun setGaugeRange(id: String, gaugeId: String, min: Double, max: Double): GaugeEdits.Outcome =
        invalidateOnGaugeWritten(
            id,
            factoryGaugeRefusal(gaugeId) ?: documents.setGaugeRange(id, gaugeId, min, max),
        )

    fun setGaugeUnits(id: String, gaugeId: String, units: String?): GaugeEdits.Outcome =
        invalidateOnGaugeWritten(
            id,
            factoryGaugeRefusal(gaugeId) ?: documents.setGaugeUnits(id, gaugeId, units),
        )

    private fun invalidateOnGaugeWritten(id: String, outcome: GaugeEdits.Outcome): GaugeEdits.Outcome {
        if (outcome is GaugeEdits.Outcome.Written) invalidateThumbnail(id)
        return outcome
    }

    private fun invalidateOnGroupWritten(id: String, outcome: GroupEdits.Outcome): GroupEdits.Outcome {
        if (outcome is GroupEdits.Outcome.Written) invalidateThumbnail(id)
        return outcome
    }

    /** The readout family's typography, written into the gauge document. */
    fun setGaugeTypography(
        id: String,
        gaugeId: String,
        typography: GaugeEdits.Typography,
    ): GaugeEdits.Outcome =
        invalidateOnGaugeWritten(
            id,
            factoryGaugeRefusal(gaugeId) ?: documents.setGaugeTypography(id, gaugeId, typography),
        )

    /** The label family's authored text and typography, in the gauge document. */
    fun setGaugeLabelTypography(
        id: String,
        gaugeId: String,
        label: GaugeEdits.LabelTypography,
    ): GaugeEdits.Outcome =
        invalidateOnGaugeWritten(
            id,
            factoryGaugeRefusal(gaugeId) ?: documents.setGaugeLabelTypography(id, gaugeId, label),
        )

    /** One pictogram state's artwork, in the gauge document. */
    fun setGaugePictogramImage(
        id: String,
        gaugeId: String,
        state: String,
        image: Backgrounds.PreparedImage?,
    ): GaugeEdits.Outcome =
        invalidateOnGaugeWritten(
            id,
            factoryGaugeRefusal(gaugeId)
                ?: documents.setGaugePictogramImage(id, gaugeId, state, image),
        )

    /** One validated analog/behavior gauge edit (issue #201). */
    fun setGaugeAnalog(
        id: String,
        gaugeId: String,
        problem: (JsonObject) -> String?,
        edit: (JsonObject) -> JsonObject,
    ): GaugeEdits.Outcome =
        invalidateOnGaugeWritten(
            id,
            factoryGaugeRefusal(gaugeId)
                ?: documents.setGaugeAnalog(id, gaugeId, problem, edit),
        )

    /**
     * Replaces one gauge document's whole content (issue #146 AI pending draft
     * Apply): buffered as one undoable edit-session action when a session is
     * open, with the same factory refusal every other gauge write carries.
     */
    fun replaceGaugeDocument(
        id: String,
        gaugeId: String,
        document: JsonObject,
    ): GaugeEdits.Outcome =
        invalidateOnGaugeWritten(
            id,
            factoryGaugeRefusal(gaugeId) ?: documents.replaceGaugeDocument(id, gaugeId, document),
        )

    /** The gauge's standalone thresholds, zone jitter and fade (issue #60). */
    fun setGaugeThresholds(
        id: String,
        gaugeId: String,
        thresholds: Thresholds.Values,
        jitter: Double?,
        fadeMs: Double?,
    ): GaugeEdits.Outcome =
        invalidateOnGaugeWritten(
            id,
            factoryGaugeRefusal(gaugeId)
                ?: documents.setGaugeThresholds(id, gaugeId, thresholds, jitter, fadeMs),
        )

    /** One base state colour of a standalone gauge. */
    fun setGaugeStateColour(
        id: String,
        gaugeId: String,
        token: String,
        colour: String?,
    ): GaugeEdits.Outcome =
        invalidateOnGaugeWritten(
            id,
            factoryGaugeRefusal(gaugeId)
                ?: documents.setGaugeStateColour(id, gaugeId, token, colour),
        )

    /** The placement's group, every group for the join list, and its colours. */
    fun groupSection(id: String, pageId: String, gaugeRef: String): GroupEdits.Section? =
        documents.groupSection(id, pageId, gaugeRef)

    fun createGroup(
        id: String,
        pageId: String,
        gaugeRef: String,
        name: String,
        channel: String,
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fadeMs: Double?,
        fallbacks: List<String> = emptyList(),
        range: GroupEdits.Range? = null,
    ): GroupEdits.Outcome =
        invalidateOnGroupWritten(
            id,
            documents.createGroup(
                id, pageId, gaugeRef, name, channel, thresholds, jitter, fadeMs,
                fallbacks = fallbacks, range = range,
            ),
        )

    fun joinGroup(
        id: String,
        pageId: String,
        gaugeRef: String,
        groupId: String,
    ): GroupEdits.Outcome =
        invalidateOnGroupWritten(id, documents.joinGroup(id, pageId, gaugeRef, groupId))

    fun leaveGroup(id: String, pageId: String, gaugeRef: String): GroupEdits.Outcome =
        invalidateOnGroupWritten(id, documents.leaveGroup(id, pageId, gaugeRef))

    fun setGroupThresholds(
        id: String,
        groupId: String,
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fadeMs: Double?,
        fallbacks: List<String>? = null,
        range: GroupEdits.Range? = null,
        clearRange: Boolean = false,
    ): GroupEdits.Outcome =
        invalidateOnGroupWritten(
            id,
            documents.setGroupThresholds(
                id, groupId, thresholds, jitter, fadeMs,
                fallbacks = fallbacks, range = range, clearRange = clearRange,
            ),
        )

    /** One state colour on a group member's placement. */
    fun setMemberStateColour(
        id: String,
        pageId: String,
        gaugeRef: String,
        state: String,
        colour: String?,
    ): GroupEdits.Outcome =
        invalidateOnGroupWritten(
            id,
            documents.setMemberStateColour(id, pageId, gaugeRef, state, colour),
        )

    // -- the gauge palette (issue #65) ------------------------------------------

    /**
     * The gauge document as the editor sees it (the buffer when a session is
     * open, the committed file otherwise), for Save to palette.
     */
    fun gaugeDocument(id: String, gaugeId: String): JsonObject? =
        documents.gaugeDocument(id, gaugeId)

    /** Every saved gauge, newest first. */
    fun paletteEntries(): List<GaugeLibrary.Entry> = gaugePalette.entries()

    /**
     * Seeds the curated factory gauges (issue #68): fill missing files only,
     * never overwrite a factory file or a user copy. Safe to call on every
     * launch. [sources] keys are asset names (with or without `.ltgauge`);
     * the Android asset wrapper in `FactoryGauges` reads the shipped set.
     */
    fun seedFactoryGauges(sources: Map<String, String>): GaugeLibrary.SeedReport =
        gaugePalette.seedFactory(sources)

    /** Report from [seedBundledDashboards]: bundle dashboard ids added, and asset name to refusal. */
    data class BundledSeedReport(
        val added: List<String>,
        val refused: Map<String, String>,
    )

    /**
     * Seeds the dashboards shipped with the app (`BundledDashboards`), using
     * the ordinary ADR 0004 import path so each one thaws into documents with
     * its bundle kept as a read-only Baseline (and stays fully editable).
     * Fill-missing only: a bundle whose `dashboard_id` is already in the
     * library is skipped untouched, as is a malformed asset (reported in
     * [BundledSeedReport.refused] rather than aborting launch). Safe to call
     * on every launch; [sources] keys are asset file names.
     */
    fun seedBundledDashboards(sources: Map<String, String>): BundledSeedReport {
        val added = ArrayList<String>()
        val refused = LinkedHashMap<String, String>()
        for ((assetName, text) in sources) {
            val bundle = try {
                Bundle.parse(text).also { Bundles.validateReferences(it) }
            } catch (e: BundleException) {
                refused[assetName] = e.message ?: "the bundled dashboard is not a valid bundle"
                continue
            } catch (e: Exception) {
                refused[assetName] = e.message ?: "the bundled dashboard could not be read"
                continue
            }
            val id = bundle.dashboardId
            // Existing entry (user-imported, edited or previously seeded):
            // never overwrite or prompt; fill-missing only.
            if (entry(id) != null) continue
            when (val result = importText(text)) {
                is ImportResult.Ok -> added += result.entry.id
                is ImportResult.Failed -> refused[assetName] = result.message
                // A complete document set without an index entry is healed by
                // readIndex() above; anything still asking for a decision is
                // left untouched rather than silently replaced.
                is ImportResult.NeedsDecision -> Unit
            }
        }
        return BundledSeedReport(added, refused)
    }

    /** The read-only factory entries, for the palette's Factory gauges section. */
    fun factoryPaletteEntries(): List<GaugeLibrary.Entry> = gaugePalette.factoryEntries()

    /**
     * The factory entry whose document carries [gaugeId], or null: a placed
     * gauge with one is factory-placed and opens read-only in the editor.
     */
    fun factoryPaletteEntryFor(gaugeId: String): GaugeLibrary.Entry? =
        gaugePalette.factoryEntryForGauge(gaugeId)

    /** Whether [gaugeId] names a factory gauge document. */
    fun isFactoryGauge(gaugeId: String): Boolean = gaugePalette.isFactoryGauge(gaugeId)

    /**
     * Fork-on-first-edit (issue #68 re-scope): duplicates the factory palette
     * entry behind a placed factory gauge into a fresh, editable Your-gauges
     * entry through [GaugeLibrary.duplicate], then swaps the placement's gauge
     * document and every reference to it in the buffered session for the
     * copy's fresh document id in one undoable action. The factory entry and
     * its file stay untouched, and re-seeding is unchanged. Returns the new
     * gauge id (which is also the new placement `gauge_ref`).
     */
    fun forkFactoryGauge(id: String, gaugeId: String): FactoryForkOutcome {
        val placedDocument = try {
            documents.gaugeDocument(id, gaugeId)
        } catch (e: DocumentException) {
            null
        }
        val source = gaugePalette.factoryEntryToFork(gaugeId, placedDocument)
            ?: return FactoryForkOutcome.Refused("This gauge is not one of the factory gauges.")
        val fork = when (val outcome = gaugePalette.duplicate(source.id)) {
            is GaugeLibrary.Outcome.Ok -> outcome.entry
            is GaugeLibrary.Outcome.Refused -> return FactoryForkOutcome.Refused(outcome.message)
        }
        return when (val replaced = documents.replaceGauge(id, gaugeId, fork.document)) {
            is DocumentStore.ReplaceGaugeOutcome.Replaced ->
                FactoryForkOutcome.Forked(replaced.gaugeId, fork, replaced.state)
            is DocumentStore.ReplaceGaugeOutcome.Refused -> {
                // The placement could not switch to the copy: do not leave a
                // stray duplicate in Your gauges.
                runCatching { gaugePalette.delete(fork.id) }
                FactoryForkOutcome.Refused(replaced.message)
            }
        }
    }

    /** The one palette entry a gauge document came from, when exactly one does. */
    fun paletteOriginFor(gaugeId: String): GaugeLibrary.Entry? =
        gaugePalette.entryForGauge(gaugeId)

    /**
     * Saves a tuned gauge document into the palette (issue #65). [overwrite] is
     * the entry id the editor offered to replace; null saves a new entry named
     * [name]. The document's id and tuned fields travel verbatim.
     */
    fun saveGaugeToPalette(
        document: JsonObject,
        name: String,
        overwrite: String? = null,
    ): GaugeLibrary.Outcome = gaugePalette.save(document, name, overwrite)

    fun duplicatePaletteGauge(id: String): GaugeLibrary.Outcome = gaugePalette.duplicate(id)

    fun renamePaletteGauge(id: String, name: String): GaugeLibrary.Outcome =
        gaugePalette.rename(id, name)

    fun deletePaletteGauge(id: String): Boolean = gaugePalette.delete(id)

    /** The `.ltgauge` text of one palette entry, or null when it is gone. */
    fun paletteExportText(id: String): String? = gaugePalette.exportText(id)

    /** Reads the `.ltgauge` the user picked into the palette. */
    fun importPaletteGauge(uri: Uri, resolver: ContentResolver): GaugeLibrary.Outcome {
        val bytes = readBytes(uri, resolver, maxGaugeBytes)
            ?: return GaugeLibrary.Outcome.Refused("The file could not be opened.")
        if (bytes.size > maxGaugeBytes) {
            return GaugeLibrary.Outcome.Refused(GaugeLibrary.TOO_LARGE)
        }
        return gaugePalette.importText(bytes.decodeToString())
    }

    /**
     * The palette's Paste gauge JSON field (issue #69): the same reader,
     * sandbox gate and 4 MB / finite-value refusals as a `.ltgauge` file import.
     * The part worth testing: text in, imported or refused by name.
     */
    fun importPaletteGaugeText(text: String): GaugeLibrary.Outcome =
        gaugePalette.importText(text)

    /**
     * Adds one gauge document and one placement through the buffered edit
     * session: the palette's tap is one undo step and Discard leaves the dash
     * byte-unchanged.
     */
    fun addGaugeToSession(
        id: String,
        pageId: String,
        document: JsonObject,
        placement: GaugeFiles.Placement = GaugeFiles.centrePlacement(),
    ): DocumentStore.AddGaugeOutcome {
        val documentId = GaugeFiles.id(document)
        // Placing the same factory gauge twice collides on its document id;
        // mint the second placement's id under the factory prefix so it is
        // still recognised as factory-placed (read-only) rather than turning
        // into an editable copy by accident.
        val prepared = if (
            documentId != null &&
            isFactoryGauge(documentId) &&
            runCatching { documents.gaugeDocument(id, documentId) }.getOrNull() != null
        ) {
            GaugeFiles.withId(document, freshFactoryPlacementId())
        } else {
            document
        }
        return documents.addGauge(id, pageId, prepared, placement)
    }

    /** A fresh ULID under the factory prefix for a second factory placement. */
    private fun freshFactoryPlacementId(): String {
        val alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        val random = java.security.SecureRandom()
        val suffix = buildString(16) {
            repeat(16) { append(alphabet[random.nextInt(alphabet.length)]) }
        }
        return GaugeLibrary.FACTORY_ID_PREFIX + suffix
    }

    /** The type starters: one blank gauge document per curated renderer. */
    fun starter(renderer: String): JsonObject? = GaugeFiles.starter(renderer)

    /** The curated renderer ids and their human labels, in engine order. */
    fun starterRenderers(): List<Pair<String, String>> =
        GaugeFiles.STARTER_RENDERERS.map { it to GaugeFiles.starterLabel(it) }


    /**
     * Commits one page background — colour and/or image — into the dash
     * document, upserting the imported image's asset in the same write.
     * Returns the new dash text.
     */
    fun setPageBackground(
        id: String,
        pageId: String,
        color: String?,
        image: String?,
        imageAsset: JsonObject? = null,
    ): String? {
        val written = documents.setPageBackground(id, pageId, color, image, imageAsset)
        if (written != null) invalidateThumbnail(id)
        return written
    }

    /**
     * Removes a page's background image and prunes its asset when no other
     * page shares it. Returns the new dash text.
     */
    fun clearPageBackgroundImage(id: String, pageId: String): String? {
        val written = documents.clearPageBackgroundImage(id, pageId)
        if (written != null) invalidateThumbnail(id)
        return written
    }

    /** Where an exported bundle lands; [export] writes it, existence is not implied. */
    fun exportFile(id: String): File = File(root, "exports/$id.gdash")

    /**
     * Exports a staged whole-dashboard preview's bundle without accepting it
     * (Spec #93). Uses the cloned active-definition channels block, validates
     * the composed bundle, reports unresolved bindings, and never leaks the `staged-…` id
     * as `dashboard_id` (the exported id is the slug of the effective name).
     * A non-blank [nameOverride] applies the preview's editable name (max
     * [MAX_DASHBOARD_NAME_LENGTH] characters, same as accept/rename) to the
     * exported dash/slug without touching staging.
     *
     * @return [StagedExportResult.Ok] with the text + unresolved report, or
     *   [StagedExportResult.Failed] with the refusal wording.
     */
    fun exportStagedText(
        stagedId: String,
        nameOverride: String? = null,
    ): StagedExportResult {
        val cleanOverride = nameOverride?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanOverride != null && cleanOverride.length > MAX_DASHBOARD_NAME_LENGTH) {
            return StagedExportResult.Failed(
                "Names are limited to $MAX_DASHBOARD_NAME_LENGTH characters.",
            )
        }
        if (!documents.isStaged(stagedId)) {
            return StagedExportResult.Failed("This staged dashboard is no longer available.")
        }
        return try {
            val result = documents.exportStagedBundle(
                stagedId = stagedId,
                exporterVersion = BuildConfig.VERSION_NAME,
                nameOverride = cleanOverride,
            )
            logUnresolved("export", stagedId, result.unresolved)
            StagedExportResult.Ok(ExportText(result.text, result.unresolved))
        } catch (e: ExportException) {
            StagedExportResult.Failed(e.message ?: "The preview could not be exported.")
        } catch (e: DocumentException) {
            StagedExportResult.Failed(e.message ?: "The preview could not be exported.")
        } catch (e: Exception) {
            StagedExportResult.Failed(
                "The preview could not be exported: ${e.message ?: "storage failed"}",
            )
        }
    }

    /**
     * Re-bundles the entry's live documents against its Baseline (ADR 0004)
     * and returns the text, writing nothing. A staged preview id is routed
     * through [exportStagedText] (honouring [nameOverride] for the preview's
     * editable name) so the same call works before Accept; for an accepted
     * entry [nameOverride] is ignored — rename the entry with [rename].
     *
     * A binding the Baseline cannot resolve is skipped, not fatal: the export
     * still lands and the gauges travel unbound. What was skipped is logged
     * here and returned for the caller to show.
     *
     * @throws dev.gyattodash.decoder.ExportException when the entry has no
     *   documents, no channel contract, an invalid staged name override, or a
     *   document that cannot be read.
     */
    fun exportText(id: String, nameOverride: String? = null): ExportText {
        if (documents.isStaged(id)) {
            return when (val staged = exportStagedText(id, nameOverride)) {
                is StagedExportResult.Ok -> staged.export
                is StagedExportResult.Failed -> throw ExportException(staged.message)
            }
        }
        val result = documents.exportBundle(id, BuildConfig.VERSION_NAME)
        logUnresolved("export", id, result.unresolved)
        return ExportText(result.text, result.unresolved)
    }

    /**
     * [exportText] written into the app's own storage, where a FileProvider
     * can reach it. The library's Export action no longer uses this: it calls
     * [exportText] and streams straight to the document the user picked (issue
     * #56), so no intermediate copy is written for a save. The pair stays as
     * the store-level export for anything that wants the copy on disk.
     *
     * For a staged preview [nameOverride] is applied as in [exportText], and
     * the temporary `exports/<stagedId>.gdash` copy is deleted by Accept or
     * Discard.
     */
    fun export(id: String, nameOverride: String? = null): ExportOutcome {
        val exported = exportText(id, nameOverride)
        val file = exportFile(id)
        writeAtomically(file, exported.text)
        return ExportOutcome(file, exported.unresolved)
    }

    private fun logUnresolved(
        tag: String,
        id: String,
        unresolved: List<Exports.Unresolved>,
    ) {
        if (unresolved.isEmpty()) return
        Diag.event(
            tag,
            "$id skipped ${unresolved.size} unresolved binding(s): " +
                unresolved.joinToString(", ") { "${it.gauge}=${it.channel}" },
        )
    }

    /**
     * Streams an export into the document the system's create-document picker
     * returned (issue #56). The picker owns the file name and the destination;
     * nothing is written before it hands back a Uri, so dismissing it costs
     * nothing.
     *
     * @throws java.io.IOException when the destination cannot be opened or
     *   written — the surface says so rather than losing the export silently.
     */
    fun exportTo(uri: Uri, resolver: ContentResolver, text: String) {
        val stream = resolver.openOutputStream(uri)
            ?: throw IOException("The chosen location could not be opened.")
        stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    /** Where a rendered first page is cached; existence is not implied. */
    fun thumbFile(id: String): File = File(thumbDir, "$id.png")

    /** The sidecar recording which document fingerprint [thumbFile] was made from. */
    fun thumbStampFile(id: String): File = File(thumbDir, "$id.stamp")

    /** The stored freshness stamp for an entry's cached thumbnail, if any. */
    fun thumbnailStamp(id: String): String? =
        if (documents.isStaged(id)) {
            null
        } else {
            thumbStampFile(id).takeIf { it.isFile }?.let { file ->
                runCatching { file.readText() }.getOrNull()
            }
        }

    /** Drops an entry's cached render and its freshness stamp. */
    fun invalidateThumbnail(id: String) {
        runCatching { thumbFile(id).delete() }
        runCatching { thumbStampFile(id).delete() }
    }

    /** A rendered thumbnail, if one has been cached (the renderer writes these). */
    fun thumbnail(id: String): File? =
        if (documents.isStaged(id)) null else thumbFile(id).takeIf { it.isFile }

    /**
     * The stored-document source for an entry's thumbnail: the composed bundle,
     * the resolved page-frame aspect, and a content fingerprint over both (plus
     * the stamp version). Null when the entry is staged, has no readable
     * documents, or cannot describe a frame.
     */
    fun thumbnailDocument(entry: LibraryEntry): ThumbnailDocument? {
        if (documents.isStaged(entry.id)) return null
        return try {
            val text = documentsFor(entry.id).composeBundle(entry.id) ?: return null
            val aspect = frameAspect(entry)
            val digest = MessageDigest.getInstance("SHA-256")
            fun feed(value: String) {
                digest.update(value.toByteArray(Charsets.UTF_8))
                digest.update(0)
            }
            feed("gyatt-thumbnail-v${ThumbnailRules.STAMP_VERSION}")
            feed(aspect.toString())
            feed(text)
            val hex = digest.digest().joinToString("") { byte ->
                (byte.toInt() and 0xff).toString(16).padStart(2, '0')
            }
            ThumbnailDocument(hex, text, aspect)
        } catch (e: Exception) {
            null
        }
    }

    /** The content fingerprint of [entry]'s thumbnail source, or null when unreadable. */
    fun thumbnailFingerprint(entry: LibraryEntry): String? =
        thumbnailDocument(entry)?.fingerprint

    /**
     * Commits a renderer's temporary PNG for [fingerprint] as the cached
     * thumbnail under [id], but only while the stored documents still carry
     * that fingerprint: a render that raced a document change is discarded so
     * a stale frame can never be stamped fresh. The sidecar stamp is written
     * after the PNG, so an interrupted commit re-renders instead of lying.
     */
    fun commitThumbnail(id: String, fingerprint: String, rendered: File): Boolean {
        if (!rendered.isFile) return false
        val current = entry(id)?.let { thumbnailDocument(it) } ?: return false
        if (current.fingerprint != fingerprint) return false
        return try {
            if (!thumbDir.isDirectory && !thumbDir.mkdirs()) return false
            val target = thumbFile(id)
            val temporary = File(thumbDir, "$id.png.tmp")
            rendered.copyTo(temporary, overwrite = true)
            if (target.exists() && !target.delete()) {
                temporary.delete()
                return false
            }
            if (!temporary.renameTo(target)) {
                temporary.delete()
                return false
            }
            writeAtomically(thumbStampFile(id), ThumbnailRules.stampFor(fingerprint))
            // Re-check after the write: a document save that raced the commit
            // must leave no fresh-looking old PNG behind.
            val after = entry(id)?.let { thumbnailDocument(it) }
            if (after?.fingerprint != fingerprint) {
                invalidateThumbnail(id)
                return false
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Read the document the user picked, then install it. */
    fun import(uri: Uri, resolver: ContentResolver): ImportResult {
        val bytes = try {
            readBytes(uri, resolver, maxBundleBytes)
                ?: return ImportResult.Failed("The file could not be opened.")
        } catch (e: Exception) {
            return ImportResult.Failed("The file could not be read: ${e.message}")
        }
        if (bytes.size > maxBundleBytes) {
            return ImportResult.Failed("That file is larger than 16 MB — not a dashboard bundle.")
        }
        return importBytes(bytes)
    }

    /**
     * The bytes of a picked document, read up to [limit] + 1 so an oversized
     * file is detectable. A wiped picker result (null stream) also reads null.
     */
    private fun readBytes(uri: Uri, resolver: ContentResolver, limit: Long): ByteArray? =
        resolver.openInputStream(uri)?.use { stream ->
            val buffer = ByteArray(limit.toInt() + 1)
            var read = 0
            while (read < buffer.size) {
                val n = stream.read(buffer, read, buffer.size - read)
                if (n < 0) break
                read += n
            }
            buffer.copyOf(read)
        }

    /** The part worth testing: text in, installed or refused. */
    fun importText(text: String): ImportResult = importBytes(text.toByteArray(Charsets.UTF_8))

    private fun importBytes(bytes: ByteArray): ImportResult {
        val text = bytes.decodeToString()
        val bundle = try {
            Bundle.parse(text)
        } catch (e: BundleException) {
            return ImportResult.Failed(e.message ?: "That is not a Gyatt-O-Dash bundle.")
        }

        val freshSummary = try {
            Bundles.validateReferences(bundle)
            Bundles.summary(bundle)
        } catch (e: BundleException) {
            return ImportResult.Failed(e.message ?: "The bundle is damaged.")
        }

        val id = bundle.dashboardId
        if (documents.documentsComplete(id)) {
            // ADR 0004: a re-import against standing documents is the user's
            // decision, so nothing is written before the prompt is answered.
            // Dismissing it installs nothing at all.
            //
            // "Standing" means complete and readable. A half-written thaw (an
            // interrupted import) must not be offered as "keep my edits": the
            // document set can never render, and the fresh-thaw path below
            // repairs it from the bundle the user just picked.
            return ImportResult.NeedsDecision(
                PendingImport(
                    id = id,
                    text = text,
                    existing = entry(id),
                    summary = freshSummary,
                    signature = bundle.iniSignature,
                ),
            )
        }

        root.mkdirs()
        // Read the index before the thaw writes the entry: a rebuild-on-read
        // would otherwise see the documents this import is about to create and
        // report a fresh install as a replacement.
        val existing = readIndex().entries.firstOrNull { it.id == id }
        val hadStorage = documents.isLive(id) || documents.hasBaseline(id)
        // A fresh install — or the frozen-bundle era's pair, whose patches
        // bake into the thawed documents and whose files go away. A sidecar
        // that cannot be read refuses the install before anything is written:
        // it is the only copy of the user's pre-migration edits.
        val sidecar = documents.sidecarFile(id).takeIf { it.isFile }?.readText()
        return try {
            documents.thaw(bundle, bytes, sidecar)
            // A fresh install invalidates any cached render.
            invalidateThumbnail(id)

            val entry = synchronized(indexLock) {
                val index = readIndex()
                val previous = index.entries.firstOrNull { it.id == id } ?: existing
                val entry = entryFor(
                    id,
                    freshSummary,
                    bundle.iniSignature,
                    previous,
                )
                writeIndex(
                    index.copy(entries = index.entries.filterNot { it.id == entry.id } + entry),
                )
                entry
            }
            ImportResult.Ok(entry, replaced = existing != null || hadStorage)
        } catch (e: DocumentException) {
            ImportResult.Failed(e.message ?: "The bundle could not be installed.")
        } catch (e: Exception) {
            ImportResult.Failed("The bundle could not be installed: ${e.message}")
        }
    }

    /**
     * Applies the answer to a [PendingImport]. The file work is
     * [DocumentStore]'s; this keeps the index and the phone's own frame-aspect
     * setting on the original entry, whichever answer was given. Recorded
     * orientation comes from the Baseline/source facts.
     */
    fun resolve(pending: PendingImport, choice: ReimportChoice): ImportResult {
        return try {
            when (choice) {
                ReimportChoice.KeepEdits -> {
                    val summary = documents.reimportNewBaseline(pending.id, pending.text)
                    val (entry, replaced) = synchronized(indexLock) {
                        val index = readIndex()
                        val previous =
                            index.entries.firstOrNull { it.id == pending.id } ?: pending.existing
                        val entry = entryFor(
                            pending.id, summary, pending.signature, previous,
                        )
                        replaceInIndex(index, entry)
                        entry to (previous != null)
                    }
                    ImportResult.Ok(entry, replaced = replaced)
                }

                ReimportChoice.Adopt -> {
                    val summary = documents.reimportAdopt(pending.id, pending.text)
                    val (entry, replaced) = synchronized(indexLock) {
                        val index = readIndex()
                        val previous =
                            index.entries.firstOrNull { it.id == pending.id } ?: pending.existing
                        val entry = entryFor(
                            pending.id, summary, pending.signature, previous,
                        )
                        replaceInIndex(index, entry)
                        entry to (previous != null)
                    }
                    ImportResult.Ok(entry, replaced = replaced)
                }

                ReimportChoice.KeepBoth -> {
                    val installed = documents.reimportKeepBoth(pending.id, pending.text)
                    // A separate entry is new, so it inherits the phone's
                    // settings from neither the original nor the bundle.
                    val link = resolveLink(pending.signature)
                    val entry = LibraryEntry(
                        id = installed.id,
                        name = installed.summary.name,
                        importedAt = Instant.now().toString(),
                        pages = installed.summary.pages,
                        gauges = installed.summary.gauges,
                        instances = installed.summary.instances,
                        signature = pending.signature,
                    ).withLink(link)
                    synchronized(indexLock) {
                        val index = readIndex()
                        writeIndex(index.copy(entries = index.entries + entry))
                    }
                    invalidateThumbnail(entry.id)
                    ImportResult.Ok(entry, replaced = false)
                }
            }
        } catch (e: BundleException) {
            ImportResult.Failed(e.message ?: "The bundle could not be installed.")
        } catch (e: Exception) {
            ImportResult.Failed("The bundle could not be installed: ${e.message}")
        }
    }

    /**
     * The index entry an install produces. The bundle supplies the name,
     * counts and signature; the phone owns the frame aspect, so it survives a
     * re-import of an entry the library already knew.
     */
    private fun entryFor(
        id: String,
        summary: DashboardSummary,
        signature: String?,
        previous: LibraryEntry?,
    ): LibraryEntry {
        val link = resolveLink(signature)
        return LibraryEntry(
            id = id,
            name = summary.name,
            importedAt = Instant.now().toString(),
            pages = summary.pages,
            gauges = summary.gauges,
            instances = summary.instances,
            aspect = previous?.aspect,
            signature = signature,
        ).withLink(link)
    }

    /** Adds a newly created entry to the index, replacing any rebuilt copy of it. */
    private fun indexNewEntry(entry: LibraryEntry) {
        synchronized(indexLock) {
            val index = readIndex()
            writeIndex(
                index.copy(
                    entries = index.entries.filterNot { it.id == entry.id } + entry,
                ),
            )
        }
    }

    /** Records an install on top of the old entry and drops its cached render. */
    private fun replaceInIndex(index: LibraryIndex, entry: LibraryEntry) {
        // The documents changed under the cached render, so it is stale now.
        invalidateThumbnail(entry.id)
        writeIndex(index.copy(entries = index.entries.filterNot { it.id == entry.id } + entry))
    }

    private fun readIndex(): LibraryIndex = synchronized(indexLock) {
        readIndexLocked()
    }

    private fun readIndexLocked(): LibraryIndex {
        if (!indexFile.isFile) {
            // No index is not an empty library: every entry's documents are
            // still on disk, and a legacy library has never had an index.
            return rebuiltIndex()
        }
        return try {
            val index = json.decodeFromString<LibraryIndex>(indexFile.readText())
            // The documents are the truth: an entry whose storage is gone is
            // dead — a clean-break upgrade renames them away. Treat it as
            // absent so the library opens empty rather than auto-opening into
            // a dead screen; re-importing the same id heals the entry in place.
            index.copy(entries = index.entries.filter { documents.isLive(it.id) })
        } catch (e: Exception) {
            // A corrupt index must not brick the app, and it must not open an
            // empty library either: the documents are the truth, so read them
            // back. The healed index is persisted, so the next read is cheap.
            val recovered = rebuiltIndex()
            runCatching { writeIndex(recovered) }
            recovered
        }
    }

    /**
     * The library as storage describes it: every `<id>/dash.json` or
     * `<id>.baseline.gdash` (or a legacy `<id>.gdash` the migration skipped)
     * becomes an entry, with its facts taken from the documents and, when
     * those cannot be read, from the Baseline's bundle.
     *
     * The phone-owned setting that only the index knew — the frame-aspect
     * override — falls back to "match" and last used to none. That is an
     * acceptable loss next to losing the dashboards themselves, and the first
     * settings write records it again. Recorded orientation and the frame
     * itself come back from the documents/Baseline.
     */
    private fun rebuiltIndex(): LibraryIndex {
        val dirIds = root.listFiles { file -> file.isDirectory }
            ?.map { it.name }
            .orEmpty()
        val fileIds = root.listFiles { file -> file.isFile && file.name.endsWith(".gdash") }
            ?.map { it.name.removeSuffix(".baseline.gdash").removeSuffix(".gdash") }
            .orEmpty()

        val entries = (dirIds + fileIds)
            .distinct()
            .sorted()
            .filter { id -> documents.isLive(id) || documents.hasBaseline(id) }
            .mapNotNull(::rebuiltEntry)
        return LibraryIndex(entries = entries)
    }

    /** One rebuilt entry's facts, or null when nothing about it can be read. */
    private fun rebuiltEntry(id: String): LibraryEntry? {
        val facts = documents.sourceFacts(id)
        val summary = documents.summary(id) ?: facts?.summary ?: return null
        val stamp = (documents.dashFile(id).takeIf { it.isFile }
            ?: documents.baselineFile(id).takeIf { it.isFile }
            ?: documents.legacyBundleFile(id))
            .lastModified()
        val link = resolveLink(facts?.signature)
        // The document-layout frame-aspect override is durable entry data in
        // the layout file, so an index rebuild keeps it (Spec #112).
        val documentOverride = try {
            documents.storedLayouts(id).documentFrameAspect
        } catch (e: DocumentException) {
            null
        }
        return LibraryEntry(
            id = id,
            name = summary.name,
            importedAt = if (stamp > 0) {
                Instant.ofEpochMilli(stamp).toString()
            } else {
                Instant.now().toString()
            },
            pages = summary.pages,
            gauges = summary.gauges,
            instances = summary.instances,
            aspect = documentOverride,
            signature = facts?.signature,
        ).withLink(link)
    }

    private fun writeIndex(index: LibraryIndex) {
        synchronized(indexLock) {
            root.mkdirs()
            writeAtomically(
                indexFile,
                json.encodeToString(LibraryIndex.serializer(), index),
            )
        }
    }
}

/**
 * Moves a file or directory between two paths under the library root for the
 * trash transaction, preferring the atomic rename and falling back to a copy
 * followed by removing the source only once the copy landed.
 */
private fun movePath(source: File, target: File) {
    if (!source.exists()) return
    val parent = target.parentFile
    if (parent != null && !parent.isDirectory && !parent.mkdirs()) {
        throw IOException("could not create $parent")
    }
    if (target.exists() && !target.deleteRecursively()) {
        throw IOException("could not replace ${target.name}")
    }
    if (source.renameTo(target)) return
    if (source.isDirectory) {
        source.copyRecursively(target, overwrite = true)
        if (!source.deleteRecursively()) {
            throw IOException("could not remove ${source.name}")
        }
    } else {
        source.copyTo(target, overwrite = true)
        if (!source.delete()) {
            throw IOException("could not remove ${source.name}")
        }
    }
}
