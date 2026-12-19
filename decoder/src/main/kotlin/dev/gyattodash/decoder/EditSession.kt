package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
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
 * One entry's **buffered edit session** (issue #62, decision #36), scoped to
 * one of the dashboard's two **orientation layouts** (Spec #112, issue #114).
 *
 * Entering edit mode snapshots the committed documents into this object for
 * the orientation layout being edited — the document layout or the phone-side
 * alternate layout; every edit surface writes it instead of the documents.
 * [DocumentStore] renders the buffer to the host and commits it on Save. Two
 * promises hold the design together:
 *
 * - **Nothing uncommitted ever overwrites a document.** Only [DocumentStore.saveSession]
 *   writes the committed document files (and the phone-side layout file).
 * - **Uncommitted edits are never silently lost.** After every completed action
 *   the buffer is mirrored to an atomic scratch file (`session-draft.json`),
 *   including which orientation layout it edits. A recreate or a cold start
 *   that restores edit mode re-opens the session from that draft, with a
 *   visible note in the session state.
 *
 * **History design.** One action is one step, 100 deep. Each step records the
 * buffer *checkpoint* (the shared dash document, the gauge documents,
 * removed-gauge tombstones, the active alternate layout pages and the frame
 * aspect overrides) **before** the action. `JsonObject` is immutable and this
 * process never mutates one in place, so a checkpoint is a handful of object
 * references with structural sharing. Undo restores the checkpoint, redo the
 * checkpoint it displaced. The 100-step cap bounds the log; redo is cleared by
 * every new action. Each orientation layout has its own session, so switching
 * target starts a fresh history.
 *
 * **Document vs alternate layout.** The shared dash document always holds the
 * document layout's rects. In an alternate-layout session:
 * - layout edits change the alternate pages, never `dash.json`;
 * - shared edits (groups, bindings, backgrounds, gauges) change the shared
 *   document and render through the alternate rects;
 * - until the first action in that orientation the alternate layout is absent
 *   and the session renders today's fit view; the first action seeds the
 *   alternate layout in the reciprocal frame with every rect fit-copied from
 *   the document frame.
 *
 * **History across recreate.** The draft carries the buffer only, plus the
 * orientation layout being edited, an informational action count and serial.
 * Undo/redo are session-only even across a recreate.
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
    private val layout: Layout = Layout(),
) {

    /**
     * Which orientation layout the session edits, where the document layout
     * belongs, its baseline frame aspect and what is durably stored beside it.
     */
    data class Layout(
        /** The orientation layout this session edits: portrait or landscape. */
        val layoutOrientation: String = OrientationLayouts.LANDSCAPE,
        /** The orientation the document layout belongs to (recorded ownership). */
        val documentOrientation: String = layoutOrientation,
        /** The document layout's baseline frame aspect (Baseline/manifest or fallback). */
        val documentBaselineAspect: Double = Frames.LANDSCAPE,
        /** What the durable layout file carries (alternate pruned to the dash). */
        val storedLayouts: OrientationLayouts.StoredLayouts = OrientationLayouts.StoredLayouts(),
        /** A legacy index-only document override, honoured until Save migrates it. */
        val legacyDocumentFrameAspect: Double? = null,
    )

    /** The buffer's orientation-layout edits: alternate rects and both overrides. */
    internal data class LayoutEdits(
        val altPages: JsonObject? = null,
        val altOverride: Double? = null,
        val docOverride: Double? = null,
    )

    /** The orientation-layout state a recovery draft restored. */
    internal data class RestoredLayout(
        val layoutOrientation: String,
        val edits: LayoutEdits,
    )

    /** What a scratch file carries: the buffer and when it was written. */
    internal data class Restored(
        val dash: JsonObject,
        val gauges: Map<String, JsonObject>,
        val removed: Set<String>,
        val serial: Long,
        val actions: Int,
        /** Null only for a v1 draft written before orientation layouts existed. */
        val layout: RestoredLayout? = null,
    )

    /**
     * A buffer state: the shared dash document, every gauge document,
     * tombstones, the alternate layout pages and the frame-aspect overrides.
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
        val edits: LayoutEdits,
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
        val layoutOrientation: String,
        val edits: LayoutEdits,
        val alternateOrientation: String,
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
        /** The orientation layout this session edits. */
        val layoutOrientation: String = OrientationLayouts.LANDSCAPE,
        val isDocumentLayout: Boolean = true,
        /** The effective frame aspect of the layout this session is rendering. */
        val frameAspect: Double = Frames.LANDSCAPE,
        val frameAspectDefault: Double = Frames.LANDSCAPE,
        val frameAspectOverride: Double? = null,
        /** Whether "Reset to baseline" would change this orientation's layout. */
        val layoutDiffersFromBaseline: Boolean = false,
        /** Whether "Reset to baseline" applies to this layout now. */
        val canReset: Boolean = false,
    )

    /** The orientation layout this session edits: portrait or landscape. */
    val layoutOrientation: String = layout.layoutOrientation
    private val documentOrientation: String = layout.documentOrientation
    private val documentBaselineAspect: Double = layout.documentBaselineAspect
    /** The committed document-layout frame-aspect override as it is on disk. */
    private var diskDocumentFrameAspect: Double? = layout.storedLayouts.documentFrameAspect
    private val storedAlternate: OrientationLayouts.AlternateLayout? =
        layout.storedLayouts.alternate

    private var dash: JsonObject = dash
    private val gauges = LinkedHashMap<String, JsonObject>(gauges)
    /** Gauge documents the buffer removes from the document set on Save. */
    private val removed = LinkedHashSet<String>()

    // -- orientation-layout state ----------------------------------------------

    /** Alternate layout pages in the buffer; null while the alternate is unedited. */
    private var altPages: JsonObject? = null
    /** Alternate layout frame-aspect override in the buffer. */
    private var altOverride: Double? = null
    /** Document layout frame-aspect override in the buffer. */
    private var docOverride: Double? = null

    private var committedAltPages: JsonObject? = null
    private var committedAltOverride: Double? = null
    private var committedDocOverride: Double? = null

    // What the documents on disk say: the comparison that makes Save's write
    // set "every touched document, and only those" and that answers "dirty?".
    private var committedDashText: String = dash.toString()
    private val committedGaugeTexts = LinkedHashMap<String, String>()

    // Text caches: an action re-serialises only the document it touched.
    private var dashText: String? = committedDashText
    private val gaugeTexts = HashMap<String, String>()

    // Render cache for an alternate-layout session's effective dash.
    private var renderedValue: JsonObject? = null
    private var renderedText: String? = null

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

    /** Whether this session edits the document layout (else the alternate). */
    val isDocumentLayout: Boolean
        get() = layoutOrientation == documentOrientation

    init {
        for ((id, gauge) in gauges) {
            committedGaugeTexts[id] = gauge.toString()
        }
        // A legacy index-only override is the document layout's committed
        // value for dirty/reset purposes; diskDocumentFrameAspect stays what
        // the layout file actually carries, so a Save migrates it.
        committedDocOverride = layout.storedLayouts.documentFrameAspect
            ?: OrientationLayouts.usableAspect(layout.legacyDocumentFrameAspect)
        committedAltPages = storedAlternate?.pages
        committedAltOverride = storedAlternate?.frameAspect
        altPages = storedAlternate?.pages
        altOverride = storedAlternate?.frameAspect
        docOverride = committedDocOverride
        if (draft != null) {
            this.dash = draft.dash
            dashText = null
            this.gauges.clear()
            this.gauges.putAll(draft.gauges)
            removed.addAll(draft.removed)
            serial = draft.serial
            draft.layout?.let { restored ->
                altPages = restored.edits.altPages
                altOverride = restored.edits.altOverride
                docOverride = restored.edits.docOverride
            }
            invalidateRender()
            note = if (dirty) "Unsaved edits restored." else null
        } else if (draftProblem != null) {
            note = draftProblem
        }
    }

    val dirty: Boolean
        get() {
            if (removed.isNotEmpty()) return true
            if (sharedDashJson() != committedDashText) return true
            if (gauges.size != committedGaugeTexts.size) return true
            if (gauges.any { (id, _) -> gaugeText(id) != committedGaugeTexts[id] }) return true
            if (docOverride != committedDocOverride) return true
            if (altPages != committedAltPages) return true
            if (altOverride != committedAltOverride) return true
            return false
        }

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun gauge(id: String): JsonObject? = gauges[id]

    /** The shared dash document text (document layout rects; never the overlay). */
    private fun sharedDashJson(): String = dashText ?: dash.toString().also { dashText = it }

    /** The dash document as the host consumes it — this session's layout rects. */
    fun dashJson(): String {
        if (isDocumentLayout || altPages == null) return sharedDashJson()
        renderedText?.let { return it }
        val pages = altPages ?: return sharedDashJson()
        val rendered = OrientationLayouts.overlayLayout(
            dash,
            pages,
            documentEffectiveAspect(),
            alternateEffectiveAspect(),
        )
        val text = rendered.toString()
        renderedValue = rendered
        renderedText = text
        return text
    }

    /** The effective dash as an object (for patch math); never null. */
    private fun renderedDash(): JsonObject {
        if (isDocumentLayout || altPages == null) return dash
        renderedValue?.let { return it }
        val pages = altPages ?: return dash
        return OrientationLayouts.overlayLayout(
            dash,
            pages,
            documentEffectiveAspect(),
            alternateEffectiveAspect(),
        ).also { renderedValue = it }
    }

    private fun invalidateRender() {
        renderedValue = null
        renderedText = null
    }

    private fun documentEffectiveAspect(): Double =
        docOverride ?: documentBaselineAspect

    private fun alternateDefaultAspect(): Double =
        OrientationLayouts.reciprocal(documentBaselineAspect)

    private fun alternateEffectiveAspect(): Double =
        altOverride ?: alternateDefaultAspect()

    private fun alternateOrientationName(): String =
        if (isDocumentLayout) {
            OrientationLayouts.other(documentOrientation)
        } else {
            layoutOrientation
        }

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
        layoutOrientation = layoutOrientation,
        isDocumentLayout = isDocumentLayout,
        frameAspect = stateFrameAspect(),
        frameAspectDefault = stateFrameDefault(),
        frameAspectOverride = stateFrameOverride(),
        layoutDiffersFromBaseline = layoutDiffersFromBaseline(),
        canReset = canReset(),
    )

    private fun stateFrameAspect(): Double = when {
        isDocumentLayout -> docOverride ?: documentBaselineAspect
        altPages == null -> docOverride ?: documentBaselineAspect
        else -> altOverride ?: alternateDefaultAspect()
    }

    private fun stateFrameDefault(): Double =
        if (isDocumentLayout) documentBaselineAspect else alternateDefaultAspect()

    private fun stateFrameOverride(): Double? = when {
        isDocumentLayout -> docOverride
        altPages == null -> null
        else -> altOverride
    }

    /**
     * The view the edit surfaces use: the shared dash plus every gauge, at
     * their current buffer values (no document is read here).
     */
    fun dashForEdit(): JsonObject = dash

    /** Whether the buffer's dash has moved away from the Baseline (reset target). */
    fun differsFromBaseline(): Boolean = differsFromBaselineCache ?: run {
        val baseline = baselineDash ?: return false
        (baseline !== dash && baseline != dash).also { differsFromBaselineCache = it }
    }

    /** Whether "Reset to baseline" changes the orientation layout being edited. */
    fun layoutDiffersFromBaseline(): Boolean {
        if (!isDocumentLayout) {
            if (altOverride != null) return true
            val pages = altPages ?: return false
            return pages != OrientationLayouts.fitCopyPages(
                dash,
                documentEffectiveAspect(),
                alternateDefaultAspect(),
            )
        }
        return differsFromBaseline() || docOverride != null
    }

    /**
     * Whether "Reset to baseline" applies now: the document layout needs a
     * Baseline, while the alternate layout always resets to its fit-copy seed.
     */
    fun canReset(): Boolean =
        if (isDocumentLayout) baselineDash != null && layoutDiffersFromBaseline() else layoutDiffersFromBaseline()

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
            invalidateRender()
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

    /**
     * Applies a sparse patch map in this session. In the document layout the
     * patches bake straight into the shared dash; in the alternate layout the
     * `layout` part lands on the alternate pages (seeding them from the
     * document frame first when unedited) while the shared overrides (`z`,
     * `channel_override`, `motion_overrides`) still land in the shared dash.
     */
    fun applyAlternatePatch(
        patches: JsonObject,
        bake: (JsonObject, JsonObject) -> JsonObject,
    ) {
        action {
            val wasUnedited = altPages == null
            val beforeRender = renderedDash()
            val afterRender = bake(beforeRender, patches)
            val docAspect = documentEffectiveAspect()
            val newPages = if (wasUnedited) {
                OrientationLayouts.fitCopyPages(
                    afterRender,
                    docAspect,
                    alternateDefaultAspect(),
                )
            } else {
                OrientationLayouts.pagesFromDash(afterRender)
            }
            altPages = newPages
            if (wasUnedited) altOverride = null
            val stripped = stripLayoutPatches(patches)
            if (stripped != null) {
                val nextDash = bake(dash, stripped)
                if (nextDash !== dash) {
                    dash = nextDash
                    dashText = null
                    differsFromBaselineCache = null
                }
            }
            invalidateRender()
        }
    }

    /** "Reset this placement": the Baseline's item replaces the buffer's. */
    fun resetInstance(pageId: String, gaugeRef: String): String {
        val baselineItem = baselineDash?.let { DocumentStore.instanceOf(it, pageId, gaugeRef) }
        if (!isDocumentLayout) {
            action {
                val wasUnedited = altPages == null
                val targetAspect = if (wasUnedited) {
                    alternateDefaultAspect()
                } else {
                    alternateEffectiveAspect()
                }
                if (wasUnedited) {
                    altPages = OrientationLayouts.fitCopyPages(
                        dash,
                        documentEffectiveAspect(),
                        alternateDefaultAspect(),
                    )
                }
                if (baselineItem != null) {
                    val existingItem = DocumentStore.instanceOf(dash, pageId, gaugeRef)
                    val existingLayout = existingItem?.get("layout") as? JsonObject
                    val replacement = if (existingLayout != null) {
                        JsonObject(baselineItem + ("layout" to existingLayout))
                    } else {
                        baselineItem
                    }
                    val nextDash = DocumentStore.withInstance(dash, pageId, gaugeRef, replacement)
                    if (nextDash !== dash) {
                        dash = nextDash
                        dashText = null
                        differsFromBaselineCache = null
                    }
                    val baselineLayout = baselineItem["layout"] as? JsonObject
                    if (baselineLayout != null && altPages != null) {
                        altPages = withPageRect(
                            altPages!!,
                            pageId,
                            gaugeRef,
                            OrientationLayouts.fitCopyRect(
                                baselineLayout,
                                documentBaselineAspect,
                                targetAspect,
                            ),
                        )
                    }
                }
                invalidateRender()
            }
            return dashJson()
        }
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
     * The new instance gets [layout] in the layout this session edits and
     * [otherLayout] (frame-centre, grid-snapped by default) in the other
     * orientation's layout when that layout is already stored. A still-unedited
     * alternate keeps the normal fit-seed behaviour; when the alternate is the
     * layout being edited, the first Place seeds the existing rects and places
     * the new one at the frame centre.
     */
    fun addGauge(
        document: JsonObject,
        pageId: String,
        layout: JsonObject,
        otherLayout: JsonObject? = null,
    ): String? {
        val wanted = GaugeFiles.id(document) ?: return null
        val id = if (wanted !in gauges) wanted else GaugeFiles.newId()
        val otherRect = otherLayout ?: GaugeFiles.centrePlacement().toJson()
        var added: String? = null
        action {
            val placed: JsonObject
            if (isDocumentLayout) {
                placed = DocumentStore.withAddedInstance(dash, pageId, id, layout)
                    ?: return@action
                if (altPages != null) {
                    altPages = withPageRect(altPages!!, pageId, id, otherRect)
                }
            } else {
                if (altPages == null) {
                    val seeded = OrientationLayouts.fitCopyPages(
                        dash,
                        documentEffectiveAspect(),
                        alternateDefaultAspect(),
                    )
                    placed = DocumentStore.withAddedInstance(dash, pageId, id, otherRect)
                        ?: return@action
                    altPages = withPageRect(seeded, pageId, id, layout)
                } else {
                    placed = DocumentStore.withAddedInstance(dash, pageId, id, otherRect)
                        ?: return@action
                    altPages = withPageRect(altPages!!, pageId, id, layout)
                }
            }
            gauges[id] = if (id == wanted) document else GaugeFiles.withId(document, id)
            gaugeTexts.remove(id)
            removed.remove(id)
            dash = placed
            dashText = null
            invalidateRender()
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
            invalidateRender()
            differsFromBaselineCache = null
        }
        return newId
    }

    /**
     * "Reset to baseline" for the orientation layout being edited:
     * - document layout: the Baseline's whole document set replaces the
     *   buffer's and the document frame-aspect override is cleared; the other
     *   orientation's stored layout is untouched;
     * - alternate layout: the alternate layout returns to the unedited
     *   fit-copy state and its override is cleared; the shared documents and
     *   document layout are untouched.
     * Gauges the Baseline does not carry are tombstoned in the document reset;
     * Save deletes their files. False when the entry has no Baseline.
     */
    fun resetAll(): Boolean {
        if (!isDocumentLayout) {
            // The alternate layout's baseline is its unedited fit-copy seed:
            // the document layout uniformly fitted into the reciprocal frame,
            // with no frame-aspect override. No imported Baseline is needed.
            action {
                altPages = OrientationLayouts.fitCopyPages(
                    dash,
                    documentEffectiveAspect(),
                    alternateDefaultAspect(),
                )
                altOverride = null
                invalidateRender()
            }
            return true
        }
        if (baselineDash == null) return false
        val baseDash = baselineDash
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
            docOverride = null
            invalidateRender()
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

    /** The shared dash text to write, or null when the disk already carries it. */
    fun dashToWrite(): String? = sharedDashJson().takeIf { it != committedDashText }

    /** Gauge documents whose buffer text differs from the disk, by id. */
    fun gaugesToWrite(): Map<String, String> = buildMap {
        for ((id, _) in gauges) {
            val text = gaugeText(id)
            if (text != committedGaugeTexts[id]) put(id, text)
        }
    }

    /** Gauge ids the buffer removes from the document set. */
    fun gaugesToDelete(): Set<String> = removed.toSet()

    private fun normalizedStoredLayouts(): OrientationLayouts.StoredLayouts {
        val alternate = altPages?.let { pages ->
            OrientationLayouts.AlternateLayout(
                orientation = alternateOrientationName(),
                pages = OrientationLayouts.prunePages(pages, dash),
                frameAspect = altOverride,
            )
        }
        return OrientationLayouts.StoredLayouts(
            documentFrameAspect = docOverride,
            alternate = alternate,
        )
    }

    private fun committedStoredLayouts(): OrientationLayouts.StoredLayouts =
        OrientationLayouts.StoredLayouts(
            documentFrameAspect = diskDocumentFrameAspect,
            alternate = committedAltPages?.let { pages ->
                OrientationLayouts.AlternateLayout(
                    orientation = alternateOrientationName(),
                    pages = pages,
                    frameAspect = committedAltOverride,
                )
            },
        )

    /**
     * The layout file contents Save must write, or null when the phone-side
     * layout state is unchanged since the last Save. An empty result means the
     * layout file should be removed.
     */
    fun layoutsToWrite(): OrientationLayouts.StoredLayouts? =
        normalizedStoredLayouts().takeIf { it != committedStoredLayouts() }

    /**
     * Re-bases the session on the documents just written, so a second Save
     * writes only what changed since. Called after every write succeeded.
     */
    fun markSaved() {
        committedDashText = sharedDashJson()
        committedGaugeTexts.clear()
        for (id in gauges.keys) committedGaugeTexts[id] = gaugeText(id)
        removed.clear()
        val stored = normalizedStoredLayouts()
        altPages = stored.alternate?.pages
        altOverride = stored.alternate?.frameAspect
        docOverride = stored.documentFrameAspect
        committedAltPages = altPages
        committedAltOverride = altOverride
        committedDocOverride = docOverride
        diskDocumentFrameAspect = stored.documentFrameAspect
        invalidateRender()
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
            layoutOrientation = layoutOrientation,
            edits = LayoutEdits(altPages, altOverride, docOverride),
            alternateOrientation = alternateOrientationName(),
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
        val alternate = snapshot.edits.altPages?.let { pages ->
            JsonObject(
                buildMap {
                    put("orientation", JsonPrimitive(snapshot.alternateOrientation))
                    snapshot.edits.altOverride?.let { put("frame_aspect", JsonPrimitive(it)) }
                    put("pages", pages)
                },
            )
        } ?: JsonNull
        val root = JsonObject(
            buildMap {
                put("kind", JsonPrimitive(SCRATCH_KIND))
                put("format_version", JsonPrimitive(SCRATCH_VERSION))
                put("dashboard_id", JsonPrimitive(entryId))
                put("serial", JsonPrimitive(snapshot.serial))
                put("actions", JsonPrimitive(snapshot.actions))
                put("redo", JsonPrimitive(snapshot.redo))
                put("layout_orientation", JsonPrimitive(snapshot.layoutOrientation))
                put(
                    "document_frame_aspect",
                    snapshot.edits.docOverride?.let { JsonPrimitive(it) } ?: JsonNull,
                )
                put("alternate", alternate)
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
        Checkpoint(
            dash,
            LinkedHashMap(gauges),
            LinkedHashSet(removed),
            LayoutEdits(altPages, altOverride, docOverride),
            dashText,
        ).also { c -> c.gaugeTexts.putAll(gaugeTexts) }

    private fun apply(state: Checkpoint) {
        dash = state.dash
        dashText = null
        differsFromBaselineCache = null
        gauges.clear()
        gauges.putAll(state.gauges)
        gaugeTexts.clear()
        removed.clear()
        removed.addAll(state.removed)
        altPages = state.edits.altPages
        altOverride = state.edits.altOverride
        docOverride = state.edits.docOverride
        invalidateRender()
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
        // The first completed edit in the alternate orientation creates the
        // alternate layout in the reciprocal frame, every rect fit-copied from
        // the document frame.
        if (!isDocumentLayout && altPages == null) {
            altPages = OrientationLayouts.fitCopyPages(
                dash,
                documentEffectiveAspect(),
                alternateDefaultAspect(),
            )
            altOverride = null
            invalidateRender()
        }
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
        if (a.edits.altPages != b.edits.altPages) return false
        if (a.edits.altOverride != b.edits.altOverride) return false
        if (a.edits.docOverride != b.edits.docOverride) return false
        return true
    }

    private fun gaugeText(id: String): String =
        gaugeTexts.getOrPut(id) { gauges.getValue(id).toString() }

    // -- patch / layout helpers ------------------------------------------------

    private fun withPageRect(
        pages: JsonObject,
        pageId: String,
        gaugeRef: String,
        rect: JsonObject,
    ): JsonObject {
        val existingPage = pages[pageId] as? JsonObject ?: JsonObject(emptyMap())
        val nextPage = JsonObject(existingPage + (gaugeRef to rect))
        return JsonObject(pages + (pageId to nextPage))
    }

    /** The patch map with every `layout` removed; null when nothing remains. */
    private fun stripLayoutPatches(patches: JsonObject): JsonObject? {
        val patchPages = patches["pages"] as? JsonObject ?: return null
        var any = false
        val newPages = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        for ((pageId, instancesElement) in patchPages) {
            val instances = instancesElement as? JsonObject ?: continue
            val newInstances = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
            for ((ref, patchElement) in instances) {
                val patch = patchElement as? JsonObject ?: continue
                val withoutLayout = JsonObject(patch - "layout")
                if (withoutLayout.isNotEmpty()) {
                    newInstances[ref] = withoutLayout
                    any = true
                }
            }
            if (newInstances.isNotEmpty()) newPages[pageId] = JsonObject(newInstances)
        }
        if (!any) return null
        return JsonObject(patches + ("pages" to JsonObject(newPages)))
    }

    companion object {
        /** The issue's depth: 100 actions, oldest evicted. */
        const val MAX_HISTORY = 100

        private const val SCRATCH_KIND = "gyatt-session-draft"
        private const val SCRATCH_VERSION = 2
        private const val SCRATCH_VERSION_LEGACY = 1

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
            val version = (root["format_version"] as? JsonPrimitive)?.intOrNull
            if (version != SCRATCH_VERSION && version != SCRATCH_VERSION_LEGACY) return null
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
            val serial = (root["serial"] as? JsonPrimitive)?.longOrNull ?: 0L
            val actions = (root["actions"] as? JsonPrimitive)?.intOrNull ?: 0
            if (version == SCRATCH_VERSION_LEGACY) {
                return Restored(
                    dash = dash,
                    gauges = gauges,
                    removed = removed,
                    serial = serial,
                    actions = actions,
                )
            }

            val layoutOrientation = OrientationLayouts.normalizeOrientation(
                (root["layout_orientation"] as? JsonPrimitive)?.contentOrNull,
            ) ?: return null
            val rawDocAspect = root["document_frame_aspect"]
            val docFrameAspect = when (rawDocAspect) {
                null, is JsonNull -> null
                else -> {
                    val raw = (rawDocAspect as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
                        ?: return null
                    OrientationLayouts.usableAspect(raw) ?: return null
                }
            }
            val alternate = when (val rawAlternate = root["alternate"]) {
                null, is JsonNull -> null
                is JsonObject -> {
                    val orientation = OrientationLayouts.normalizeOrientation(
                        (rawAlternate["orientation"] as? JsonPrimitive)?.contentOrNull,
                    ) ?: return null
                    val pages = rawAlternate["pages"] as? JsonObject ?: return null
                    val rawAspect = rawAlternate["frame_aspect"]
                    val aspect = when (rawAspect) {
                        null, is JsonNull -> null
                        else -> {
                            val raw = (rawAspect as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
                                ?: return null
                            OrientationLayouts.usableAspect(raw) ?: return null
                        }
                    }
                    OrientationLayouts.AlternateLayout(
                        orientation = orientation,
                        pages = pages,
                        frameAspect = aspect,
                    )
                }
                else -> return null
            }
            return Restored(
                dash = dash,
                gauges = gauges,
                removed = removed,
                serial = serial,
                actions = actions,
                layout = RestoredLayout(
                    layoutOrientation = layoutOrientation,
                    edits = LayoutEdits(
                        altPages = alternate?.pages,
                        altOverride = alternate?.frameAspect,
                        docOverride = docFrameAspect,
                    ),
                ),
            )
        }
    }
}
