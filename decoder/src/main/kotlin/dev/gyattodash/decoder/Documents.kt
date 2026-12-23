package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * A persisted document exists on disk but cannot be read.
 *
 * The store's rule since the review is that absent and unreadable are
 * different facts: an absent document may fall back to a legacy render, but an
 * unreadable one must refuse by name rather than quietly serve a copy that no
 * longer carries the user's edits.
 */
class DocumentException(message: String) : Exception(message)

/**
 * The per-entry document store behind ADR 0004 ("the phone is a peer author").
 *
 * An imported bundle is **thawed**: its `dash` object and its `gauges` array
 * become plain JSON documents under `dashboards/<id>/`, one file per gauge,
 * named by the gauge's own id. The imported `.gdash` file itself is kept
 * byte-untouched as the entry's **Baseline** — read-only, the reset target.
 * There is no override sidecar in this design: a patch is baked into the dash
 * document when it lands, and "reset to bundle" reads the Baseline instead.
 *
 * A **from-scratch** dashboard (one the phone authored) has no Baseline: it
 * takes its decode contract from the **active ECU definition** instead, cloned
 * into `dashboards/<id>/channels.json` with the definition's source identity
 * beside it in `manifest.json`. The copy is self-contained, so deleting the
 * definition cannot break the entry.
 *
 * Everything here is plain JSON and `File` handling so it tests on the JVM
 * exactly the way [LibraryStore] does — the Android-facing store delegates to
 * this class over the same library root.
 */
class DocumentStore(private val root: File) {

    private val json = Json { ignoreUnknownKeys = true }

    // -- paths ------------------------------------------------------------------

    fun entryDir(id: String): File = File(root, id)
    fun dashFile(id: String): File = File(entryDir(id), "dash.json")
    fun gaugeDir(id: String): File = File(entryDir(id), "gauges")
    fun gaugeFile(id: String, gaugeId: String): File = File(gaugeDir(id), "$gaugeId.json")

    /** The imported bundle, kept byte-untouched. This is the Baseline. */
    fun baselineFile(id: String): File = File(root, "$id.baseline.gdash")

    /**
     * A **from-scratch** entry's cloned `channels` block (ADR 0004, ADR 0008).
     * It takes the place of a Baseline: the same decode contract, copied from
     * the active ECU definition rather than imported from a desktop export.
     * An entry has either this or a Baseline, never both.
     */
    fun channelsFile(id: String): File = File(entryDir(id), "channels.json")

    /**
     * The envelope-level hints a from-scratch entry carries with its channels
     * block: `source` (the definition's signature identity) and `viewport`.
     * Written beside the clone so export needs no definition at all.
     */
    fun manifestFile(id: String): File = File(entryDir(id), "manifest.json")

    /** The frozen-bundle era's files, deleted once the documents stand. */
    fun legacyBundleFile(id: String): File = File(root, "$id.gdash")
    fun sidecarFile(id: String): File = File(root, "$id.overrides.json")

    /**
     * The buffered edit session's recovery draft (issue #62): an atomic mirror
     * of the uncommitted buffer, never a document. Written after every
     * completed action, deleted on Save or Discard.
     */
    fun sessionDraftFile(id: String): File = File(entryDir(id), "session-draft.json")

    /**
     * The phone-side layout file (Spec #112, issue #114): the alternate
     * orientation layout and both orientation layouts' frame-aspect overrides.
     * Durable entry data under the entry directory, written through
     * [writeAtomically]; never exported and never part of the disposable index.
     */
    fun layoutsFile(id: String): File = File(entryDir(id), "orientation-layouts.json")

    /**
     * The entry's stored orientation layouts, or an empty store when the file
     * is absent. A file that exists but cannot be read throws
     * [DocumentException] rather than silently discarding the alternate layout
     * or an aspect override.
     */
    fun loadLayouts(id: String): OrientationLayouts.StoredLayouts {
        val file = layoutsFile(id)
        if (!file.isFile) return OrientationLayouts.StoredLayouts()
        val text = try {
            file.readText()
        } catch (e: Exception) {
            throw DocumentException(
                "This dashboard's orientation layouts could not be read. " +
                    "Re-import it to repair it.",
            )
        }
        return OrientationLayouts.decodeStored(text) ?: throw DocumentException(
            "This dashboard's orientation layouts could not be read. " +
                "Re-import it to repair it.",
        )
    }

    /**
     * The entry's durable layouts, with a legacy index-only document override
     * honoured while no layout file exists yet. The legacy value is only a
     * fallback: a readable layout file's own override takes precedence, and an
     * unreadable layout file still throws [DocumentException].
     */
    fun storedLayouts(
        id: String,
        legacyDocumentFrameAspect: Double? = null,
    ): OrientationLayouts.StoredLayouts {
        val loaded = loadLayouts(id)
        if (layoutsFile(id).isFile) return loaded
        val legacy = OrientationLayouts.usableAspect(legacyDocumentFrameAspect) ?: return loaded
        return loaded.copy(documentFrameAspect = legacy)
    }

    /** Writes the layout file atomically; an empty store removes the file. */
    fun saveLayouts(id: String, stored: OrientationLayouts.StoredLayouts) {
        val file = layoutsFile(id)
        val text = OrientationLayouts.encodeStored(stored)
        if (text == null) {
            if (file.isFile && !file.delete()) {
                throw IOException("could not remove the orientation layouts file")
            }
            return
        }
        writeAtomically(file, text)
    }

    /**
     * The phone-side placement-lock sidecar (ticket #132): the set of locked
     * placements (`pageId::gaugeRef`) for this entry. Durable entry metadata
     * under the entry directory, never part of documents or exports.
     */
    fun locksFile(id: String): File = File(entryDir(id), "placement-locks.json")

    /**
     * The entry's committed placement locks, or an empty set when the file is
     * absent. A corrupt file throws [DocumentException] rather than silently
     * unlocking placements the user locked.
     */
    fun loadLocks(id: String): Set<String> {
        val file = locksFile(id)
        if (!file.isFile) return emptySet()
        val text = try {
            file.readText()
        } catch (e: Exception) {
            throw DocumentException(
                "This dashboard's placement locks could not be read. Re-import it to repair it.",
            )
        }
        return PlacementLocks.decode(text) ?: throw DocumentException(
            "This dashboard's placement locks could not be read. Re-import it to repair it.",
        )
    }

    /** Writes the lock sidecar atomically; an empty set removes the file. */
    fun saveLocks(id: String, stored: Set<String>) {
        val file = locksFile(id)
        val text = PlacementLocks.encode(stored)
        if (text == null) {
            if (file.isFile && !file.delete()) {
                throw IOException("could not remove the placement locks file")
            }
            return
        }
        writeAtomically(file, text)
    }

    /** Sets (or clears) the document layout's phone-side frame-aspect override. */
    fun setDocumentFrameAspect(id: String, aspect: Double?) {
        val stored = loadLayouts(id)
        val next = OrientationLayouts.usableAspect(aspect)
        val updated = stored.copy(documentFrameAspect = next)
        if (updated != stored) saveLayouts(id, updated)
    }

    /**
     * Sets (or clears) the frame-aspect override for the orientation layout
     * [orientation] (which must be portrait or landscape). Setting the
     * alternate layout's override for the first time seeds the alternate
     * layout in the reciprocal frame with every rect fit-copied from the
     * document layout, so the gauge pixel shapes are preserved; clearing it
     * returns the layout to its default (the stored alternate rects stay).
     */
    fun setOrientationFrameAspect(id: String, orientation: String, aspect: Double?) {
        val requested = OrientationLayouts.normalizeOrientation(orientation) ?: return
        val documentOrientation = documentOrientation(id)
        val next = OrientationLayouts.usableAspect(aspect)
        if (requested == documentOrientation) {
            setDocumentFrameAspect(id, next)
            return
        }
        val stored = loadLayouts(id)
        val current = stored.alternate
        val updatedAlternate = when {
            next == null -> current?.copy(frameAspect = null)
            current != null -> current.copy(
                orientation = requested,
                frameAspect = next,
            )
            else -> {
                val dash = readDash(id) ?: return
                val baseline = frameAspect(id)
                val documentEffective = stored.documentFrameAspect ?: baseline
                val seeded = OrientationLayouts.seedAlternate(
                    dash = dash,
                    alternateOrientation = requested,
                    documentEffectiveAspect = documentEffective,
                    alternateDefaultAspect = OrientationLayouts.reciprocal(baseline),
                )
                seeded.copy(frameAspect = next)
            }
        }
        val updated = stored.copy(alternate = updatedAlternate)
        if (updated != stored) saveLayouts(id, updated)
    }

    // -- buffered edit sessions (issue #62) -------------------------------------

    /**
     * The entry's open edit session, if any. One session per entry: the edit
     * surface is one screen, and a second session would have no honest answer
     * for whose buffer the host is rendering.
     */
    private val sessions = HashMap<String, EditSession>()

    /**
     * Opens — or re-opens — the buffered edit session for [id], restoring a
     * recovery draft when one exists.
     *
     * The buffer starts as the **committed** dash and gauge documents. When a
     * `session-draft.json` survives a process death it is restored silently and
     * the session state carries the note "Unsaved edits restored." — silent
     * because the draft is the user's own edit and asking again would only
     * risk discarding it, visible because the data-safety contract must never
     * look like the documents changed on their own.
     *
     * A draft that cannot be read is left on disk (it is still the only copy
     * of whatever it holds) and the session opens from the documents with a
     * note naming the problem.
     *
     * Returns null when the entry has no dash document to edit. Throws
     * [DocumentException] when the dash or a gauge document is torn, exactly
     * as the read paths do — an edit surface over a half-read document is the
     * silent loss this design exists to prevent.
     */
    fun openSession(
        id: String,
        orientation: String? = null,
        /** A legacy index-only document override, honoured until Save migrates it. */
        legacyDocumentFrameAspect: Double? = null,
    ): EditSession.State? {
        val requested = OrientationLayouts.normalizeOrientation(orientation)
        val existing = sessions[id]
        if (existing != null) {
            if (requested == null || existing.layoutOrientation == requested) {
                return existing.state()
            }
            if (existing.dirty) {
                throw DocumentException(
                    "Save or discard this layout's edits before switching layouts.",
                )
            }
            // A clean session for the other orientation closes silently; the
            // new orientation opens fresh with its own (empty) history.
            sessions.remove(id)
            existing.discardScratch()
        }
        val dash = readDash(id) ?: return null
        val gauges = LinkedHashMap<String, JsonObject>()
        for (gauge in gaugeDocumentsChecked(id)) {
            val gaugeId = (gauge["id"] as? JsonPrimitive)?.contentOrNull
                ?: throw DocumentException(
                    "A gauge document in this dashboard has no id, so it cannot be edited.",
                )
            if (!FILE_ID_PATTERN.matches(gaugeId)) {
                throw DocumentException(
                    "Gauge id '$gaugeId' is not a safe document name; re-import the dashboard.",
                )
            }
            gauges[gaugeId] = gauge
        }
        val baselineDoc = baselineDocument(id)
        val baselineDash = baselineDoc?.get("dash") as? JsonObject
        val baselineGauges = (baselineDoc?.get("gauges") as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.mapNotNull { gauge ->
                val gaugeId = (gauge["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                gaugeId to gauge
            }
            ?.toMap()

        val baselineAspect = frameAspect(id)
        val documentOrientation = OrientationLayouts.documentOrientation(
            recordedOrientation(id),
            baselineAspect,
        )

        val draftFile = sessionDraftFile(id)
        val rawDraft = draftFile.takeIf { it.isFile }
        val draft = EditSession.readScratch(draftFile, id)
            ?.let { restored ->
                // A draft that outlived a completed Save may still name gauges
                // whose files that Save already deleted. They are not pending
                // deletions any more: the buffer and the documents agree.
                restored.copy(
                    removed = restored.removed.filterTo(LinkedHashSet()) { gaugeId ->
                        gaugeFile(id, gaugeId).isFile
                    },
                )
            }
        val draftProblem = if (rawDraft != null && draft == null) {
            "The unsaved draft could not be read; it was left on disk and " +
                "the committed documents were opened."
        } else {
            null
        }
        // A restored draft names the orientation layout it edits; otherwise the
        // caller's window orientation picks the layout (the document layout
        // when no orientation is given, preserving the pre-#114 contract).
        val draftLayout = draft?.layout
        val chosenOrientation = when {
            draft == null -> requested ?: documentOrientation
            draftLayout != null ->
                OrientationLayouts.normalizeOrientation(draftLayout.layoutOrientation)
                    ?: requested ?: documentOrientation
            else -> documentOrientation
        }
        // The session needs what the layout file itself carries (so Save can
        // migrate a legacy index-only override), with the legacy value passed
        // separately as the committed document override until then.
        val stored = loadLayouts(id)
        val storedAlternate = stored.alternate?.let { alternate ->
            alternate.copy(pages = OrientationLayouts.prunePages(alternate.pages, dash))
        }
        val storedLocks = loadLocks(id)
        // The legacy index value is only a fallback while no layout file exists.
        val legacy = if (layoutsFile(id).isFile) null else legacyDocumentFrameAspect
        val session = EditSession(
            entryId = id,
            scratchFile = draftFile,
            dash = dash,
            gauges = gauges,
            baselineDash = baselineDash,
            baselineGauges = baselineGauges,
            draft = draft,
            draftProblem = draftProblem,
            layout = EditSession.Layout(
                layoutOrientation = chosenOrientation,
                documentOrientation = documentOrientation,
                documentBaselineAspect = baselineAspect,
                storedLayouts = stored.copy(alternate = storedAlternate),
                legacyDocumentFrameAspect = legacy,
                storedLocks = storedLocks,
            ),
        )
        sessions[id] = session
        return session.state()
    }

    /** The open session's state, or null when no session is buffering edits. */
    fun sessionState(id: String): EditSession.State? = sessions[id]?.state()

    fun sessionOpen(id: String): Boolean = sessions.containsKey(id)

    /** Test seam: waits for the session's background recovery-draft write. */
    fun flushScratch(id: String) {
        sessions[id]?.flushScratch()
    }

    /**
     * Commits the buffer through the existing atomic write path: the dash and
     * every gauge document whose text actually changed. Untouched documents are
     * not rewritten. Only after every write landed is the draft deleted and the
     * session re-based on what is now on disk; an IO failure leaves the buffer
     * and its draft intact so nothing is lost and Save can be retried.
     */
    fun saveSession(id: String): Boolean {
        val session = sessions[id] ?: return false
        session.dashToWrite()?.let { text -> writeAtomically(dashFile(id), text) }
        for ((gaugeId, text) in session.gaugesToWrite()) {
            writeAtomically(gaugeFile(id, gaugeId), text)
        }
        for (gaugeId in session.gaugesToDelete()) {
            if (!FILE_ID_PATTERN.matches(gaugeId)) continue
            val file = gaugeFile(id, gaugeId)
            if (file.isFile && !file.delete()) {
                throw IOException("could not remove the gauge document ${file.name}")
            }
        }
        session.layoutsToWrite()?.let { layouts ->
            saveLayouts(id, layouts)
        }
        session.locksToWrite()?.let { locks ->
            saveLocks(id, locks)
        }
        session.markSaved()
        session.discardScratch()
        return true
    }

    /**
     * Drops the buffer and its draft. The committed documents were never
     * touched; the host re-renders from them. Safe to call with no session.
     */
    fun discardSession(id: String) {
        sessions.remove(id)?.discardScratch()
        // A draft can outlive its session only across a process death; a
        // deliberate Discard (or a clean exit) must remove it either way.
        sessionDraftFile(id).delete()
    }

    /** Undo one action in the buffer; returns the session state, or null. */
    fun undoSession(id: String): EditSession.State? {
        val session = sessions[id] ?: return null
        if (!session.undo()) return null
        return session.state()
    }

    /** Redo one action in the buffer; returns the session state, or null. */
    fun redoSession(id: String): EditSession.State? {
        val session = sessions[id] ?: return null
        if (!session.redo()) return null
        return session.state()
    }

    /** Several store writes as one action (a gauge editor Apply, say). */
    fun <T> batchSession(id: String, block: () -> T): T {
        val session = sessions[id] ?: return block()
        return session.batch(block)
    }

    /**
     * Several store writes as one action when [block] returns true; a false
     * result (or throw) restores the pre-batch buffer and records nothing.
     */
    fun batchSessionOrRollback(id: String, block: () -> Boolean): Boolean {
        val session = sessions[id] ?: return block()
        return session.batchOrRollback(block)
    }

    // -- adding a gauge (issue #65) ---------------------------------------------

    /** What adding a palette gauge produced: its new id and the buffer, or why not. */
    sealed interface AddGaugeOutcome {
        data class Added(val gaugeId: String, val state: EditSession.State) : AddGaugeOutcome

        data class Refused(val message: String) : AddGaugeOutcome
    }

    /**
     * Adds one gauge document and one placement **through the buffered session**
     * (issue #65): the add is one undo step, and Discard leaves the dash
     * byte-unchanged because no document was written.
     *
     * The document is validated by [GaugeFiles] first and the placement by the
     * same object, so a palette row cannot hand the host a document the format
     * does not read or a rect off the page. The caller places it; the UI passes
     * [GaugeFiles.centrePlacement].
     */
    fun addGauge(
        id: String,
        pageId: String,
        document: JsonObject,
        placement: GaugeFiles.Placement,
        otherPlacement: GaugeFiles.Placement = GaugeFiles.centrePlacement(),
    ): AddGaugeOutcome {
        GaugeFiles.problem(document, "That gauge")?.let {
            return AddGaugeOutcome.Refused(it)
        }
        GaugeFiles.placementProblem(placement)?.let {
            return AddGaugeOutcome.Refused(it)
        }
        GaugeFiles.placementProblem(otherPlacement)?.let {
            return AddGaugeOutcome.Refused(it)
        }
        val session = sessions[id]
            ?: return AddGaugeOutcome.Refused(
                "Open this dashboard's edit surface before adding a gauge.",
            )
        val gaugeId = session.addGauge(
            document,
            pageId,
            placement.toJson(),
            otherPlacement.toJson(),
        )
            ?: return AddGaugeOutcome.Refused(
                "That page is not in this dashboard's document any more.",
            )
        return AddGaugeOutcome.Added(gaugeId, session.state())
    }

    // -- replacing a gauge (issue #68 re-scope, fork on first edit) -------------

    /** What replacing one gauge document produced: its new id and the buffer, or why not. */
    sealed interface ReplaceGaugeOutcome {
        data class Replaced(
            val gaugeId: String,
            val state: EditSession.State,
        ) : ReplaceGaugeOutcome

        data class Refused(val message: String) : ReplaceGaugeOutcome
    }

    /**
     * Replaces a placed gauge document with another document carrying a fresh
     * id in one buffered action (issue #68 re-scope): every placement and
     * group membership naming [oldGaugeId] is re-pointed to the new document's
     * id and the old document is tombstoned. The factory fork uses this to
     * switch a placement from the factory document to the user's copy.
     */
    fun replaceGauge(
        id: String,
        oldGaugeId: String,
        document: JsonObject,
    ): ReplaceGaugeOutcome {
        GaugeFiles.problem(document, "That gauge")?.let {
            return ReplaceGaugeOutcome.Refused(it)
        }
        val newId = GaugeFiles.id(document)
            ?: return ReplaceGaugeOutcome.Refused("That gauge document has no id.")
        if (!FILE_ID_PATTERN.matches(newId)) {
            return ReplaceGaugeOutcome.Refused(
                "That gauge's id is not a safe document name; re-import the dashboard to repair it.",
            )
        }
        val session = sessions[id]
            ?: return ReplaceGaugeOutcome.Refused(
                "Open this dashboard's edit surface before editing a gauge.",
            )
        if (session.gauge(oldGaugeId) == null) {
            return ReplaceGaugeOutcome.Refused(
                "This dashboard has no document for that gauge; re-import it to repair it.",
            )
        }
        if (newId == oldGaugeId || session.gauge(newId) != null) {
            return ReplaceGaugeOutcome.Refused(
                "That gauge id is already used in this dashboard.",
            )
        }
        val replaced = session.replaceGauge(oldGaugeId, document)
            ?: return ReplaceGaugeOutcome.Refused("That gauge could not be replaced.")
        return ReplaceGaugeOutcome.Replaced(replaced, session.state())
    }

    // -- gauge-editing overhaul actions -------------------------------------------

    /** What Duplicate/Paste created: the new refs and session, or why not. */
    sealed interface CopyInstancesOutcome {
        data class Copied(
            val refs: List<String>,
            val state: EditSession.State,
            /** Set by LibraryStore when a palette save was refused; the session copy still stands. */
            val paletteProblem: String? = null,
        ) : CopyInstancesOutcome

        data class Refused(val message: String) : CopyInstancesOutcome
    }

    /** What Delete removed and tombstoned, or why not. */
    sealed interface DeleteInstancesOutcome {
        data class Deleted(
            val refs: List<String>,
            val gaugeIds: List<String>,
            val state: EditSession.State,
        ) : DeleteInstancesOutcome

        data class Refused(val message: String) : DeleteInstancesOutcome
    }

    /** What Group did: the joined/created group id and session, or why not. */
    sealed interface GroupSelectedOutcome {
        data class Grouped(val groupId: String, val state: EditSession.State) : GroupSelectedOutcome

        data class Refused(val message: String) : GroupSelectedOutcome
    }

    /** How many gauge documents an attribute paste changed plus the new session state. */
    data class AttributePaste(val changed: Int, val state: EditSession.State)

    /** Snapshot the current selection for the edit-session clipboard; null without a session. */
    fun copySelection(id: String, pageId: String, refs: List<String>): List<ClipboardEntry>? =
        sessions[id]?.copySelection(pageId, refs)

    /** Duplicate placements in one action, minting fresh independent gauge docs. */
    fun duplicateInstances(id: String, pageId: String, refs: List<String>): CopyInstancesOutcome {
        val session = sessions[id]
            ?: return CopyInstancesOutcome.Refused("Open this dashboard's edit surface before duplicating gauges.")
        val created = session.duplicateInstances(pageId, refs)
        if (created.isEmpty()) {
            return CopyInstancesOutcome.Refused("Select at least one gauge on this page to duplicate.")
        }
        return CopyInstancesOutcome.Copied(created, session.state())
    }

    /** Paste clipboard snapshots as fresh independent gauge docs in one action. */
    fun pasteInstances(id: String, pageId: String, entries: List<ClipboardEntry>): CopyInstancesOutcome {
        if (entries.isEmpty()) return CopyInstancesOutcome.Refused("There is nothing to paste.")
        val session = sessions[id]
            ?: return CopyInstancesOutcome.Refused("Open this dashboard's edit surface before pasting gauges.")
        val created = session.pasteInstances(pageId, entries)
        if (created.isEmpty()) {
            return CopyInstancesOutcome.Refused("The clipboard could not be pasted on this page.")
        }
        return CopyInstancesOutcome.Copied(created, session.state())
    }

    /** Delete placements, pruning groups/locks/tombstoned gauge docs in one action. */
    fun deleteInstances(id: String, pageId: String, refs: List<String>): DeleteInstancesOutcome {
        val session = sessions[id]
            ?: return DeleteInstancesOutcome.Refused("Open this dashboard's edit surface before deleting gauges.")
        val deletion = session.deleteInstances(pageId, refs)
        return DeleteInstancesOutcome.Deleted(deletion.refs, deletion.gaugeIds, session.state())
    }

    /** Reorder one selection on a page; null without a session or when it is a no-op. */
    fun reorderInstances(
        id: String,
        pageId: String,
        refs: List<String>,
        command: ZOrderCommand,
    ): EditSession.State? {
        val session = sessions[id] ?: return null
        return if (session.reorderInstances(pageId, refs, command)) session.state() else null
    }

    /** Pure Z-order enablement helper over the session buffer (or committed dash). */
    fun canMoveInstances(
        id: String,
        pageId: String,
        refs: List<String>,
        command: ZOrderCommand,
    ): Boolean {
        val dash = try {
            sessions[id]?.dashForEdit() ?: readDash(id)
        } catch (e: DocumentException) {
            null
        } ?: return false
        val page = (dash["pages"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { (it["id"] as? JsonPrimitive)?.contentOrNull == pageId }
            ?: return false
        val items = (page["items"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return false
        return ZOrder.canMove(items, refs, command)
    }

    /** Group/Ungroup selected placements on one page through the session. */
    fun groupSelected(
        id: String,
        pageId: String,
        refs: List<String>,
        anchorRef: String,
    ): GroupSelectedOutcome {
        val session = sessions[id]
            ?: return GroupSelectedOutcome.Refused("Open this dashboard's edit surface before grouping gauges.")
        return when (val outcome = session.groupSelected(pageId, refs, anchorRef)) {
            is GroupEdits.SelectionOutcome.Written ->
                GroupSelectedOutcome.Grouped(outcome.groupId, session.state())
            is GroupEdits.SelectionOutcome.Refused ->
                GroupSelectedOutcome.Refused(outcome.message)
        }
    }

    /** Remove selected placements from their groups; null when nothing changed. */
    fun ungroupSelected(id: String, pageId: String, refs: List<String>): EditSession.State? {
        val session = sessions[id] ?: return null
        return if (session.ungroupSelected(pageId, refs)) session.state() else null
    }

    /** Paste gauge-document attributes onto every target id in one action. */
    fun pasteGaugeAttributes(
        id: String,
        targetGaugeIds: List<String>,
        source: JsonObject,
        subset: AttributeSubset,
    ): AttributePaste? {
        val session = sessions[id] ?: return null
        val changed = session.pasteGaugeAttributes(targetGaugeIds, source, subset)
        return AttributePaste(changed, session.state())
    }

    /** Clear a placement's instance overrides; null without a session or when nothing changed. */
    fun clearInstanceOverrides(id: String, pageId: String, gaugeRef: String): EditSession.State? {
        val session = sessions[id] ?: return null
        return if (session.clearInstanceOverrides(pageId, gaugeRef)) session.state() else null
    }

    /** Update several rects in the active orientation layout in one action. */
    fun applyLayouts(
        id: String,
        pageId: String,
        rects: Map<String, JsonObject>,
    ): EditSession.State? {
        val session = sessions[id] ?: return null
        return if (session.applyLayouts(pageId, rects)) session.state() else null
    }

    /** Reset one placement's active-layout rect to the Baseline layout in one action. */
    fun resetInstanceLayout(id: String, pageId: String, gaugeRef: String): EditSession.State? {
        val session = sessions[id] ?: return null
        return if (session.resetInstanceLayout(pageId, gaugeRef)) session.state() else null
    }

    /** Lock/unlock placements on a page as one action; null when nothing changed. */
    fun setLocked(
        id: String,
        pageId: String,
        refs: List<String>,
        locked: Boolean,
    ): EditSession.State? {
        val session = sessions[id] ?: return null
        return if (session.setLocked(pageId, refs, locked)) session.state() else null
    }

    /** Whether a placement is locked in the open session (or the committed sidecar). */
    fun isInstanceLocked(id: String, pageId: String, gaugeRef: String): Boolean {
        val session = sessions[id]
        if (session != null) return session.isLocked(pageId, gaugeRef)
        return PlacementLocks.key(pageId, gaugeRef) in loadLocks(id)
    }

    /**
     * The Selection page's Group/Ungroup state over the session buffer (or
     * committed documents): enablement, join target and mismatch hint.
     */
    fun selectionGroupState(
        id: String,
        pageId: String,
        refs: List<String>,
    ): GroupEdits.SelectionState? {
        val session = sessions[id]
        val dash = try {
            session?.dashForEdit() ?: readDash(id)
        } catch (e: DocumentException) {
            null
        } ?: return null
        val gauges = LinkedHashMap<String, JsonObject>()
        for (ref in refs.distinct()) {
            val doc = try {
                gaugeDocument(id, ref)
            } catch (e: DocumentException) {
                null
            } ?: continue
            gauges[ref] = doc
        }
        return GroupEdits.selectionState(dash, gauges, pageId, refs)
    }

    // -- state ------------------------------------------------------------------

    /** A thawed entry: a dash document and its gauge documents on disk. */
    fun hasDocuments(id: String): Boolean = dashFile(id).isFile && gaugeDir(id).isDirectory

    /** Whether the entry has an imported, reset-target Baseline. */
    fun hasBaseline(id: String): Boolean = baselineFile(id).isFile

    /** Every gauge document on disk, in a stable (file-name) order. */
    fun gaugeDocuments(id: String): List<JsonObject> = gaugeFiles(id).mapNotNull { file ->
        parseObjectOrNull(file.readText())
    }

    /**
     * The same documents, but a file that exists and does not parse is a
     * refusal instead of a silent omission: a torn gauge is the user's data,
     * not a document to skip.
     *
     * @throws DocumentException naming the unreadable file.
     */
    fun gaugeDocumentsChecked(id: String): List<JsonObject> = gaugeFiles(id).map { file ->
        parseObjectOrNull(file.readText()) ?: throw DocumentException(
            "This dashboard's gauge document \"${file.name}\" could not be read. " +
                "Re-import it to repair it.",
        )
    }

    private fun gaugeFiles(id: String): List<File> =
        gaugeDir(id).listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.sortedBy { it.name }
            ?: emptyList()

    fun dashDocument(id: String): JsonObject? =
        dashFile(id).takeIf { it.isFile }?.let { file -> parseObjectOrNull(file.readText()) }

    /**
     * The dash document, distinguishing absent from unreadable: a file that
     * exists but does not parse throws instead of answering null.
     *
     * @throws DocumentException when the file exists and cannot be read.
     */
    private fun readDash(id: String): JsonObject? {
        val file = dashFile(id)
        if (!file.isFile) return null
        return parseObjectOrNull(file.readText())
            ?: throw DocumentException(
                "This dashboard's document could not be read. Re-import it to repair it.",
            )
    }

    /** The dash document as the host consumes it: compact JSON text. */
    fun dashJson(id: String): String? = sessions[id]?.dashJson() ?: dashDocument(id)?.toString()

    /** The Baseline's `dash` object, exactly as it was imported. */
    fun baselineDash(id: String): JsonObject? = baselineDocument(id)?.let { root ->
        root["dash"] as? JsonObject
    }

    private fun baselineDocument(id: String): JsonObject? =
        baselineFile(id).takeIf { it.isFile }?.let { file -> parseObjectOrNull(file.readText()) }

    /** The documents carry the user's edits, so an entry lives while they do. */
    fun isLive(id: String): Boolean = hasDocuments(id) || legacyBundleFile(id).isFile

    /**
     * Migration completeness: the dash document parses, no gauge document on
     * disk is torn, and every expected gauge has its own file **that parses**.
     *
     * Existence is not proof. A truncated gauge document would otherwise make
     * the migration skip the thaw, delete the legacy pair, and leave the entry
     * with a recovery path that no longer exists. Checked before a thaw is
     * skipped, so a half-written directory (an interrupted migration) is redone
     * rather than trusted.
     *
     * When no expected ids are given, the dash's own placed gauges are the
     * expectation — the self-contained form a re-import uses to decide whether
     * the entry already has documents.
     */
    fun documentsComplete(
        id: String,
        expectedGaugeIds: Collection<String> = placedGaugeIds(id),
    ): Boolean {
        if (dashDocument(id) == null) return false
        if (gaugeFiles(id).any { file -> parseObjectOrNull(file.readText()) == null }) return false
        return expectedGaugeIds.all { gaugeId -> reads(gaugeFile(id, gaugeId)) }
    }

    /** The gauges a dash document places, in document order. */
    private fun placedGaugeIds(id: String): List<String> {
        val dash = dashDocument(id) ?: return emptyList()
        val pages = (dash["pages"] as? JsonArray) ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (element in pages) {
            val page = element as? JsonObject ?: continue
            val items = page["items"] as? JsonArray ?: continue
            for (itemElement in items) {
                val ref = (itemElement as? JsonObject)?.string("gauge_ref") ?: continue
                out.add(ref)
            }
        }
        return out.toList()
    }

    /** A document that exists and parses, or false — never throws. */
    private fun reads(file: File): Boolean =
        file.isFile && parseObjectOrNull(file.readText()) != null

    // -- thaw (import / migration) ---------------------------------------------

    /**
     * Thaws a parsed, already-validated bundle into documents and installs its
     * bytes, untouched, as the Baseline.
     *
     * `patchesJson` is the frozen-bundle era's sparse override sidecar (page id
     * → `gauge_ref` → patch), baked into the documents on the way in. The
     * sidecar is the **only** copy of pre-migration edits, so a sidecar that
     * does not parse refuses the thaw before anything is written: the legacy
     * pair is never deleted on the strength of a bake that never happened.
     * After a successful thaw the legacy bundle file and sidecar are deleted:
     * the Baseline now carries what the bundle knew, and the documents carry
     * what the user changed.
     *
     * @throws DocumentException when a sidecar was supplied and cannot be read.
     */
    fun thaw(bundle: Bundle, bundleBytes: ByteArray, patchesJson: String?) {
        val dash = dashObjectOf(bundle)
        val patches = patchesJson?.let { text ->
            parsePatches(text) ?: throw DocumentException(
                "The saved edits for \"${bundle.dashboardId}\" could not be read, " +
                    "so nothing was migrated. The old files were left untouched.",
            )
        }
        val patched = patches?.let { bake(dash, it) } ?: dash

        root.mkdirs()
        entryDir(bundle.dashboardId).mkdirs()
        gaugeDir(bundle.dashboardId).mkdirs()
        writeAtomically(baselineFile(bundle.dashboardId), bundleBytes)
        // A real Baseline supersedes any from-scratch clone.
        discardAuthoredSource(bundle.dashboardId)
        // A thaw replaces the document set: a gauge the bundle does not carry
        // must not survive as an orphan (Fix 9's rule, applied to every thaw).
        // Done only once the Baseline is durable, so a failed write above
        // leaves the previous documents exactly as they were.
        gaugeDir(bundle.dashboardId).deleteRecursively()
        gaugeDir(bundle.dashboardId).mkdirs()
        writeDocuments(bundle.dashboardId, patched, bundle.gaugesJson.mapNotNull(::gaugeObject))
        // A thaw replaces the document set; a buffered draft from a dead
        // session must not later re-apply edits over it, and phone-side
        // orientation layouts from an earlier document set do not belong here.
        sessionDraftFile(bundle.dashboardId).delete()
        layoutsFile(bundle.dashboardId).delete()
        locksFile(bundle.dashboardId).delete()
        discardLegacy(bundle.dashboardId)
    }

    /**
     * ADR 0004's re-import default: the new bundle becomes the Baseline while
     * the phone's documents stand. The documents are not touched.
     */
    fun writeBaseline(id: String, bundleBytes: ByteArray) {
        root.mkdirs()
        writeAtomically(baselineFile(id), bundleBytes)
        discardAuthoredSource(id)
    }

    // -- from-scratch authoring (no Baseline) -----------------------------------

    /** A dashboard the phone authored: its id and the facts its documents hold. */
    data class AuthoredEntry(
        val id: String,
        val summary: DashboardSummary,
        /** The active definition's signature, shown like an import's would be. */
        val signature: String?,
        /** The entry's orientation hint; `sensor` for a fresh phone-authored entry. */
        val orientation: String,
    )

    /**
     * Creates a dashboard that never saw a desktop export (ADR 0004:
     * "From-scratch dashes clone a manifest"; ADR 0008: the active definition
     * is the one source).
     *
     * The documents are a minimal valid `DashFile` — one empty page, no gauge
     * documents — and [definition]'s channels block is cloned into
     * [channelsFile]. It is a copy, never a pointer: deleting the definition
     * leaves this entry self-contained. There is deliberately **no Baseline**,
     * so nothing offers "Reset to Baseline" and the export re-bundles against
     * the clone instead.
     *
     * `source` travels with the clone in [manifestFile]; the definition
     * carries no dashboard viewport or orientation, so a fresh entry starts
     * `sensor` and the phone's reference frame.
     */
    fun createAuthored(name: String, definition: EcuDefinition): AuthoredEntry {
        val id = firstFree(Manifests.slug(name))
        val orientation = "sensor"
        val hints = JsonObject(
            buildMap {
                put("source", definitionSource(definition))
                put("orientation", JsonPrimitive(orientation))
            },
        )

        root.mkdirs()
        entryDir(id).mkdirs()
        gaugeDir(id).mkdirs()
        try {
            writeAtomically(dashFile(id), Manifests.minimalDash(name).toString())
            writeAtomically(channelsFile(id), definitionChannels(definition))
            writeAtomically(manifestFile(id), hints.toString())
        } catch (e: Exception) {
            // A half-written entry is worse than none: it would burn the id and
            // show an entry with no decode contract. The id was free, so the
            // directory is ours to remove.
            entryDir(id).deleteRecursively()
            throw e
        }

        return AuthoredEntry(
            id = id,
            summary = summary(id) ?: error("the authored documents just written could not be read"),
            signature = definition.signature,
            orientation = orientation,
        )
    }

    /**
     * Creates a converted dashboard entry (Spec #98 Ticket D): a new entry
     * carrying the supplied documents against [definition]'s frozen channels
     * snapshot, with its source identity and the supplied orientation/viewport
     * hints. It has no Baseline, exactly like a from-scratch entry, and the
     * converted dash name is already written by the caller. The source entry is
     * only read; a failed write removes the partial new entry.
     */
    fun createConverted(
        name: String,
        definition: EcuDefinition,
        dash: JsonObject,
        gauges: List<JsonObject>,
        orientation: String = "sensor",
        viewport: JsonElement? = null,
        layouts: OrientationLayouts.StoredLayouts? = null,
    ): AuthoredEntry {
        val id = firstFree(Manifests.slug(name))
        val cleanOrientation = orientation.takeIf { it in ORIENTATIONS } ?: "sensor"
        val hints = JsonObject(
            buildMap {
                put("source", definitionSource(definition))
                viewport?.let { put("viewport", it) }
                put("orientation", JsonPrimitive(cleanOrientation))
            },
        )
        root.mkdirs()
        entryDir(id).mkdirs()
        gaugeDir(id).mkdirs()
        try {
            writeDocuments(id, dash, gauges)
            writeAtomically(channelsFile(id), definitionChannels(definition))
            writeAtomically(manifestFile(id), hints.toString())
            layouts?.let { saveLayouts(id, it) }
        } catch (e: Exception) {
            entryDir(id).deleteRecursively()
            throw e
        }
        return AuthoredEntry(
            id = id,
            summary = summary(id) ?: error("the converted documents just written could not be read"),
            signature = definition.signature,
            orientation = cleanOrientation,
        )
    }

    /** The source entry's viewport hint, for carrying a converted entry's frame. */
    fun viewportHint(id: String): JsonElement? =
        (envelopeRoot(id) ?: manifestRoot(id))
            ?.get("viewport")
            ?.takeUnless { it is JsonNull }

    private val ORIENTATIONS = setOf("landscape", "portrait", "sensor")

    /**
     * The entry's stored channel manifest, whether it came from an imported
     * Baseline (or a legacy bundle) or a phone-authored clone: the source for
     * a Derived definition (Spec #98). Null when the entry has no readable
     * contract.
     */
    fun storedManifest(id: String): ChannelManifest? {
        val bundleText = baselineFile(id).takeIf { it.isFile }?.readText()
            ?: legacyBundleFile(id).takeIf { it.isFile }?.readText()
        if (bundleText != null) {
            val root = parseObjectOrNull(bundleText) ?: return null
            val channels = (root["channels"] as? JsonObject)?.toString() ?: return null
            return runCatching { manifestJson.decodeFromString<ChannelManifest>(channels) }.getOrNull()
        }
        val clone = channelsFile(id).takeIf { it.isFile }?.readText() ?: return null
        return runCatching { manifestJson.decodeFromString<ChannelManifest>(clone) }.getOrNull()
    }

    private val manifestJson = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "k"
    }

    /** The definition's channels serialized as an entry's `channels` block. */
    private fun definitionChannels(definition: EcuDefinition): String =
        manifestJson.encodeToString(ChannelManifest.serializer(), definition.channels)

    /** The definition's source identity copied into a clone's `manifest.json`. */
    private fun definitionSource(definition: EcuDefinition): JsonObject = JsonObject(
        buildMap {
            put("ini_file", JsonPrimitive(definition.name))
            put("ini_signature", JsonPrimitive(definition.signature))
        },
    )

    // -- staged whole-dashboard authoring (issue #73) ---------------------------

    /**
     * Where a pasted, validated dashboard waits while it is previewed: a
     * `staging/` directory outside the library's entry namespace (and outside
     * the index), so staged documents are never listed as entries and a crash
     * leaves only an orphan the next store init sweeps away.
     */
    fun stagingRoot(): File = File(root, STAGING_DIR)

    /** One staged entry's directory under [stagingRoot]. */
    fun stagedEntryDir(stagedId: String): File = File(stagingRoot(), stagedId)

    /** Whether [id] names a staged (not yet accepted) entry. */
    fun isStaged(id: String): Boolean =
        FILE_ID_PATTERN.matches(id) && stagedEntryDir(id).isDirectory

    /** A fresh staged id; internal, never indexed, never exported. */
    fun newStagedId(): String =
        STAGED_PREFIX + UUID.randomUUID().toString().replace("-", "").take(24)

    /** Orphan sweep on store init: removes staged directories left by a crash. */
    fun sweepStaging(): Int {
        val staging = stagingRoot()
        val count = staging.listFiles()?.count { it.isDirectory } ?: 0
        if (staging.exists()) staging.deleteRecursively()
        return count
    }

    /** One staged entry's facts, before it is indexed or accepted. */
    data class StagedEntry(
        val stagedId: String,
        val summary: DashboardSummary,
        val signature: String?,
        val orientation: String,
    )

    private fun stagingStore(): DocumentStore = DocumentStore(stagingRoot())

    /**
     * Writes a structurally valid pasted dashboard into staging, cloning the
     * active ECU definition's `channels` block and source identity, taking the
     * pasted bundle's `viewport` and `orientation` when it carried them
     * (defaulting to `sensor` and the phone frame). Nothing is indexed. A
     * failed write removes its own staging directory, exactly as
     * [createAuthored] does.
     */
    fun stagePasted(
        stagedId: String,
        dashboard: PastedDashboard,
        definition: EcuDefinition,
    ): StagedEntry {
        val effectiveOrientation = dashboard.orientation ?: "sensor"
        val manifest = JsonObject(
            buildMap {
                put("source", definitionSource(definition))
                dashboard.viewport?.let { put("viewport", it) }
                put("orientation", JsonPrimitive(effectiveOrientation))
            },
        )
        val staging = stagingStore()
        staging.entryDir(stagedId).mkdirs()
        staging.gaugeDir(stagedId).mkdirs()
        try {
            writeAtomically(staging.dashFile(stagedId), dashboard.dash.toString())
            writeAtomically(staging.channelsFile(stagedId), definitionChannels(definition))
            writeAtomically(staging.manifestFile(stagedId), manifest.toString())
            for (gauge in dashboard.gauges) {
                val gaugeId = GaugeFiles.id(gauge)
                    ?: throw DocumentException("A gauge in this dashboard has no id.")
                writeAtomically(staging.gaugeFile(stagedId, gaugeId), gauge.toString())
            }
        } catch (e: Exception) {
            staging.entryDir(stagedId).deleteRecursively()
            throw e
        }
        val summary = staging.summary(stagedId)
            ?: error("the staged dashboard documents just written could not be read")
        return StagedEntry(
            stagedId = stagedId,
            summary = summary,
            signature = definition.signature,
            orientation = effectiveOrientation,
        )
    }

    /**
     * Promotes a staged entry into a real phone-authored library entry: a
     * collision-free id from the dashboard's name, the documents and cloned
     * contract moved into `dashboards/<id>/`, and the staging directory
     * removed. A non-blank [nameOverride] rewrites the accepted dash document's
     * `name` (and therefore the entry slug) before promotion (#76). A failed
     * write removes the half-written entry and leaves the staged copy so the
     * user can retry or discard.
     */
    fun acceptStaged(stagedId: String, nameOverride: String? = null): AuthoredEntry {
        if (!FILE_ID_PATTERN.matches(stagedId)) {
            throw BundleException("That staged dashboard is not valid.")
        }
        val staging = stagingStore()
        val stagedDir = staging.entryDir(stagedId)
        if (!stagedDir.isDirectory) {
            throw BundleException("This staged dashboard is no longer available.")
        }
        val stagedDash = staging.dashDocument(stagedId)
            ?: throw BundleException("The staged dashboard's document could not be read.")
        val gauges = staging.gaugeDocumentsChecked(stagedId)
        val channelsText = staging.channelsFile(stagedId).takeIf { it.isFile }?.readText()
            ?: throw BundleException("The staged dashboard has no channels block.")
        val manifestText = staging.manifestFile(stagedId).takeIf { it.isFile }?.readText()
            ?: throw BundleException("The staged dashboard has no manifest.")
        val override = nameOverride?.trim()?.takeIf { it.isNotEmpty() }
        val dash = if (override != null) {
            JsonObject(stagedDash + ("name" to JsonPrimitive(override)))
        } else {
            stagedDash
        }
        val name = (dash["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: "dashboard"
        val id = firstFree(Manifests.slug(name))
        root.mkdirs()
        entryDir(id).mkdirs()
        gaugeDir(id).mkdirs()
        try {
            writeAtomically(dashFile(id), dash.toString())
            writeAtomically(channelsFile(id), channelsText)
            writeAtomically(manifestFile(id), manifestText)
            for (gauge in gauges) {
                val gaugeId = GaugeFiles.id(gauge)
                    ?: throw DocumentException("A gauge in this dashboard has no id.")
                writeAtomically(gaugeFile(id, gaugeId), gauge.toString())
            }
        } catch (e: Exception) {
            entryDir(id).deleteRecursively()
            throw e
        }
        val summary = summary(id)
            ?: error("the accepted dashboard documents just written could not be read")
        val manifest = parseObjectOrNull(manifestText)
        val orientation = manifest?.string("orientation")
            ?.takeIf { it in setOf("landscape", "portrait", "sensor") }
            ?: "sensor"
        val signature = ((manifest?.get("source") as? JsonObject)?.get("ini_signature")
            as? JsonPrimitive)?.contentOrNull
        stagedDir.deleteRecursively()
        return AuthoredEntry(
            id = id,
            summary = summary,
            signature = signature,
            orientation = orientation,
        )
    }

    /** Discards one staged entry, deleting its files; the library is untouched. */
    fun discardStaged(stagedId: String): Boolean {
        if (!FILE_ID_PATTERN.matches(stagedId)) return false
        val dir = stagedEntryDir(stagedId)
        val existed = dir.exists()
        if (existed) dir.deleteRecursively()
        return existed
    }

    /**
     * The from-scratch entry's reader-side bundle: its cloned channels
     * contract with its live documents lifted in, so the host and
     * [Bundle.parse] see the same shape an import produces.
     */
    private fun authoredBundle(
        id: String,
        dash: JsonObject,
        gauges: List<JsonObject>,
    ): JsonObject? {
        val channels = channelsFile(id).takeIf { it.isFile }?.let { file ->
            runCatching { parse(file.readText()) as? JsonObject }.getOrNull()
        } ?: return null
        val manifest = manifestFile(id).takeIf { it.isFile }?.let { file ->
            runCatching { parse(file.readText()) as? JsonObject }.getOrNull()
        }
        return JsonObject(
            buildMap {
                put("kind", JsonPrimitive("gdash"))
                put("format_version", JsonPrimitive(2))
                put("min_reader", JsonPrimitive(2))
                put("dashboard_id", JsonPrimitive(id))
                manifest?.get("source")?.let { put("source", it) }
                manifest?.get("viewport")?.let { put("viewport", it) }
                put("orientation", manifest?.get("orientation") ?: JsonPrimitive("sensor"))
                put("dash", dash)
                put("gauges", JsonArray(gauges))
                put("channels", channels)
            },
        )
    }

    /** The clone is redundant once a real Baseline exists. */
    private fun discardAuthoredSource(id: String) {
        channelsFile(id).delete()
        manifestFile(id).delete()
    }

    // -- re-import: the three-way choice ---------------------------------------
    //
    // ADR 0004: "Re-import prompts, never silently replaces." A bundle whose
    // `dashboard_id` already has documents is one decision the caller makes:
    // swap only the Baseline (default), adopt the bundle over the documents
    // (destructive), or install it beside them under a derived id. All three
    // live here, in plain files, so the rules test on the JVM and the UI only
    // dispatches.

    /** Where a keep-both install landed; the entry facts come from its documents. */
    data class InstalledEntry(val id: String, val summary: DashboardSummary)

    /**
     * Default: the new bundle becomes `<id>.baseline.gdash`, the entry's
     * documents are left exactly as they are. Returns the standing documents'
     * facts, because those — not the new bundle — are what the entry shows.
     */
    fun reimportNewBaseline(id: String, bundleText: String): DashboardSummary {
        val bundle = ownedBundle(id, bundleText)
        writeBaseline(id, bundleText.toByteArray(Charsets.UTF_8))
        return summary(id) ?: Bundles.summary(bundle)
    }

    /**
     * Adopt: the new bundle's `dash` and `gauges` are thawed **over** the
     * entry's documents and the same bytes become the Baseline. The phone's
     * edits are discarded, including gauge documents the new bundle does not
     * carry — which is why the prompt labels this choice as destructive.
     */
    fun reimportAdopt(id: String, bundleText: String): DashboardSummary {
        val bundle = ownedBundle(id, bundleText)
        val bytes = bundleText.toByteArray(Charsets.UTF_8)
        root.mkdirs()
        entryDir(id).mkdirs()
        // writeDocuments only adds; a gauge the new version dropped must not
        // survive an adoption as an orphan document.
        gaugeDir(id).deleteRecursively()
        gaugeDir(id).mkdirs()
        val keptDocumentAspect = runCatching { loadLayouts(id) }.getOrNull()?.documentFrameAspect
        writeAtomically(baselineFile(id), bytes)
        discardAuthoredSource(id)
        writeDocuments(id, dashObjectOf(bundle), bundle.gaugesJson.mapNotNull(::gaugeObject))
        // Adopt discards the phone-side alternate layout (back to the unedited
        // fit fallback) while the document layout's frame-aspect override
        // survives, as it always has on re-import.
        saveLayouts(id, OrientationLayouts.StoredLayouts(documentFrameAspect = keptDocumentAspect))
        locksFile(id).delete()
        sessionDraftFile(id).delete()
        discardLegacy(id)
        return Bundles.summary(bundle)
    }

    /**
     * Keep both: the new bundle lands as a separate entry beside the original,
     * with a derived, collision-free id (`<id>-2`, `<id>-3`, …), its own
     * freshly thawed documents and its own Baseline. The original entry and its
     * documents are not touched.
     *
     * The copy's Baseline carries the derived `dashboard_id`: an entry's
     * identity is its id, and a copy that still answered to the original id
     * would collide with it again on export and re-import.
     */
    fun reimportKeepBoth(id: String, bundleText: String): InstalledEntry {
        val bundle = ownedBundle(id, bundleText)
        val derived = firstFree(id)
        val bytes = withDashboardId(bundleText, derived).toByteArray(Charsets.UTF_8)
        root.mkdirs()
        entryDir(derived).mkdirs()
        gaugeDir(derived).mkdirs()
        writeAtomically(baselineFile(derived), bytes)
        writeDocuments(derived, dashObjectOf(bundle), bundle.gaugesJson.mapNotNull(::gaugeObject))
        discardLegacy(derived)
        return InstalledEntry(derived, Bundles.summary(bundle))
    }

    /** Whether installing under this id would land on an existing entry. */
    fun isIdTaken(id: String): Boolean =
        entryDir(id).exists() || baselineFile(id).isFile || legacyBundleFile(id).isFile

    /**
     * The first free `<id>-n` with n ≥ 2 — keep-both's derived id. `dashboard_id`
     * is capped at 64 characters by the format, so a long base is trimmed
     * rather than producing an id [Bundle.parse] would refuse.
     */
    private fun firstFree(base: String): String {
        if (!isIdTaken(base)) return base
        var n = 2
        while (true) {
            val suffix = "-$n"
            val candidate = base.take(64 - suffix.length).trimEnd('-') + suffix
            if (!isIdTaken(candidate)) return candidate
            n++
        }
    }

    /** The bundle being re-imported must be the entry's own dashboard. */
    private fun ownedBundle(id: String, bundleText: String): Bundle {
        val bundle = Bundle.parse(bundleText)
        if (bundle.dashboardId != id) {
            throw BundleException(
                "bundle is \"${bundle.dashboardId}\", not the entry \"$id\"",
            )
        }
        return bundle
    }

    /** The same bundle with its identity replaced, field order preserved. */
    private fun withDashboardId(bundleText: String, id: String): String {
        val root = parse(bundleText) as? JsonObject
            ?: throw BundleException("bundle is not a JSON object")
        return JsonObject(
            buildMap {
                putAll(root)
                put("dashboard_id", JsonPrimitive(id))
            },
        ).toString()
    }

    /**
     * A re-import against an entry whose documents stand needs its entry facts
     * (name, counts) from those documents, not from the new bundle.
     */
    fun summary(id: String): DashboardSummary? {
        val dash = dashDocument(id) ?: return null
        val pages = (dash["pages"] as? JsonArray) ?: return null
        val instances = pages.sumOf { (it as? JsonObject)?.items()?.size ?: 0 }
        return DashboardSummary(
            name = (dash["name"] as? JsonPrimitive)?.contentOrNull ?: "Untitled",
            pages = pages.size,
            instances = instances,
            gauges = gaugeDocuments(id).size,
        )
    }

    private fun writeDocuments(id: String, dash: JsonObject, gauges: List<JsonObject>) {
        writeAtomically(dashFile(id), dash.toString())
        for (gauge in gauges) {
            val gaugeId = (gauge["id"] as? JsonPrimitive)?.contentOrNull
                ?: throw DocumentException(
                    "A gauge in this dashboard has no id, so it has no document name.",
                )
            // The id is a file name under the entry. Bundle.parse refuses such
            // ids on the way in; this is the same rule for a Baseline read back
            // from disk, so no document can ever land outside its directory.
            if (!FILE_ID_PATTERN.matches(gaugeId)) {
                throw DocumentException(
                    "Gauge id '$gaugeId' is not a safe document name " +
                        "(1-64 characters of [A-Za-z0-9._-]). Re-import the bundle to repair it.",
                )
            }
            writeAtomically(gaugeFile(id, gaugeId), gauge.toString())
        }
    }

    /**
     * Once documents stand, the frozen-bundle era's files have nothing left to
     * say: the bundle lives on as the Baseline and the patches are in the dash
     * document. Anything left over is deleted, not read.
     */
    fun discardLegacy(id: String) {
        legacyBundleFile(id).delete()
        sidecarFile(id).delete()
    }

    // -- migration --------------------------------------------------------------

    /** One legacy entry the migration would not touch, and why. */
    data class Skipped(val id: String, val reason: String)

    data class MigrationReport(
        val migrated: List<String>,
        val skipped: List<Skipped>,
    )

    /**
     * The one-time ADR 0004 upgrade: every `dashboards/<id>.gdash` +
     * `<id>.overrides.json` pair becomes documents with the patches baked in.
     *
     * Safe to run at every launch and to interrupt: while the legacy bundle
     * file still exists the thaw can be redone in full, so a half-written
     * directory is re-thawed rather than trusted, and the legacy files are
     * deleted only after everything else succeeded — including the bake. A
     * pair the migration cannot read is left exactly where it is, with a
     * [Skipped] reason: the legacy files are the only copy of a pre-ADR 0004
     * dashboard, so losing it to a bad migration is worse than staying one
     * version behind.
     *
     * A legacy file whose parsed `dashboard_id` is not its own file name is
     * skipped rather than thawed: thawing would land the documents under the
     * *bundle's* id while this file's completeness is checked under the file's,
     * which re-thaws every launch and overwrites the entry's edits each time.
     */
    fun migrateAll(): MigrationReport {
        val legacy = root.listFiles { file ->
            file.isFile && file.name.endsWith(".gdash") && !file.name.endsWith(".baseline.gdash")
        }?.sortedBy { it.name } ?: return MigrationReport(emptyList(), emptyList())

        val migrated = ArrayList<String>()
        val skipped = ArrayList<Skipped>()
        for (file in legacy) {
            val id = file.name.removeSuffix(".gdash")
            try {
                val bytes = file.readBytes()
                val bundle = runCatching { Bundle.parse(bytes.decodeToString()) }.getOrNull()
                if (bundle == null) {
                    skipped.add(Skipped(id, "the legacy bundle could not be read"))
                    continue
                }
                if (bundle.dashboardId != id) {
                    skipped.add(
                        Skipped(
                            id,
                            "the legacy bundle answers to \"${bundle.dashboardId}\", " +
                                "not its file name; it was left alone",
                        ),
                    )
                    continue
                }
                val sidecar = sidecarFile(id)
                val patches = if (sidecar.isFile) sidecar.readText() else null
                if (patches != null && parsePatches(patches) == null) {
                    skipped.add(
                        Skipped(
                            id,
                            "the legacy override file could not be read; " +
                                "the legacy pair was left untouched",
                        ),
                    )
                    continue
                }
                val gaugeIds = bundle.gaugesJson.mapNotNull(::gaugeIdOf)
                if (documentsComplete(id, gaugeIds)) {
                    // An earlier run got through the thaw. The legacy files
                    // survive only because the delete step was lost — but the
                    // sidecar goes only once the documents prove they carry
                    // its patches, never on the strength of "they exist".
                    if (patches != null && !patchesApplied(id, patches)) {
                        skipped.add(
                            Skipped(
                                id,
                                "the standing documents do not carry the legacy " +
                                    "override file; the legacy pair was left untouched",
                            ),
                        )
                        continue
                    }
                    discardLegacy(id)
                    // The scanned file is deleted by its own name, not the
                    // bundle's, so a misnamed leftover can never take another
                    // entry's file with it.
                    file.delete()
                    migrated.add(id)
                    continue
                }
                thaw(bundle, bytes, patches)
                file.delete()
                migrated.add(id)
            } catch (e: Exception) {
                // Interrupted IO, a full disk, an unreadable sidecar: leave
                // the entry exactly as it was.
                skipped.add(Skipped(id, "the migration failed: ${e.message}"))
            }
        }
        return MigrationReport(migrated, skipped)
    }

    /**
     * Whether baking the legacy sidecar into the standing dash document is a
     * no-op — i.e. the patches it holds are already in the document. A patch
     * bake is idempotent (it sets the same fields), so "no change" is proof the
     * sidecar was applied.
     */
    private fun patchesApplied(id: String, patchesJson: String): Boolean {
        val patches = parsePatches(patchesJson) ?: return false
        val dash = dashDocument(id) ?: return false
        return bake(dash, patches) == dash
    }

    // -- the dashboard's own name (issue #57) -----------------------------------

    /**
     * Writes [name] into the dash document's `name` field — the name the
     * library lists and every export carries — and returns it, or null when
     * the entry has no dash document.
     *
     * The document is the source of truth (ADR 0004: LibreTune lifts `dash`
     * verbatim), so a rename lands here first and the index follows it; the
     * Baseline is left exactly as it was imported.
     *
     * @throws DocumentException when the document exists but cannot be read;
     *   a rename must not paper over a torn document with a fresh one.
     */
    fun rename(id: String, name: String): String? {
        // A rename inside a buffered session is an ordinary action too (the
        // edit bar's undo can walk it back until Save). The library's rename
        // runs with no session open, so it commits as before.
        sessions[id]?.let { session ->
            session.editDash { dash -> JsonObject(dash + ("name" to JsonPrimitive(name))) }
            return name
        }
        val dash = readDash(id) ?: return null
        writeAtomically(dashFile(id), JsonObject(dash + ("name" to JsonPrimitive(name))).toString())
        // A committed dash write invalidates any recovery draft derived from
        // the pre-rename document; restoring it later would undo this rename.
        discardSessionDraft(id)
        return name
    }

    // -- duplicate and trash (issue #84) ----------------------------------------

    /** A fresh collision-free entry id derived from [name]. */
    fun freshIdForName(name: String): String = firstFree(Manifests.slug(name))

    /**
     * Duplicates entry [id]'s live documents under the fresh [newId] with the
     * dash document named [newName]. Imported entries keep their Baseline
     * (rewritten so its `dashboard_id` is [newId]); from-scratch entries keep
     * their cloned `channels.json` and `manifest.json`. The source entry is
     * only read; a failure after writing removes the partial copy.
     */
    fun duplicate(id: String, newId: String, newName: String): DashboardSummary {
        if (!FILE_ID_PATTERN.matches(newId)) {
            throw DocumentException("The copied dashboard's id is not a safe document name.")
        }
        if (newId == id || isIdTaken(newId)) {
            throw DocumentException("That dashboard id is already in use.")
        }
        val dash = readDash(id) ?: throw DocumentException(
            "This dashboard has no documents to duplicate. Re-import it to repair it.",
        )
        val gauges = gaugeDocumentsChecked(id)
        val baselineText = baselineFile(id).takeIf { it.isFile }?.readText()
        val channelsText = channelsFile(id).takeIf { it.isFile }?.readText()
        val manifestText = manifestFile(id).takeIf { it.isFile }?.readText()
        val rewrittenBaseline = baselineText?.let { text ->
            val root = parseObjectOrNull(text) ?: throw DocumentException(
                "This dashboard's Baseline could not be read, so it was not duplicated.",
            )
            val next = JsonObject(root + ("dashboard_id" to JsonPrimitive(newId))).toString()
            try {
                Bundle.parse(next)
            } catch (e: BundleException) {
                throw DocumentException(
                    "This dashboard's Baseline could not be duplicated: ${e.message}",
                )
            }
            next
        }
        val renamedDash = JsonObject(dash + ("name" to JsonPrimitive(newName)))
        return try {
            // Even an empty authored dashboard needs its `gauges/` directory
            // so the entry reads as live.
            entryDir(newId).mkdirs()
            gaugeDir(newId).mkdirs()
            writeDocuments(newId, renamedDash, gauges)
            rewrittenBaseline?.let { writeAtomically(baselineFile(newId), it) }
            channelsText?.let { writeAtomically(channelsFile(newId), it) }
            manifestText?.let { writeAtomically(manifestFile(newId), it) }
            // Duplicate copies the alternate layout and both frame-aspect
            // overrides (Spec #112): the copy is fully independent.
            val layoutsText = layoutsFile(id).takeIf { it.isFile }?.readText()
            if (layoutsText != null) {
                loadLayouts(id) // refuse a torn layout file rather than copy garbage
                writeAtomically(layoutsFile(newId), layoutsText)
            }
            val locksText = locksFile(id).takeIf { it.isFile }?.readText()
            if (locksText != null) {
                loadLocks(id) // refuse a torn locks file rather than copy garbage
                writeAtomically(locksFile(newId), locksText)
            }
            val summary = summary(newId) ?: throw DocumentException(
                "The duplicated dashboard's documents could not be read back.",
            )
            composeBundle(newId)
            summary
        } catch (e: Exception) {
            runCatching { entryDir(newId).deleteRecursively() }
            runCatching { baselineFile(newId).delete() }
            if (e is DocumentException) throw e
            throw DocumentException(
                "The dashboard could not be duplicated: ${e.message ?: "storage failed"}",
            )
        }
    }

    /** The durable trash root under the library root (never an entry id). */
    fun trashRoot(): File = File(root, TRASH_DIR)

    /** One trashed entry's directory; [token] is validated by callers. */
    fun trashEntryDir(token: String): File = File(trashRoot(), token)

    /** A fresh opaque trash token. */
    fun newTrashToken(): String = UUID.randomUUID().toString().replace("-", "")

    /** One quarantined entry's recoverable facts. */
    data class Quarantined(
        val token: String,
        val id: String,
        val metadata: String,
    )

    private fun validToken(token: String): Boolean = TRASH_TOKEN_PATTERN.matches(token)

    /**
     * Moves entry [id]'s live files into `trash/<token>/`: the entry
     * directory, Baseline, legacy pair and sidecar, with [metadata] saved
     * before any file moves so a crash can be recovered. A failure rolls the
     * moved files back and removes the token; the source is never lost.
     */
    fun quarantineEntry(id: String, metadata: String, token: String): String {
        if (!FILE_ID_PATTERN.matches(id)) {
            throw DocumentException("That dashboard id is not a safe document name.")
        }
        if (!validToken(token)) {
            throw DocumentException("That trash token is not valid.")
        }
        if (!isLive(id) && !hasBaseline(id)) {
            throw DocumentException("This dashboard has no files to delete.")
        }
        val dir = trashEntryDir(token)
        if (dir.exists()) {
            throw DocumentException("That trash token is already in use.")
        }
        if (!dir.mkdirs()) {
            throw IOException("could not create the trash directory")
        }
        val moves = listOf(
            entryDir(id) to File(dir, "entry"),
            baselineFile(id) to File(dir, "baseline.gdash"),
            legacyBundleFile(id) to File(dir, "legacy.gdash"),
            sidecarFile(id) to File(dir, "sidecar.json"),
        )
        val moved = ArrayList<Pair<File, File>>()
        try {
            writeAtomically(File(dir, "id.txt"), id)
            writeAtomically(File(dir, "metadata.json"), metadata)
            for ((source, target) in moves) {
                if (!source.exists()) continue
                moveFile(source, target)
                moved += target to source
            }
        } catch (e: Exception) {
            for ((trashed, original) in moved.asReversed()) {
                runCatching { moveFile(trashed, original) }
            }
            runCatching { dir.deleteRecursively() }
            throw e
        }
        return token
    }

    /** The quarantined record for [token], or null when it names no valid trash. */
    fun readQuarantined(token: String): Quarantined? {
        if (!validToken(token)) return null
        val dir = trashEntryDir(token)
        if (!dir.isDirectory) return null
        val idFile = File(dir, "id.txt")
        if (!idFile.isFile) return null
        val id = runCatching { idFile.readText().trim() }.getOrNull() ?: return null
        if (!FILE_ID_PATTERN.matches(id)) return null
        val metadataFile = File(dir, "metadata.json")
        val metadata = if (metadataFile.isFile) {
            runCatching { metadataFile.readText() }.getOrNull() ?: ""
        } else {
            ""
        }
        return Quarantined(token, id, metadata)
    }

    /** Every valid trash token, sorted for deterministic recovery. */
    fun listQuarantined(): List<Quarantined> =
        trashRoot().listFiles { file -> file.isDirectory }
            ?.sortedBy { it.name }
            ?.mapNotNull { readQuarantined(it.name) }
            ?: emptyList()

    /**
     * Moves a trashed entry's files back to their live paths and removes the
     * token directory. Refuses (without touching anything) when the live id
     * already has files, so a restore can never overwrite a newer dashboard.
     */
    fun restoreQuarantined(token: String): Quarantined {
        val quarantined = readQuarantined(token)
            ?: throw DocumentException("That deleted dashboard could not be found.")
        val id = quarantined.id
        if (entryDir(id).exists() || baselineFile(id).exists() || legacyBundleFile(id).exists()) {
            throw DocumentException(
                "A dashboard with that id is already in the library; " +
                    "the deleted copy was left in the trash.",
            )
        }
        val dir = trashEntryDir(token)
        val moves = listOf(
            File(dir, "entry") to entryDir(id),
            File(dir, "baseline.gdash") to baselineFile(id),
            File(dir, "legacy.gdash") to legacyBundleFile(id),
            File(dir, "sidecar.json") to sidecarFile(id),
        )
        val moved = ArrayList<Pair<File, File>>()
        try {
            for ((source, target) in moves) {
                if (!source.exists()) continue
                moveFile(source, target)
                moved += target to source
            }
        } catch (e: Exception) {
            for ((live, trashed) in moved.asReversed()) {
                runCatching { moveFile(live, trashed) }
            }
            throw e
        }
        dir.deleteRecursively()
        return quarantined
    }

    /** Deletes one trash token and everything inside it. */
    fun purgeQuarantined(token: String): Boolean {
        if (!validToken(token)) return false
        val dir = trashEntryDir(token)
        val existed = dir.exists()
        if (existed) dir.deleteRecursively()
        return existed
    }

    private fun moveFile(source: File, target: File) {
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

    // -- the gauge editor (issue #60) --------------------------------------------

    /**
     * One gauge document as it stands on disk, or null when this entry has no
     * such document.
     *
     * @throws DocumentException when the file exists and cannot be read: a
     *   gauge the editor would silently re-create from nothing is the user's
     *   data gone, not a fresh start.
     */
    fun gaugeDocument(id: String, gaugeId: String): JsonObject? {
        // While a session is open, the buffer is the document the editor reads:
        // it carries the uncommitted edit, and a torn committed file could not
        // have opened a session in the first place.
        sessions[id]?.let { return it.gauge(gaugeId) }
        val file = gaugeFile(id, gaugeId)
        if (!file.isFile) return null
        return parseObjectOrNull(file.readText()) ?: throw DocumentException(
            "This dashboard's gauge document \"${file.name}\" could not be read. " +
                "Re-import it to repair it.",
        )
    }

    /** The range and units the editor shows for one gauge; null without a document. */
    fun gaugeFacts(id: String, gaugeId: String): GaugeEdits.Facts? =
        gaugeDocument(id, gaugeId)?.let(GaugeEdits::facts)

    /**
     * The gauge's display range: the scale every instance of it is drawn
     * against. One atomic document write, and a refused range writes nothing —
     * the same rule the model validates at import (see [GaugeEdits]).
     */
    fun setGaugeRange(id: String, gaugeId: String, min: Double, max: Double): GaugeEdits.Outcome {
        GaugeEdits.rangeProblem(min, max)?.let { return GaugeEdits.Outcome.Refused(it) }
        return writeGauge(id, gaugeId) { GaugeEdits.withRange(it, min, max) }
    }

    /** The gauge's units; blank removes them. One atomic document write. */
    fun setGaugeUnits(id: String, gaugeId: String, units: String?): GaugeEdits.Outcome =
        writeGauge(id, gaugeId) { GaugeEdits.withUnits(it, units) }

    /**
     * The readout family's typography — font family/weight/italic/tracking,
     * size, alignment, digit count and the inline-units switch — in one atomic
     * gauge-document write. A cleared field removes its override, so the family
     * default comes back through the cascade; a refusal writes nothing.
     *
     * The gate on *which* gauges show this section is the editor's (`renderer.id
     * == "digital-readout"`); the store writes only the fields the model defines,
     * at the paths it defines.
     */
    fun setGaugeTypography(
        id: String,
        gaugeId: String,
        typography: GaugeEdits.Typography,
    ): GaugeEdits.Outcome {
        GaugeEdits.typographyProblem(typography)?.let { return GaugeEdits.Outcome.Refused(it) }
        return writeGauge(id, gaugeId) { GaugeEdits.withTypography(it, typography) }
    }

    /**
     * The label family's authored text and typography (`style.label`) in one
     * atomic gauge-document write. Blank text is refused (the model's validator
     * warns on it because imported documents may carry one; the editor does not
     * author one) and a refusal writes nothing.
     */
    fun setGaugeLabelTypography(
        id: String,
        gaugeId: String,
        label: GaugeEdits.LabelTypography,
    ): GaugeEdits.Outcome {
        GaugeEdits.labelProblem(label)?.let { return GaugeEdits.Outcome.Refused(it) }
        return writeGauge(id, gaugeId) { GaugeEdits.withLabelTypography(it, label) }
    }

    /**
     * One pictogram state's artwork (`style.pictogram.images.<state>`) in one
     * atomic gauge-document write. A prepared image is upserted into the gauge's
     * own `assets.images`; null removes the state's art so the engine fallback
     * applies. A replaced or removed asset is pruned only if unreferenced.
     */
    fun setGaugePictogramImage(
        id: String,
        gaugeId: String,
        state: String,
        image: Backgrounds.PreparedImage?,
    ): GaugeEdits.Outcome {
        GaugeEdits.pictogramImageProblem(state)?.let { return GaugeEdits.Outcome.Refused(it) }
        val asset = image?.toJson()
        return writeGauge(id, gaugeId) { GaugeEdits.withPictogramImage(it, state, asset) }
    }

    /**
     * One validated analog document edit, written into the buffer as a single
     * undoable action (or to disk atomically without a session). The [problem]
     * validator runs against the gauge as it stands; a refused edit writes
     * nothing at all.
     */
    fun setGaugeAnalog(
        id: String,
        gaugeId: String,
        problem: (JsonObject) -> String?,
        edit: (JsonObject) -> JsonObject,
    ): GaugeEdits.Outcome {
        if (!FILE_ID_PATTERN.matches(gaugeId)) {
            return GaugeEdits.Outcome.Refused(
                "That gauge's id is not a safe document name; " +
                    "re-import the dashboard to repair it.",
            )
        }
        val gauge = try {
            gaugeDocument(id, gaugeId)
        } catch (e: DocumentException) {
            return GaugeEdits.Outcome.Refused(e.message ?: "That gauge document could not be read.")
        } ?: return GaugeEdits.Outcome.Refused(
            "This dashboard has no document for that gauge; re-import it to repair it.",
        )
        problem(gauge)?.let { return GaugeEdits.Outcome.Refused(it) }
        return writeGauge(id, gaugeId, edit)
    }

    /**
     * Reads, edits and writes one gauge document in a single step. A missing
     * or unreadable document is a refusal the editor shows: a gauge edit must
     * never invent the file it was meant to change.
     *
     * With a buffered session open the edit lands in the buffer, as one
     * action; Save writes the file (issue #62).
     */
    private fun writeGauge(
        id: String,
        gaugeId: String,
        edit: (JsonObject) -> JsonObject,
    ): GaugeEdits.Outcome {
        // The id names a file under the entry. Bundle.parse refuses such ids on
        // the way in; this is the same rule at the write boundary, so a
        // hand-edited document cannot make the editor write outside the entry.
        if (!FILE_ID_PATTERN.matches(gaugeId)) {
            return GaugeEdits.Outcome.Refused(
                "That gauge's id is not a safe document name; " +
                    "re-import the dashboard to repair it.",
            )
        }
        val gauge = try {
            gaugeDocument(id, gaugeId)
        } catch (e: DocumentException) {
            return GaugeEdits.Outcome.Refused(e.message ?: "That gauge document could not be read.")
        } ?: return GaugeEdits.Outcome.Refused(
            "This dashboard has no document for that gauge; re-import it to repair it.",
        )
        val next = edit(gauge)
        val session = sessions[id]
        if (session != null) {
            // The buffer is the source of truth while editing: the write lands
            // in the session (one action) and Save is what reaches the file.
            val buffered = session.editGauge(gaugeId) { next } ?: gauge
            return GaugeEdits.Outcome.Written(buffered.toString())
        }
        writeAtomically(gaugeFile(id, gaugeId), next.toString())
        // A committed document write supersedes any draft from a dead session.
        discardSessionDraft(id)
        return GaugeEdits.Outcome.Written(next.toString())
    }

    /**
     * Replaces one gauge document's whole content while preserving its id
     * (issue #146 AI pending draft Apply). One buffered edit-session action
     * when a session is open — nothing touches the file until Save — and one
     * atomic file write otherwise. A refused/invalid document or a mismatched
     * id writes nothing.
     */
    fun replaceGaugeDocument(
        id: String,
        gaugeId: String,
        document: JsonObject,
    ): GaugeEdits.Outcome {
        if (!FILE_ID_PATTERN.matches(gaugeId)) {
            return GaugeEdits.Outcome.Refused(
                "That gauge's id is not a safe document name; " +
                    "re-import the dashboard to repair it.",
            )
        }
        GaugeFiles.problem(document, "That gauge")?.let {
            return GaugeEdits.Outcome.Refused(it)
        }
        if (GaugeFiles.id(document) != gaugeId) {
            return GaugeEdits.Outcome.Refused(
                "The revised gauge document does not keep its document id.",
            )
        }
        val gauge = try {
            gaugeDocument(id, gaugeId)
        } catch (e: DocumentException) {
            return GaugeEdits.Outcome.Refused(e.message ?: "That gauge document could not be read.")
        } ?: return GaugeEdits.Outcome.Refused(
            "This dashboard has no document for that gauge; re-import it to repair it.",
        )
        val session = sessions[id]
        if (session != null) {
            val buffered = session.editGauge(gaugeId) { document } ?: gauge
            return GaugeEdits.Outcome.Written(buffered.toString())
        }
        writeAtomically(gaugeFile(id, gaugeId), document.toString())
        discardSessionDraft(id)
        return GaugeEdits.Outcome.Written(document.toString())
    }

    /**
     * The gauge's standalone thresholds (`data.low_crit` … `data.crit`), its
     * zone jitter and zone fade, in one atomic gauge-document write. The order
     * rule is the model's (`Thresholds.problem`); a refusal writes nothing.
     */
    fun setGaugeThresholds(
        id: String,
        gaugeId: String,
        thresholds: Thresholds.Values,
        jitter: Double?,
        fadeMs: Double?,
    ): GaugeEdits.Outcome {
        Thresholds.problem(thresholds)?.let { return GaugeEdits.Outcome.Refused(it) }
        Thresholds.marginProblem(jitter, "Jitter")?.let { return GaugeEdits.Outcome.Refused(it) }
        Thresholds.fadeProblem(fadeMs)?.let { return GaugeEdits.Outcome.Refused(it) }
        return writeGauge(id, gaugeId) {
            GaugeEdits.withThresholds(it, thresholds, jitter, fadeMs)
        }
    }

    /**
     * One base state colour of a standalone gauge (`style.palette`). This is
     * the gauge's shared state layer; a group member's own colours live on the
     * placement (`state_style`) and are written by [setMemberStateColour].
     */
    fun setGaugeStateColour(
        id: String,
        gaugeId: String,
        token: String,
        colour: String?,
    ): GaugeEdits.Outcome {
        StateColours.problem(token, colour)?.let { return GaugeEdits.Outcome.Refused(it) }
        return writeGauge(id, gaugeId) { GaugeEdits.withStateColour(it, token, colour) }
    }

    // -- the gauge editor: groups (issue #60) -----------------------------------

    /**
     * This placement's group facts, every group the dashboard carries (for the
     * join list) and the placement's own state colours.
     *
     * @throws DocumentException when the dash document exists and cannot be read.
     */
    fun groupSection(id: String, pageId: String, gaugeRef: String): GroupEdits.Section? {
        val dash = sessions[id]?.dashForEdit() ?: readDash(id) ?: return null
        val gauge = runCatching { gaugeDocument(id, gaugeRef) }.getOrNull()
        return GroupEdits.section(dash, pageId, gaugeRef, gauge)
    }

    /** Creates a group around this placement; one atomic dash write. */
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
    ): GroupEdits.Outcome {
        val gauge = try {
            gaugeDocument(id, gaugeRef)
        } catch (e: DocumentException) {
            return GroupEdits.Outcome.Refused(
                e.message ?: "This dashboard's gauge document could not be read.",
            )
        } ?: return GroupEdits.Outcome.Refused(
            "This gauge's document is missing, so it has no channel to create a group with.",
        )
        return writeDash(id) { dash ->
            GroupEdits.create(
                dash, pageId, gaugeRef, name, channel, thresholds, jitter, fadeMs,
                gauge = gauge, fallbacks = fallbacks, range = range,
            )
        }
    }

    /** Joins an existing group; the previous group is pruned when it empties. */
    fun joinGroup(
        id: String,
        pageId: String,
        gaugeRef: String,
        groupId: String,
    ): GroupEdits.Outcome {
        val gauge = try {
            gaugeDocument(id, gaugeRef)
        } catch (e: DocumentException) {
            return GroupEdits.Outcome.Refused(
                e.message ?: "This dashboard's gauge document could not be read.",
            )
        } ?: return GroupEdits.Outcome.Refused(
            "This gauge's document is missing, so it has no channel to join with.",
        )
        return writeDash(id) { dash ->
            GroupEdits.join(dash, pageId, gaugeRef, groupId, gauge)
        }
    }

    /** Leaves the placement's group; an empty group is deleted. */
    fun leaveGroup(id: String, pageId: String, gaugeRef: String): GroupEdits.Outcome =
        writeDash(id) { dash -> GroupEdits.leave(dash, pageId, gaugeRef) }

    /**
     * Rewrites one group's thresholds and jitter, and the fade its members
     * share (stored per member — the model has no group fade slot).
     */
    fun setGroupThresholds(
        id: String,
        groupId: String,
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fadeMs: Double?,
        fallbacks: List<String>? = null,
        range: GroupEdits.Range? = null,
        clearRange: Boolean = false,
    ): GroupEdits.Outcome = writeDash(id) { dash ->
        GroupEdits.update(
            dash, groupId, thresholds, jitter, fadeMs,
            fallbacks = fallbacks, range = range, clearRange = clearRange,
        )
    }

    /**
     * One state colour on a placement (`state_style`). The editor only writes
     * this for a group member; leaving a group clears the member look again.
     */
    fun setMemberStateColour(
        id: String,
        pageId: String,
        gaugeRef: String,
        state: String,
        colour: String?,
    ): GroupEdits.Outcome = writeDash(id) { dash ->
        GroupEdits.withStateColour(dash, pageId, gaugeRef, state, colour)
    }

    /**
     * Reads, edits and writes the dash document in one step, refusing by name
     * when it is absent or torn. The edit's own refusal writes nothing.
     */
    private fun writeDash(
        id: String,
        edit: (JsonObject) -> GroupEdits.Outcome,
    ): GroupEdits.Outcome {
        val session = sessions[id]
        val dash = try {
            session?.dashForEdit() ?: readDash(id)
        } catch (e: DocumentException) {
            return GroupEdits.Outcome.Refused(
                e.message ?: "This dashboard's document could not be read.",
            )
        } ?: return GroupEdits.Outcome.Refused(
            "This dashboard has no document to edit. Re-import it to repair it.",
        )
        return when (val outcome = edit(dash)) {
            is GroupEdits.Outcome.Written -> {
                val session = sessions[id]
                if (session != null) {
                    // Keep the outcome's JsonObject: re-parsing its serialised
                    // text would give every checkpoint an independent copy of
                    // a multi-megabyte background asset (defeating structural
                    // sharing and doing a full parse on the UI thread).
                    session.editDash { outcome.dash }
                } else {
                    // No session: the document is written straight out; the
                    // outcome's text is rendered lazily only here.
                    writeAtomically(dashFile(id), outcome.text)
                    discardSessionDraft(id)
                }
                outcome
            }
            is GroupEdits.Outcome.Refused -> outcome
        }
    }

    // -- edits (patches baked into the dash document) ---------------------------

    /**
     * Applies a sparse patch map (page id → `gauge_ref` → patch) to the stored
     * dash document, persists the result and returns the new document text.
     * Returns null when the entry has no dash document.
     *
     * With a buffered session open the patch lands in the buffer instead: the
     * commit happens on Save (issue #62).
     */
    fun patchDash(id: String, patchesJson: String): String? {
        val patches = parsePatches(patchesJson) ?: return null
        sessions[id]?.let { session ->
            if (session.isDocumentLayout) {
                session.editDash { dash -> bake(dash, patches) }
            } else {
                session.applyAlternatePatch(patches) { dash, patch -> bake(dash, patch) }
            }
            return session.dashJson()
        }
        val dash = dashDocument(id) ?: return null
        val next = bake(dash, patches)
        writeAtomically(dashFile(id), next.toString())
        discardSessionDraft(id)
        return next.toString()
    }

    /** The same bake, in memory only — the live drag preview, never persisted. */
    fun patchedDashJson(id: String, patchesJson: String): String? =
        parsePatches(patchesJson)?.let { patches ->
            (sessions[id]?.dashForEdit() ?: dashDocument(id))
                ?.let { dash -> bake(dash, patches).toString() }
        }

    /**
     * Whether [gaugeRef] on [pageId] resolves to a Baseline placement in the
     * current dash (exact ref, or the re-pointed copy of a forked factory
     * placement at the same page index). False for a placement added after the
     * Baseline, so the editor hides Reset instead of silently closing.
     */
    fun canResetInstance(id: String, pageId: String, gaugeRef: String): Boolean {
        sessions[id]?.let { return it.canResetInstance(pageId, gaugeRef) }
        val baseline = baselineDash(id) ?: return false
        val dash = dashDocument(id) ?: return false
        return DocumentStore.baselineInstanceOf(dash, baseline, pageId, gaugeRef) != null
    }

    /** "Reset to Baseline" for one instance: the Baseline's item is restored. */
    fun resetInstance(id: String, pageId: String, gaugeRef: String): String? {
        sessions[id]?.let { return it.resetInstance(pageId, gaugeRef) }
        val baseline = baselineDash(id) ?: return null
        val dash = dashDocument(id) ?: return null
        val item = DocumentStore.baselineInstanceOf(dash, baseline, pageId, gaugeRef)
            ?: return dashJson(id)
        val current = DocumentStore.instanceOf(dash, pageId, gaugeRef)
        // A forked placement keeps its editable copy's gauge_ref: the Baseline
        // predates the fork, so only the placement's fields reset. Current group
        // membership survives a placement reset so the hint and members agree.
        val replacement = DocumentStore.resetInstanceReplacement(
            current,
            item,
            gaugeRef,
        )
        val next = withInstance(dash, pageId, gaugeRef, replacement)
        writeAtomically(dashFile(id), next.toString())
        discardSessionDraft(id)
        return next.toString()
    }

    // -- page backgrounds (issue #41) -------------------------------------------

    /**
     * The one write a Background sheet makes: the page's
     * `background { color, image }` plus, when an image was imported, its
     * dashboard-owned asset. Both land in the same document write, so the
     * host sees one consistent push.
     *
     * An image the edit replaced is pruned when no other page references it;
     * an asset still shared with another page stays.
     *
     * Returns the new dash JSON, or null when the entry has no dash document.
     */
    fun setPageBackground(
        id: String,
        pageId: String,
        color: String?,
        image: String?,
        imageAsset: JsonObject? = null,
    ): String? {
        sessions[id]?.let { session ->
            session.editDash { dash -> backgroundEdit(dash, pageId, color, image, imageAsset) }
            return session.dashJson()
        }
        val dash = dashDocument(id) ?: return null
        val next = backgroundEdit(dash, pageId, color, image, imageAsset)
        writeAtomically(dashFile(id), next.toString())
        discardSessionDraft(id)
        return next.toString()
    }

    private fun backgroundEdit(
        dash: JsonObject,
        pageId: String,
        color: String?,
        image: String?,
        imageAsset: JsonObject?,
    ): JsonObject {
        val previousImage = Backgrounds.imageIdOf(dash, pageId)
        var next = imageAsset?.let { Backgrounds.withImageAsset(dash, it) } ?: dash
        next = Backgrounds.withPageBackground(next, pageId, color, image)
        if (!previousImage.isNullOrBlank() &&
            previousImage != image &&
            !Backgrounds.isImageReferenced(next, previousImage)
        ) {
            next = Backgrounds.withoutImageAsset(next, previousImage)
        }
        return next
    }

    /**
     * Drops the page's image reference and prunes the asset if no other page
     * uses it. The colour (if any) stays. Returns the new dash JSON.
     */
    fun clearPageBackgroundImage(id: String, pageId: String): String? {
        sessions[id]?.let { session ->
            session.editDash { dash -> Backgrounds.withoutPageBackgroundImage(dash, pageId) }
            return session.dashJson()
        }
        val dash = dashDocument(id) ?: return null
        val next = Backgrounds.withoutPageBackgroundImage(dash, pageId)
        writeAtomically(dashFile(id), next.toString())
        discardSessionDraft(id)
        return next.toString()
    }

    /** "Reset to baseline": the whole dash document (and its gauges) from the Baseline. */
    fun resetToBaseline(id: String): Boolean {
        sessions[id]?.let { return it.resetAll() }
        val baselineDoc = baselineDocument(id) ?: return false
        val dash = baselineDoc["dash"] as? JsonObject ?: return false
        val gauges = (baselineDoc["gauges"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?: emptyList()
        if (!hasDocuments(id)) return false
        // The phone-owned `name` survives a reset (issue #57/#66): restoring
        // the Baseline's `dash` verbatim would un-name a renamed dashboard.
        val currentName = dashDocument(id)?.get("name")
        val preservedDash =
            if (currentName != null) JsonObject(dash + ("name" to currentName)) else dash
        entryDir(id).mkdirs()
        // The Baseline is the whole document set: a gauge it does not carry
        // must not survive the reset as an orphan — a spare document that an
        // export would then ship as an unreferenced gauge. Same rule as adopt.
        gaugeDir(id).deleteRecursively()
        gaugeDir(id).mkdirs()
        writeDocuments(id, preservedDash, gauges)
        // Reset to baseline clears this orientation's frame-aspect override
        // (the document layout's); the alternate layout is phone-side and
        // untouched.
        val stored = loadLayouts(id)
        if (stored.documentFrameAspect != null) {
            saveLayouts(id, stored.copy(documentFrameAspect = null))
        }
        // Prune locks whose placements the Baseline no longer carries.
        val storedLocks = loadLocks(id)
        val surviving = placementKeys(preservedDash)
        val prunedLocks = storedLocks.filterTo(LinkedHashSet()) { it in surviving }
        if (prunedLocks != storedLocks) saveLocks(id, prunedLocks)
        // A stale draft from a dead session must not later undo this reset.
        discardSessionDraft(id)
        return true
    }

    /**
     * Why the entry's edit surface cannot open, or null when its dash document
     * is readable.
     *
     * A skipped migration and a torn document are different problems with
     * different repairs, so they get different words: the user needs to know
     * whether to re-import or whether their file is damaged.
     */
    fun editBlocker(id: String): String? {
        if (dashFile(id).isFile) {
            return try {
                readDash(id)
                null
            } catch (e: DocumentException) {
                e.message
            }
        }
        return if (legacyBundleFile(id).isFile) {
            "This dashboard could not be migrated to this version's documents, " +
                "so it cannot be edited. Re-import the .gdash to repair it."
        } else {
            "This dashboard has no documents to edit. Re-import it to repair it."
        }
    }

    /**
     * Whether the dash document has moved away from the Baseline at all. An
     * entry with no Baseline (a from-scratch dashboard) has nothing to differ
     * from, so it answers false — there is no reset target to enable.
     */
    fun dashDiffers(id: String): Boolean {
        sessions[id]?.let { return it.differsFromBaseline() }
        val dash = dashDocument(id) ?: return false
        val baseline = baselineDash(id) ?: return false
        return dash != baseline
    }

    // -- composition ------------------------------------------------------------

    /**
     * The bundle the host renders: the Baseline's envelope — its decode
     * contract stays frozen (ADR 0003's half that survives) — with the live
     * documents lifted in. Shapes are identical, so nothing downstream can
     * tell the difference except that the values are the phone's.
     *
     * A from-scratch entry has no Baseline; its cloned `channels` block plays
     * the envelope's part. An entry without documents (a bundle the migration
     * had to skip) still renders from its legacy file — but only while that
     * file is one this build can read.
     *
     * **Absent and unreadable are different answers.** An absent dash document
     * is the skipped-migration case and falls back to the legacy render; a
     * `dash.json` that exists and does not parse refuses by name, because
     * serving the Baseline would show an imported design while the library
     * lists the entry normally — "your edits are gone" with no message.
     *
     * @throws DocumentException when a document that exists cannot be read.
     */
    fun composeBundle(id: String): String? {
        val dash = readDash(id)
        val source = baselineFile(id).takeIf { it.isFile }?.readText()
            ?: legacyBundleFile(id).takeIf { it.isFile }?.readText()

        if (dash == null) {
            if (source == null) return null
            return validated(source, "This dashboard's saved bundle")
        }
        if (source == null) {
            val authored = authoredBundle(id, dash, gaugeDocumentsChecked(id))?.toString()
                ?: throw DocumentException(
                    "This dashboard has no channel contract it can read. " +
                        "Re-import it to repair it.",
                )
            return validated(authored, "This dashboard")
        }
        val rootObject = parseObjectOrNull(source)
            ?: throw DocumentException(
                "This dashboard's Baseline could not be read. Re-import it to repair it.",
            )
        val composed = JsonObject(
            buildMap {
                putAll(rootObject)
                put("dash", dash)
                put("gauges", JsonArray(gaugeDocumentsChecked(id)))
            },
        ).toString()
        return validated(composed, "This dashboard")
    }

    /**
     * The same text as the reader will see it: the composed bundle must be one
     * [Bundle.parse] accepts, so a torn Baseline is a named store-boundary
     * failure rather than a parse surprise in the link loop.
     */
    private fun validated(text: String, subject: String): String = try {
        Bundle.parse(text)
        text
    } catch (e: BundleException) {
        throw DocumentException("$subject could not be read: ${e.message}")
    }

    // -- export -----------------------------------------------------------------

    /**
     * The entry's live documents re-bundled against its Baseline, ready for the
     * share sheet: the Baseline's envelope and `channels` block, the documents
     * as `dash`/`gauges`, and `entries` recomputed as the documents' closure.
     *
     * A from-scratch entry re-bundles against its cloned contract instead: the
     * same channels block, the active definition's signature source, the
     * entry's own `dashboard_id`, and a closure drawn from the clone's
     * catalogue. An empty authored dash exports an empty closure — zero gauges
     * reach nothing.
     *
     * A binding neither the catalogue nor the device channels supply is
     * skipped from the closure and reported by [exportBundle], never fatal;
     * the gauge still travels and renders unbound.
     *
     * @throws ExportException when the entry was never thawed into documents.
     * @throws DocumentException when a document that exists cannot be read.
     */
    fun exportText(id: String, exporterVersion: String): String =
        exportBundle(id, exporterVersion).text

    /**
     * [exportText] with the export's report: the device channels the phone
     * supplies itself, and the bindings that resolved nowhere and were skipped.
     */
    fun exportBundle(id: String, exporterVersion: String): Exports.Result {
        val dash = readDash(id)
            ?: throw ExportException(
                if (dashFile(id).isFile) {
                    "This dashboard's document could not be read. Re-import it to repair it."
                } else {
                    "This dashboard was not migrated to this version's documents. " +
                        "Re-import it to repair it."
                },
            )
        val gauges = gaugeDocumentsChecked(id)
        val baseline = baselineFile(id).takeIf { it.isFile }?.readText()
            ?: authoredBundle(id, dash, gauges)?.toString()
            ?: throw ExportException(
                "This dashboard has no Baseline, so there is no channel contract to export against.",
            )
        return Exports.bundle(baseline, dash, gauges, exporterVersion)
    }

    /**
     * Exports a staged (not yet accepted) whole-dashboard preview (#73, Spec
     * #93): the staged dash/gauges against the cloned active-definition
     * channels block, with an optional preview [nameOverride] applied to the exported dash and a
     * derived, non-staging `dashboard_id` ([Manifests.slug]) so the preview's
     * temporary `staged-…` id never leaks into a shared/saved bundle. Nothing
     * on disk is mutated and the returned text is validated through
     * [Bundle.parse] + [Bundles.validateReferences]. Unresolved bindings are
     * reported by [Exports.bundle], never fatal.
     *
     * @throws ExportException when the staged dashboard is gone, has no
     *   readable documents/channel contract, or the composed bundle fails
     *   validation.
     */
    fun exportStagedBundle(
        stagedId: String,
        exporterVersion: String,
        nameOverride: String? = null,
    ): Exports.Result {
        if (!isStaged(stagedId)) {
            throw ExportException("This staged dashboard is no longer available.")
        }
        val staging = stagingStore()
        val stagedDash = staging.readDash(stagedId)
            ?: throw ExportException("This staged dashboard has no dashboard document.")
        val gauges = staging.gaugeDocumentsChecked(stagedId)
        val override = nameOverride?.trim()?.takeIf { it.isNotEmpty() }
        val dash = if (override != null) {
            JsonObject(stagedDash + ("name" to JsonPrimitive(override)))
        } else {
            stagedDash
        }
        val name = (dash["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: "dashboard"
        val dashboardId = Manifests.slug(name, "dashboard")
        val channels = staging.channelsFile(stagedId).takeIf { it.isFile }?.let { file ->
            parseObjectOrNull(file.readText())
        } ?: throw ExportException("This staged dashboard has no channel contract.")
        val manifest = staging.manifestFile(stagedId).takeIf { it.isFile }
            ?.let { file -> parseObjectOrNull(file.readText()) }
        val baseline = JsonObject(
            buildMap {
                put("kind", JsonPrimitive("gdash"))
                put("format_version", JsonPrimitive(2))
                put("min_reader", JsonPrimitive(2))
                put("dashboard_id", JsonPrimitive(dashboardId))
                manifest?.get("source")?.let { put("source", it) }
                manifest?.get("viewport")?.let { put("viewport", it) }
                put(
                    "orientation",
                    manifest?.get("orientation") ?: JsonPrimitive("sensor"),
                )
                put("channels", channels)
            },
        )
        val result = Exports.bundle(baseline.toString(), dash, gauges, exporterVersion)
        try {
            val parsed = Bundle.parse(result.text)
            Bundles.validateReferences(parsed)
        } catch (e: BundleException) {
            throw ExportException(
                "The staged dashboard could not be exported: ${e.message}",
            )
        }
        return result
    }

    // -- reading the documents' facts -------------------------------------------

    /**
     * The bundle-level facts of the entry's Baseline — or of a legacy file the
     * migration had to skip — when one can be read. Used to describe an entry
     * whose documents cannot be read (a torn thaw) or to rebuild an index.
     */
    data class SourceFacts(
        val summary: DashboardSummary,
        val orientation: String,
        val signature: String?,
    )

    fun sourceFacts(id: String): SourceFacts? {
        val text = baselineFile(id).takeIf { it.isFile }?.readText()
            ?: legacyBundleFile(id).takeIf { it.isFile }?.readText()
            ?: return null
        val bundle = runCatching { Bundle.parse(text) }.getOrNull() ?: return null
        val summary = runCatching { Bundles.summary(bundle) }.getOrNull() ?: return null
        return SourceFacts(summary, bundle.orientation, bundle.iniSignature)
    }

    /**
     * The entry's **page-frame aspect** (ADR 0005): `viewport.aspect` from the
     * Baseline (or the cloned `manifest.json` for a phone-authored entry),
     * derived from the recorded orientation when the bundle records none. The
     * recorded orientation is the Baseline/manifest hint; there is no
     * phone-side per-entry override. The frame itself never changes with the
     * window — this is the design aspect, queried once at load and handed to
     * the host and the edit overlay.
     */
    fun frameAspect(id: String): Double {
        val envelope = envelopeRoot(id)
        val manifest = if (envelope == null) manifestRoot(id) else null
        val orientation = envelope?.string("orientation") ?: manifest?.string("orientation")
        val viewport = envelope?.get("viewport") ?: manifest?.get("viewport")
        return Frames.resolve(viewport, orientation)
    }

    /**
     * The entry's recorded orientation hint: `orientation` from the Baseline
     * (or legacy bundle), else the cloned `manifest.json` of a phone-authored
     * entry. Null when none is stored; the phone's global Orientation setting
     * never overrides it.
     */
    fun recordedOrientation(id: String): String? {
        val envelope = envelopeRoot(id)
        val manifest = if (envelope == null) manifestRoot(id) else null
        return (envelope?.string("orientation") ?: manifest?.string("orientation"))
            ?.takeIf { it.isNotBlank() }
    }

    /**
     * The orientation layout the document layout belongs to (Spec #112): the
     * recorded orientation hint when it names portrait or landscape; for
     * `sensor`/missing, the shape of the document frame aspect (`>= 1`
     * landscape, `< 1` portrait; landscape default).
     */
    fun documentOrientation(id: String): String =
        OrientationLayouts.documentOrientation(recordedOrientation(id), frameAspect(id))

    /** The orientation of the phone-side alternate layout (the other one). */
    fun alternateOrientation(id: String): String =
        OrientationLayouts.other(documentOrientation(id))

    /**
     * Resolves the orientation layout to show for [orientation]. Reads the
     * committed dash document and the phone-side layout file; a torn document
     * or layout file throws [DocumentException].
     */
    fun resolvedLayout(
        id: String,
        orientation: String,
        legacyDocumentFrameAspect: Double? = null,
    ): OrientationLayouts.ResolvedLayout? {
        val dash = readDash(id) ?: return null
        val baseline = frameAspect(id)
        val stored = storedLayouts(id, legacyDocumentFrameAspect)
        return OrientationLayouts.resolve(
            dash = dash,
            stored = stored,
            documentOrientation = OrientationLayouts.documentOrientation(
                recordedOrientation(id),
                baseline,
            ),
            documentBaselineAspect = baseline,
            orientation = orientation,
        )
    }

    /** The imported (or legacy) bundle's envelope, when one is readable. */
    private fun envelopeRoot(id: String): JsonObject? {
        val text = baselineFile(id).takeIf { it.isFile }?.readText()
            ?: legacyBundleFile(id).takeIf { it.isFile }?.readText()
            ?: return null
        return runCatching { parse(text) as? JsonObject }.getOrNull()
    }

    /** A from-scratch entry's cloned hints (`source`, `viewport`, orientation). */
    private fun manifestRoot(id: String): JsonObject? =
        manifestFile(id).takeIf { it.isFile }
            ?.let { file -> runCatching { parse(file.readText()) as? JsonObject }.getOrNull() }

    // (`channelOverrides(id)` was removed: it read the committed document only
    // and so bypassed the buffered session. The live seam is the stateless
    // `channelOverridesOf(dash)` over the session-aware `dashJson(id)`.)

    /**
     * Applies one sparse patch map to a dash document. Pure.
     *
     * Each patch lands on the instance it names: layout merges field-wise into
     * the item's rect, z replaces the item's draw order, channel becomes the
     * item's `channel_override`, and a motion preset becomes the resolved
     * spec fields of `motion_overrides`. A patch whose `gauge_ref` is gone
     * from the document simply does not apply — a reset-and-forget patch must
     * not leave a hole behind.
     */
    fun bake(dash: JsonObject, patches: JsonObject): JsonObject {
        val pages = dash["pages"] as? JsonArray ?: return dash
        val patchPages = patches["pages"] as? JsonObject ?: return dash

        // Where each gauge_ref actually lives now, for a patch keyed under a
        // page the re-export renamed away: the ref still identifies it.
        val pageOfRef = HashMap<String, MutableList<String>>()
        pages.forEach { element ->
            val page = element as? JsonObject ?: return@forEach
            val pageId = (page["id"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
            page.items().forEach { item ->
                val ref = (item as? JsonObject)?.string("gauge_ref") ?: return@forEach
                pageOfRef.getOrPut(ref) { ArrayList() }.add(pageId)
            }
        }

        val bakedPages = pages.map { element ->
            val page = element as? JsonObject ?: return@map element
            val pageId = (page["id"] as? JsonPrimitive)?.contentOrNull ?: return@map element
            // A page with no patch of its own may still carry a patch that
            // followed a renamed page key here.
            val pagePatches = (patchPages[pageId] as? JsonObject) ?: JsonObject(emptyMap())
            val items = page["items"] as? JsonArray ?: return@map element
            val bakedItems = items.map { itemElement ->
                val item = itemElement as? JsonObject ?: return@map itemElement
                val ref = item.string("gauge_ref") ?: return@map itemElement
                val patch = pagePatches[ref] as? JsonObject
                    // The page was renamed: a ref on exactly one page follows it.
                    ?: renamedPatch(patchPages, pageId, ref, pageOfRef)
                    ?: return@map itemElement
                bakeInstance(item, patch)
            }
            JsonObject(page + ("items" to JsonArray(bakedItems)))
        }
        return JsonObject(dash + ("pages" to JsonArray(bakedPages)))
    }

    /**
     * The frozen-bundle era carried a patch under a page id the document no
     * longer uses. When the patched gauge now lives on exactly one page, the
     * patch follows it; otherwise it is dropped rather than guessed.
     */
    private fun renamedPatch(
        patchPages: JsonObject,
        currentPageId: String,
        gaugeRef: String,
        pageOfRef: Map<String, List<String>>,
    ): JsonObject? {
        val pages = pageOfRef[gaugeRef] ?: return null
        if (pages.size != 1) return null
        for ((key, instances) in patchPages) {
            if (key == currentPageId) continue
            val patch = (instances as? JsonObject)?.get(gaugeRef) as? JsonObject
            if (patch != null) return patch
        }
        return null
    }

    private fun bakeInstance(item: JsonObject, patch: JsonObject): JsonObject {
        var next = item

        (patch["layout"] as? JsonObject)?.let { rect ->
            val base = item["layout"] as? JsonObject ?: JsonObject(emptyMap())
            val layout = buildMap {
                for (key in listOf("x", "y", "w", "h")) {
                    put(
                        key,
                        rect[key]?.takeUnless { it is JsonNull }
                            ?: base[key]?.takeUnless { it is JsonNull }
                            ?: JsonPrimitive(0.0),
                    )
                }
            }
            next = JsonObject(next + ("layout" to JsonObject(layout)))
        }

        (patch["z"] as? JsonPrimitive)?.intOrNull?.let { z ->
            next = JsonObject(next + ("z" to JsonPrimitive(z)))
        }

        (patch["channel"] as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?.let { channel ->
                next = JsonObject(next + ("channel_override" to JsonPrimitive(channel)))
            }

        (patch["motion"] as? JsonObject)?.let { motion ->
            val preset = (motion["preset"] as? JsonPrimitive)?.contentOrNull
            FeelPresets.spec(preset.orEmpty())?.let { spec ->
                // The preset owns the feel fields it defines; every other
                // authored motion fact (the zone slot's fade/jitter, a spike,
                // a blink) survives a preset change. Stale fields from the
                // previous preset are dropped so `ema` cannot leave a spring's
                // stiffness behind.
                val existing = next["motion_overrides"] as? JsonObject
                    ?: JsonObject(emptyMap())
                val presetFields = FeelPresets.specs.values.flatMap { it.keys }.toSet()
                val merged = buildMap {
                    existing.forEach { (key, value) ->
                        if (key !in presetFields) put(key, value)
                    }
                    spec.forEach { (key, value) -> put(key, value) }
                }
                next = JsonObject(next + ("motion_overrides" to JsonObject(merged)))
            }
        }

        return next
    }

    // -- JSON helpers -----------------------------------------------------------

    private fun parse(text: String) = json.parseToJsonElement(text)

    private fun parseObjectOrNull(text: String): JsonObject? =
        runCatching { parse(text) as? JsonObject }.getOrNull()

    private fun dashObjectOf(bundle: Bundle): JsonObject =
        bundle.dashJson?.let { parse(it) as? JsonObject }
            ?: throw BundleException("bundle has no dashboard")

    private fun gaugeObject(text: String): JsonObject? = parse(text) as? JsonObject

    private fun gaugeIdOf(text: String): String? =
        (gaugeObject(text)?.get("id") as? JsonPrimitive)?.contentOrNull

    /** Lenient sidecar read: absent or unreadable means "nothing to bake". */
    private fun parsePatches(text: String): JsonObject? =
        runCatching { parse(text) as? JsonObject }.getOrNull()

    /**
     * A no-session document write commits over the documents the draft was
     * derived from; the draft must go with it or a later restore would replay
     * stale edits over the commit. (A stale draft has no document
     * fingerprint; a future revision may keep one to reject a mismatched
     * draft rather than deleting it here.)
     */
    private fun discardSessionDraft(id: String) {
        sessionDraftFile(id).delete()
    }

    companion object {

        private const val STAGING_DIR = ".staging"
        private const val STAGED_PREFIX = "staged-"
        private const val TRASH_DIR = ".trash"
        private val TRASH_TOKEN_PATTERN = Regex("^[A-Za-z0-9_-]{1,64}$")

        private fun JsonObject.items(): List<kotlinx.serialization.json.JsonElement> =
            (this["items"] as? JsonArray) ?: emptyList()

        private fun JsonObject.string(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull

        /** Every `pageId::gaugeRef` placement key the dash document carries. */
        fun placementKeys(dash: JsonObject): Set<String> {
            val out = HashSet<String>()
            val pages = dash["pages"] as? JsonArray ?: return out
            for (pageElement in pages) {
                val page = pageElement as? JsonObject ?: continue
                val pageId = page.string("id") ?: continue
                val items = page["items"] as? JsonArray ?: continue
                for (itemElement in items) {
                    val ref = (itemElement as? JsonObject)?.string("gauge_ref") ?: continue
                    out.add(PlacementLocks.key(pageId, ref))
                }
            }
            return out
        }

        /** The placement-key set of a rendered dash JSON text; empty when unreadable. */
        fun placementKeysIn(dashJson: String): Set<String> {
            val root = runCatching { Json.parseToJsonElement(dashJson) as? JsonObject }.getOrNull()
                ?: return emptySet()
            return placementKeys(root)
        }

        /** One page's item objects, in document order; empty when the page is absent. */
        fun pageItems(dash: JsonObject, pageId: String): List<JsonObject> {
            val pages = dash["pages"] as? JsonArray ?: return emptyList()
            val page = pages.mapNotNull { it as? JsonObject }
                .firstOrNull { it.string("id") == pageId }
                ?: return emptyList()
            return (page["items"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
        }

        /** A page's `gauge_ref -> z` draw orders, parsed from rendered dash JSON. */
        fun zValuesIn(dashJson: String, pageId: String): Map<String, Int> {
            val root = runCatching { Json.parseToJsonElement(dashJson) as? JsonObject }.getOrNull()
                ?: return emptyMap()
            val out = LinkedHashMap<String, Int>()
            for (item in pageItems(root, pageId)) {
                val ref = item.string("gauge_ref") ?: continue
                out[ref] = ZOrder.zOf(item)
            }
            return out
        }

        /** One placement's active-layout rect JSON, read back from rendered dash JSON. */
        fun instanceLayoutJsonIn(dashJson: String, pageId: String, gaugeRef: String): JsonObject? {
            val root = runCatching { Json.parseToJsonElement(dashJson) as? JsonObject }.getOrNull()
                ?: return null
            val item = instanceOf(root, pageId, gaugeRef) ?: return null
            return item["layout"] as? JsonObject
        }

        /**
         * The shared-dash ref rewrite plus the stored alternate layout's rect
         * keys: a factory fork or gauge replacement re-points page items,
         * group members and alternate-layout pages in one go.
         */
        fun withGaugeRef(
            dash: JsonObject,
            altPages: JsonObject?,
            oldRef: String,
            newRef: String,
        ): Pair<JsonObject, JsonObject?> {
            val nextDash = withGaugeRef(dash, oldRef, newRef)
            if (altPages == null || oldRef == newRef) return nextDash to altPages
            val rewritten = LinkedHashMap<String, JsonElement>()
            for ((pageId, pageElement) in altPages) {
                val page = pageElement as? JsonObject
                val rects = LinkedHashMap<String, JsonElement>()
                if (page != null) {
                    for ((ref, rect) in page) {
                        rects[if (ref == oldRef) newRef else ref] = rect
                    }
                }
                rewritten[pageId] = if (page != null) JsonObject(rects) else pageElement
            }
            return nextDash to JsonObject(rewritten)
        }

        /**
         * [dash] with [item] appended to [pageId]'s `items[]`, preserving the
         * item fields it carries (z included) and the page's other items.
         */
        fun withAppendedInstance(dash: JsonObject, pageId: String, item: JsonObject): JsonObject? {
            val pages = dash["pages"] as? JsonArray ?: return null
            var found = false
            val newPages = pages.map { element ->
                val page = element as? JsonObject ?: return@map element
                if (page.string("id") != pageId) return@map element
                found = true
                val existing = page["items"] as? JsonArray ?: JsonArray(emptyList())
                JsonObject(page + ("items" to JsonArray(existing + item)))
            }
            if (!found) return null
            return JsonObject(dash + ("pages" to JsonArray(newPages)))
        }

        /**
         * The dash document with every placement and group membership that
         * names [oldRef] re-pointed at [newRef] (issue #68 re-scope: a factory
         * placement switched to the user's fork keeps its layout, overrides
         * and group membership). Every other field is carried through as-is.
         */
        fun withGaugeRef(dash: JsonObject, oldRef: String, newRef: String): JsonObject {
            if (oldRef == newRef) return dash
            var next = dash
            val pages = dash["pages"] as? JsonArray
            if (pages != null) {
                val nextPages = pages.map { element ->
                    val page = element as? JsonObject ?: return@map element
                    val items = page["items"] as? JsonArray ?: return@map page
                    val nextItems = items.map { itemElement ->
                        val item = itemElement as? JsonObject ?: return@map itemElement
                        if (item.string("gauge_ref") == oldRef) {
                            JsonObject(item + ("gauge_ref" to JsonPrimitive(newRef)))
                        } else {
                            item
                        }
                    }
                    JsonObject(page + ("items" to JsonArray(nextItems)))
                }
                next = JsonObject(next + ("pages" to JsonArray(nextPages)))
            }
            val groups = next["groups"] as? JsonArray
            if (groups != null) {
                val nextGroups = groups.map { groupElement ->
                    val group = groupElement as? JsonObject ?: return@map groupElement
                    val members = group["members"] as? JsonArray ?: return@map group
                    val nextMembers = members.map { memberElement ->
                        val member = memberElement as? JsonObject ?: return@map memberElement
                        if (member.string("gauge_ref") == oldRef) {
                            JsonObject(member + ("gauge_ref" to JsonPrimitive(newRef)))
                        } else {
                            member
                        }
                    }
                    JsonObject(group + ("members" to JsonArray(nextMembers)))
                }
                next = JsonObject(next + ("groups" to JsonArray(nextGroups)))
            }
            return next
        }

        /** One instance of a dash document, found by page id and gauge ref. */
        fun instanceOf(dash: JsonObject, pageId: String, gaugeRef: String): JsonObject? {
            val pages = dash["pages"] as? JsonArray ?: return null
            for (element in pages) {
                val page = element as? JsonObject ?: continue
                if ((page["id"] as? JsonPrimitive)?.contentOrNull != pageId) continue
                val items = page["items"] as? JsonArray ?: continue
                for (itemElement in items) {
                    val item = itemElement as? JsonObject ?: continue
                    if (item.string("gauge_ref") == gaugeRef) return item
                }
            }
            return null
        }

        /**
         * The Baseline placement matching [gaugeRef] on [pageId] in
         * [currentDash]. An exact `gauge_ref` match wins. A factory fork
         * re-points the placement to the copy's id while the Baseline keeps the
         * pre-fork factory ref, so fall back to the item at the same page index
         * when the Baseline ref is no longer placed anywhere and the current
         * ref did not exist in the Baseline.
         */
        fun baselineInstanceOf(
            currentDash: JsonObject,
            baselineDash: JsonObject,
            pageId: String,
            gaugeRef: String,
        ): JsonObject? {
            instanceOf(baselineDash, pageId, gaugeRef)?.let { return it }
            val currentItems = pageItems(currentDash, pageId)
            val index = currentItems.indexOfFirst { it.string("gauge_ref") == gaugeRef }
            if (index < 0) return null
            val baselineItems = pageItems(baselineDash, pageId)
            val candidate = baselineItems.getOrNull(index) ?: return null
            val baselineRef = candidate.string("gauge_ref") ?: return null
            if (baselineRef == gaugeRef) return candidate
            fun refs(source: JsonObject): Set<String> {
                val pages = source["pages"] as? JsonArray ?: return emptySet()
                val out = HashSet<String>()
                for (element in pages) {
                    val page = element as? JsonObject ?: continue
                    val pageId = page.string("id") ?: continue
                    for (item in pageItems(source, pageId)) {
                        item.string("gauge_ref")?.let(out::add)
                    }
                }
                return out
            }
            if (baselineRef in refs(currentDash) || gaugeRef in refs(baselineDash)) return null
            return candidate
        }

        /**
         * The dash document with one instance added to [pageId]'s items, or
         * null when the page is gone.
         *
         * The new item sits above every existing one: `z` is the highest draw
         * order plus one, so a gauge added to a crowded page is the one the
         * finger just placed rather than one buried under another.
         */
        fun withAddedInstance(
            dash: JsonObject,
            pageId: String,
            gaugeRef: String,
            layout: JsonObject,
        ): JsonObject? {
            val pages = dash["pages"] as? JsonArray ?: return null
            var found = false
            val newPages = pages.map { element ->
                val page = element as? JsonObject ?: return@map element
                if ((page["id"] as? JsonPrimitive)?.contentOrNull != pageId) return@map element
                found = true
                val items = (page["items"] as? JsonArray)?.mapNotNull { it as? JsonObject }
                    ?: emptyList()
                val top = items.maxOfOrNull { (it["z"] as? JsonPrimitive)?.intOrNull ?: 0 } ?: 0
                val item = JsonObject(
                    linkedMapOf(
                        "gauge_ref" to JsonPrimitive(gaugeRef),
                        "layout" to layout,
                        "z" to JsonPrimitive(top + 1),
                    ),
                )
                JsonObject(page + ("items" to JsonArray(items + item)))
            }
            if (!found) return null
            return JsonObject(dash + ("pages" to JsonArray(newPages)))
        }

        /**
         * The replacement item for "Reset this placement": the Baseline's
         * item, re-pointed at [gaugeRef] when the placement is a fork, while
         * preserving the current placement's `group` membership hint so a
         * grouped member does not become an orphan the group still lists.
         */
        fun resetInstanceReplacement(
            current: JsonObject?,
            baseline: JsonObject,
            gaugeRef: String,
        ): JsonObject {
            val refAdjusted = if (baseline.string("gauge_ref") != gaugeRef) {
                JsonObject(baseline + ("gauge_ref" to JsonPrimitive(gaugeRef)))
            } else {
                baseline
            }
            val group = current?.string("group") ?: return refAdjusted
            return JsonObject(refAdjusted + ("group" to JsonPrimitive(group)))
        }

        /** The dash document with one instance replaced; a missing page is left alone. */
        fun withInstance(
            dash: JsonObject,
            pageId: String,
            gaugeRef: String,
            replacement: JsonObject,
        ): JsonObject {
            val pages = dash["pages"] as? JsonArray ?: return dash
            val newPages = pages.map { element ->
                val page = element as? JsonObject ?: return@map element
                if ((page["id"] as? JsonPrimitive)?.contentOrNull != pageId) return@map element
                val items = page["items"] as? JsonArray ?: return@map element
                val newItems = items.map { itemElement ->
                    val item = itemElement as? JsonObject ?: return@map itemElement
                    if (item.string("gauge_ref") == gaugeRef) replacement else itemElement
                }
                JsonObject(page + ("items" to JsonArray(newItems)))
            }
            return JsonObject(dash + ("pages" to JsonArray(newPages)))
        }

        /**
         * Every instance binding a dash document implies, ready for the
         * decoder.
         *
         * A remap is per instance, so the list is per instance: a gauge placed
         * twice with one instance remapped yields the remap **and** a blank
         * binding for the other instance, which keeps its authored channel.
         * An entry for an instance of a gauge no instance remapped would say
         * nothing, so those are omitted (an override-free dash is empty).
         */
        fun channelOverridesOf(dash: JsonObject): List<ChannelOverride> {
            val pages = dash["pages"] as? JsonArray ?: return emptyList()
            class Instance(val page: String?, val ref: String, val channel: String?)
            val instances = ArrayList<Instance>()
            for (element in pages) {
                val page = element as? JsonObject ?: continue
                val pageId = (page["id"] as? JsonPrimitive)?.contentOrNull
                val items = page["items"] as? JsonArray ?: continue
                for (itemElement in items) {
                    val item = itemElement as? JsonObject ?: continue
                    val ref = item.string("gauge_ref") ?: continue
                    val channel = (item["channel_override"] as? JsonPrimitive)
                        ?.contentOrNull
                        ?.takeIf { it.isNotBlank() }
                    instances.add(Instance(pageId, ref, channel))
                }
            }
            val remappedGauges = instances.filter { it.channel != null }.mapTo(HashSet()) { it.ref }
            if (remappedGauges.isEmpty()) return emptyList()
            return instances.mapNotNull { instance ->
                when {
                    instance.channel != null -> ChannelOverride(instance.ref, instance.channel, instance.page)
                    instance.ref in remappedGauges ->
                        ChannelOverride(instance.ref, "", instance.page)
                    else -> null
                }
            }
        }
    }
}
