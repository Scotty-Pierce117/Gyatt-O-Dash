package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * One entry's **buffered edit session** (issue #62, decision #36).
 *
 * Entering edit mode snapshots the committed documents into this object; every
 * edit surface writes it instead of the documents. [DocumentStore] renders the
 * buffer to the host and commits it on Save. Two promises hold the design
 * together:
 *
 * - **Nothing uncommitted ever overwrites a document.** Only [DocumentStore.saveSession]
 *   writes the committed document files.
 * - **Uncommitted edits are never silently lost.** After every completed action
 *   the buffer is mirrored to an atomic scratch file (`session-draft.json`).
 *   A recreate or a cold start that restores edit mode re-opens the session from
 *   that draft, with a visible note in the session state. Below that, a
 *   deliberate exit with a dirty buffer asks Save / Discard / Stay.
 *
 * **History design.** One action is one step, 100 deep. Each step records the
 * buffer *checkpoint* (the dash document plus the gauge documents, removed-gauge
 * tombstones included) **before** the action. `JsonObject` is immutable and this
 * process never mutates one in place, so a checkpoint is a handful of object
 * references with structural sharing: a layout drag stores one small dash
 * spine, not a copy of the background asset. Undo restores the checkpoint,
 * redo the checkpoint it displaced. This was chosen over hand-written inverse
 * operations because several actions are not cleanly invertible — reset-all
 * deletes and later restores a whole document set, a background edit prunes a
 * shared asset, a group edit rewrites every member's membership and fade — and
 * a wrong inverse is exactly the silent data loss this issue exists to prevent.
 * The 100-step cap bounds the log; redo is cleared by every new action.
 *
 * **History across recreate.** The draft carries the buffer only, plus an
 * informational action count and serial. Undo/redo are session-only even across
 * a recreate: the data is preserved, but the undo trail of a process that no
 * longer exists is not replayed. That is the smaller promise of the two the
 * issue allowed, and it keeps the draft one buffer rather than 100 checkpoints.
 */
class EditSession internal constructor(
    val entryId: String,
    private val scratchFile: File,
    dash: JsonObject,
    gauges: Map<String, JsonObject>,
    private val baselineDash: JsonObject?,
    private val baselineGauges: Map<String, JsonObject>?,
    draft: Restored?,
    draftProblem: String? = null,
) {

    /** What a scratch file carries: the buffer and when it was written. */
    internal data class Restored(
        val dash: JsonObject,
        val gauges: Map<String, JsonObject>,
        val removed: Set<String>,
        val serial: Long,
        val actions: Int,
    )

    /**
     * A buffer state: the dash document, every gauge document, and tombstones.
     *
     * The text caches are carried into a checkpoint only when they already
     * exist (or are rendered by the no-op comparison), so a real edit does not
     * pay for serializing a document that never changed; and a no-op edit
     * compares the rendered text the session already keeps rather than
     * trusting reference identity alone.
     */
    private class Checkpoint(
        val dash: JsonObject,
        val gauges: Map<String, JsonObject>,
        val removed: Set<String>,
        var dashText: String? = null,
    ) {
        val gaugeTexts = HashMap<String, String>()

        fun dashText(): String = dashText ?: dash.toString().also { dashText = it }

        fun gaugeText(id: String): String =
            gaugeTexts.getOrPut(id) { gauges.getValue(id).toString() }
    }

    /** One recoverable copy of the buffer, taken on the calling thread. */
    private class ScratchSnapshot(
        val epoch: Long,
        val serial: Long,
        val actions: Int,
        val redo: Int,
        val dash: JsonObject,
        val gauges: List<JsonObject>,
        val removed: List<String>,
    )

    /**
     * The edit surface's view of the session. [gaugesJson] is every gauge
     * document the buffer carries, so a restored or undone session can push
     * the whole set through `setGauges` and have the host rebuild exactly what
     * the buffer says.
     */
    data class State(
        val dirty: Boolean,
        val canUndo: Boolean,
        val canRedo: Boolean,
        val restored: Boolean,
        val note: String?,
        val dashJson: String,
        val gaugesJson: List<String>,
        val serial: Long,
    )

    private var dash: JsonObject = dash
    private val gauges = LinkedHashMap<String, JsonObject>(gauges)
    /** Gauge documents the buffer removes from the document set on Save. */
    private val removed = LinkedHashSet<String>()

    // What the documents on disk say: the comparison that makes Save's write
    // set "every touched document, and only those" and that answers "dirty?".
    private var committedDashText: String = dash.toString()
    private val committedGaugeTexts = LinkedHashMap<String, String>()

    // Text caches: an action re-serialises only the document it touched.
    private var dashText: String? = committedDashText
    private val gaugeTexts = HashMap<String, String>()

    private val undoStack = ArrayDeque<Checkpoint>()
    private val redoStack = ArrayDeque<Checkpoint>()
    private var batchDepth = 0
    private var batchBefore: Checkpoint? = null
    private var serial = 0L
    @Volatile
    private var note: String? = null
    /** Cached `dash != baseline`; edits and undo/redo invalidate it. */
    private var differsFromBaselineCache: Boolean? = null

    // The recovery draft is written on one background thread; only the newest
    // snapshot needs to land, so a burst of actions coalesces to one write.
    private val scratchLock = Any()
    private var scratchEpoch = 0L
    private val pendingScratch = AtomicReference<ScratchSnapshot?>(null)
    private val scratchQueued = AtomicBoolean(false)

    /** Whether the buffer came back from a scratch draft. */
    val restored: Boolean = draft != null

    init {
        for ((id, gauge) in gauges) {
            committedGaugeTexts[id] = gauge.toString()
        }
        if (draft != null) {
            this.dash = draft.dash
            dashText = null
            this.gauges.clear()
            this.gauges.putAll(draft.gauges)
            removed.addAll(draft.removed)
            serial = draft.serial
            note = if (dirty) "Unsaved edits restored." else null
        } else if (draftProblem != null) {
            note = draftProblem
        }
    }

    val dirty: Boolean
        get() {
            if (removed.isNotEmpty()) return true
            if (dashJson() != committedDashText) return true
            if (gauges.size != committedGaugeTexts.size) return true
            return gauges.any { (id, _) -> gaugeText(id) != committedGaugeTexts[id] }
        }

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun gauge(id: String): JsonObject? = gauges[id]

    /** The dash document as the host consumes it. */
    fun dashJson(): String = dashText ?: dash.toString().also { dashText = it }

    /** A gauge document's buffer text, or null when the buffer does not carry it. */
    fun gaugeJson(id: String): String? = gauges[id]?.let { gaugeText(id) }

    fun state(): State = State(
        dirty = dirty,
        canUndo = canUndo,
        canRedo = canRedo,
        restored = restored,
        note = note,
        dashJson = dashJson(),
        gaugesJson = gauges.keys.mapNotNull { id -> gaugeJson(id) },
        serial = serial,
    )

    /**
     * The view the edit surfaces use: the dash plus every gauge, at their
     * current buffer values (no document is read here).
     */
    fun dashForEdit(): JsonObject = dash

    /** Whether the buffer's dash has moved away from the Baseline (reset target). */
    fun differsFromBaseline(): Boolean = differsFromBaselineCache ?: run {
        val baseline = baselineDash ?: return false
        (baseline !== dash && baseline != dash).also { differsFromBaselineCache = it }
    }

    // -- actions ---------------------------------------------------------------

    /**
     * One completed action: apply [block], then record the checkpoint it
     * started from when it actually changed the buffer. A preview must not go
     * through here — nothing that is not a completed action may reach history
     * or the scratch.
     */
    fun <T> action(block: () -> T): T {
        if (batchDepth > 0) return block()
        val before = checkpoint()
        return try {
            block()
        } finally {
            // A throwing block may have moved the buffer before it failed; the
            // checkpoint and draft must still exist so Undo can take it back.
            record(before)
        }
    }

    /**
     * Several buffer writes as **one** action (a gauge editor Apply writes the
     * range and the units; that is one step). Nested brackets collapse into the
     * outermost one.
     */
    fun <T> batch(block: () -> T): T {
        if (batchDepth == 0) batchBefore = checkpoint()
        batchDepth++
        try {
            return block()
        } finally {
            batchDepth--
            if (batchDepth == 0) {
                val before = batchBefore
                batchBefore = null
                if (before != null) record(before)
            }
        }
    }

    /** The dash document, edited in place; one action. */
    fun editDash(edit: (JsonObject) -> JsonObject): JsonObject = action {
        val next = edit(dash)
        if (next !== dash) {
            dash = next
            dashText = null
            differsFromBaselineCache = null
        }
        next
    }

    /** One gauge document, edited in place; one action. Null when absent. */
    fun editGauge(id: String, edit: (JsonObject) -> JsonObject): JsonObject? {
        val current = gauges[id] ?: return null
        return action {
            val next = edit(current)
            if (next !== current) {
                gauges[id] = next
                gaugeTexts.remove(id)
            }
            next
        }
    }

    /** "Reset this placement": the Baseline's item replaces the buffer's. */
    fun resetInstance(pageId: String, gaugeRef: String): String {
        val baselineItem = baselineDash?.let { DocumentStore.instanceOf(it, pageId, gaugeRef) }
        if (baselineItem != null) {
            editDash { DocumentStore.withInstance(it, pageId, gaugeRef, baselineItem) }
        }
        return dashJson()
    }

    /**
     * Adds one gauge document and one placement as **one action** (issue #65):
     * the palette's tap is one undo step, and the dash is never left pointing
     * at a document the buffer does not carry.
     *
     * The document keeps its own id when that id is free in this dashboard;
     * otherwise a fresh id is minted for the copy (a gauge saved from another
     * dashboard may legitimately carry an id this dash already uses). The
     * document's `id` is the file name Save writes, so the rewrite is what
     * keeps the add from overwriting an existing gauge.
     *
     * Returns the id the buffer carries, or null when the page is gone.
     */
    fun addGauge(
        document: JsonObject,
        pageId: String,
        layout: JsonObject,
    ): String? {
        val wanted = GaugeFiles.id(document) ?: return null
        val id = if (wanted !in gauges) wanted else GaugeFiles.newId()
        var added: String? = null
        action {
            val placed = DocumentStore.withAddedInstance(dash, pageId, id, layout)
                ?: return@action
            gauges[id] = if (id == wanted) document else GaugeFiles.withId(document, id)
            gaugeTexts.remove(id)
            removed.remove(id)
            dash = placed
            dashText = null
            differsFromBaselineCache = null
            added = id
        }
        return added
    }

    /**
     * Swaps one gauge document for another id (issue #68 re-scope, fork on
     * first edit): the new document takes the old one's place in the buffer,
     * every placement and group membership that named [oldId] is re-pointed at
     * the new document's id, and the old document is tombstoned so Save
     * removes its file if one was committed. One action, so Undo returns the
     * dashboard to the factory gauge. Returns the new gauge id, or null when
     * the old document is absent, the new id is missing, malformed, unchanged
     * or already in use.
     */
    fun replaceGauge(oldId: String, document: JsonObject): String? {
        val newId = GaugeFiles.id(document) ?: return null
        if (!FILE_ID_PATTERN.matches(newId)) return null
        if (newId == oldId || gauges.containsKey(newId)) return null
        if (!gauges.containsKey(oldId)) return null
        action {
            val nextDash = DocumentStore.withGaugeRef(dash, oldId, newId)
            val nextGauges = LinkedHashMap<String, JsonObject>()
            for ((id, gauge) in gauges) {
                if (id == oldId) nextGauges[newId] = document else nextGauges[id] = gauge
            }
            gauges.clear()
            gauges.putAll(nextGauges)
            gaugeTexts.remove(oldId)
            gaugeTexts.remove(newId)
            removed.add(oldId)
            removed.remove(newId)
            dash = nextDash
            dashText = null
            differsFromBaselineCache = null
        }
        return newId
    }

    /**
     * "Reset to baseline": the Baseline's whole document set replaces the buffer's.
     * Gauges the Baseline does not carry are tombstoned; Save deletes their
     * files. Returns false when the entry has no Baseline to reset to.
     */
    fun resetAll(): Boolean {
        val baseDash = baselineDash ?: return false
        val baseGauges = baselineGauges ?: emptyMap()
        // `name` is phone-owned (issue #57): the Baseline predates a rename, so
        // restoring its `dash` verbatim would silently un-name the dashboard in
        // the document and every export while the index keeps the new name.
        val name = dash["name"]
        val nextDash = if (name != null) JsonObject(baseDash + ("name" to name)) else baseDash
        action {
            val before = gauges.keys.toSet()
            dash = nextDash
            dashText = null
            differsFromBaselineCache = baseDash !== nextDash && baseDash != nextDash
            gauges.clear()
            gauges.putAll(baseGauges)
            gaugeTexts.clear()
            removed.clear()
            // Every gauge not in the Baseline must leave the document set: the
            // ones the buffer carried, and any a previous session committed.
            removed.addAll((before + committedGaugeTexts.keys) - baseGauges.keys)
        }
        return true
    }

    // -- history ---------------------------------------------------------------

    fun undo(): Boolean {
        val before = undoStack.removeLastOrNull() ?: return false
        redoStack.addLast(checkpoint())
        apply(before)
        return true
    }

    fun redo(): Boolean {
        val after = redoStack.removeLastOrNull() ?: return false
        undoStack.addLast(checkpoint())
        if (undoStack.size > MAX_HISTORY) undoStack.removeFirst()
        apply(after)
        return true
    }

    // -- Save's write set ------------------------------------------------------

    /** The dash text to write, or null when the disk already carries it. */
    fun dashToWrite(): String? = dashJson().takeIf { it != committedDashText }

    /** Gauge documents whose buffer text differs from the disk, by id. */
    fun gaugesToWrite(): Map<String, String> = buildMap {
        for ((id, _) in gauges) {
            val text = gaugeText(id)
            if (text != committedGaugeTexts[id]) put(id, text)
        }
    }

    /** Gauge ids the buffer removes from the document set. */
    fun gaugesToDelete(): Set<String> = removed.toSet()

    /**
     * Re-bases the session on the documents just written, so a second Save
     * writes only what changed since. Called after every write succeeded.
     */
    fun markSaved() {
        committedDashText = dashJson()
        committedGaugeTexts.clear()
        for (id in gauges.keys) committedGaugeTexts[id] = gaugeText(id)
        removed.clear()
        note = null
    }

    // -- scratch ---------------------------------------------------------------

    /**
     * Mirrors the buffer to the atomic scratch file on a background
     * single-thread executor. The snapshot is taken synchronously (it is a few
     * immutable references, with structural sharing) and the multi-megabyte
     * serialisation + fsync happen off the UI thread. A burst of actions
     * coalesces by serial: only the newest snapshot is retained pending and
     * written, so the draft stays one recoverable buffer without blocking the
     * edit surface on every tap.
     *
     * The draft is the only copy of an uncommitted edit if the process dies, so
     * a write failure is reported in the session note rather than thrown into
     * the edit surface.
     */
    fun persistScratch() {
        val epoch = synchronized(scratchLock) { scratchEpoch }
        val snapshot = ScratchSnapshot(
            epoch = epoch,
            serial = serial,
            actions = undoStack.size,
            redo = redoStack.size,
            dash = dash,
            gauges = gauges.values.toList(),
            removed = removed.toList(),
        )
        pendingScratch.set(snapshot)
        enqueueScratchDrain()
    }

    private fun enqueueScratchDrain() {
        if (!scratchQueued.compareAndSet(false, true)) return
        scratchExecutor.execute {
            try {
                drainScratch()
            } finally {
                scratchQueued.set(false)
                // A snapshot may have arrived between the empty poll and the
                // flag clearing; make sure it is not stranded.
                if (pendingScratch.get() != null) enqueueScratchDrain()
            }
        }
    }

    private fun drainScratch() {
        while (true) {
            val snapshot = pendingScratch.getAndSet(null) ?: return
            writeScratch(snapshot)
        }
    }

    private fun writeScratch(snapshot: ScratchSnapshot) {
        val root = JsonObject(
            buildMap {
                put("kind", JsonPrimitive(SCRATCH_KIND))
                put("format_version", JsonPrimitive(SCRATCH_VERSION))
                put("dashboard_id", JsonPrimitive(entryId))
                put("serial", JsonPrimitive(snapshot.serial))
                put("actions", JsonPrimitive(snapshot.actions))
                put("redo", JsonPrimitive(snapshot.redo))
                put("dash", snapshot.dash)
                put("gauges", JsonArray(snapshot.gauges))
                put("removed_gauges", JsonArray(snapshot.removed.map { JsonPrimitive(it) }))
            },
        )
        val text = root.toString()
        synchronized(scratchLock) {
            // A Save or Discard superseded this snapshot while it was being
            // rendered: it must not resurrect the draft afterwards.
            if (snapshot.epoch != scratchEpoch) return
            try {
                writeAtomically(scratchFile, text)
            } catch (e: Exception) {
                note = "The recovery draft could not be written: ${e.message ?: "storage failed"}"
            }
        }
    }

    /**
     * Deletes the scratch draft once the buffer is saved or deliberately
     * dropped. Any pending or in-flight background write is invalidated first;
     * an in-flight write holds [scratchLock], so the delete happens after it
     * completes and no stale snapshot can land afterwards.
     */
    fun discardScratch() {
        synchronized(scratchLock) {
            scratchEpoch += 1
            pendingScratch.set(null)
            runCatching { scratchFile.delete() }
        }
    }

    /** Test seam: waits for every scheduled background draft write to finish. */
    internal fun flushScratch() {
        val latch = java.util.concurrent.CountDownLatch(1)
        scratchExecutor.execute { latch.countDown() }
        latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
    }

    // -- internals -------------------------------------------------------------

    private fun checkpoint(): Checkpoint =
        Checkpoint(dash, LinkedHashMap(gauges), LinkedHashSet(removed), dashText).also { c ->
            c.gaugeTexts.putAll(gaugeTexts)
        }

    private fun apply(state: Checkpoint) {
        dash = state.dash
        dashText = null
        differsFromBaselineCache = null
        gauges.clear()
        gauges.putAll(state.gauges)
        gaugeTexts.clear()
        removed.clear()
        removed.addAll(state.removed)
        serial += 1
        persistScratch()
    }

    private fun record(before: Checkpoint) {
        val after = checkpoint()
        val unchanged = same(before, after)
        // Keep the texts the comparison rendered for reuse by the next
        // checkpoint and by the host push (the buffer still carries them).
        after.dashText?.let { dashText = it }
        for ((id, text) in after.gaugeTexts) {
            if (gauges.containsKey(id)) gaugeTexts[id] = text
        }
        if (unchanged) return
        undoStack.addLast(before)
        if (undoStack.size > MAX_HISTORY) undoStack.removeFirst()
        redoStack.clear()
        serial += 1
        persistScratch()
    }

    /**
     * Reference identity is the fast path, not the truth: the editors rebuild
     * immutable JSON objects even when the values they wrote did not change,
     * so two references that differ may still be the same document. Fall back
     * to comparing the rendered text (cached on the checkpoint) before calling
     * an action a change — a no-op Apply must not add an undo step, clear redo
     * or evict real history.
     */
    private fun same(a: Checkpoint, b: Checkpoint): Boolean {
        if (a.dash !== b.dash && a.dashText() != b.dashText()) return false
        if (a.removed != b.removed) return false
        if (a.gauges.keys != b.gauges.keys) return false
        for ((id, gauge) in a.gauges) {
            val other = b.gauges[id] ?: return false
            if (gauge !== other && a.gaugeText(id) != b.gaugeText(id)) return false
        }
        return true
    }

    private fun gaugeText(id: String): String =
        gaugeTexts.getOrPut(id) { gauges.getValue(id).toString() }

    companion object {
        /** The issue's depth: 100 actions, oldest evicted. */
        const val MAX_HISTORY = 100

        private const val SCRATCH_KIND = "gyatt-session-draft"
        private const val SCRATCH_VERSION = 1

        /** One background writer for every session's recovery draft. */
        private val scratchExecutor: ExecutorService =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "gyatt-scratch").apply { isDaemon = true }
            }

        /** Test seam: drains every session's scheduled recovery-draft writes. */
        internal fun awaitScratchIdle() {
            repeat(3) {
                val latch = java.util.concurrent.CountDownLatch(1)
                scratchExecutor.execute { latch.countDown() }
                if (!latch.await(5, java.util.concurrent.TimeUnit.SECONDS)) return
            }
        }

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = false
        }

        /**
         * Reads a scratch draft. A draft that is absent, torn, names another
         * entry, or carries an unusable gauge id answers null: it is never
         * allowed to become a document, and the committed documents stand.
         */
        internal fun readScratch(file: File, entryId: String): Restored? {
            val text = file.takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }
                ?: return null
            val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                ?: return null
            if ((root["kind"] as? JsonPrimitive)?.contentOrNull != SCRATCH_KIND) return null
            if ((root["format_version"] as? JsonPrimitive)?.intOrNull != SCRATCH_VERSION) return null
            if ((root["dashboard_id"] as? JsonPrimitive)?.contentOrNull != entryId) return null
            val dash = root["dash"] as? JsonObject ?: return null
            if (dash["pages"] !is JsonArray) return null
            val gaugeArray = root["gauges"] as? JsonArray ?: return null
            val gauges = LinkedHashMap<String, JsonObject>()
            for (element in gaugeArray) {
                val gauge = element as? JsonObject ?: return null
                val id = (gauge["id"] as? JsonPrimitive)?.contentOrNull ?: return null
                if (!FILE_ID_PATTERN.matches(id)) return null
                gauges[id] = gauge
            }
            val removed = (root["removed_gauges"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.filter { FILE_ID_PATTERN.matches(it) }
                ?.toSet()
                ?: emptySet()
            return Restored(
                dash = dash,
                gauges = gauges,
                removed = removed,
                serial = (root["serial"] as? JsonPrimitive)?.longOrNull ?: 0L,
                actions = (root["actions"] as? JsonPrimitive)?.intOrNull ?: 0,
            )
        }
    }
}
