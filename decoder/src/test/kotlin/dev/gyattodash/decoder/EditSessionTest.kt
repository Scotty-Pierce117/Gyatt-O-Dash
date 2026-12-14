package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

/**
 * The buffered edit session (issue #62, decision #36): edits land in a buffer
 * the host renders, Save is the only path to a document, Discard leaves the
 * files byte-unchanged, the scratch draft survives a process death, and
 * undo/redo is one action per step, 100 deep, over the buffer.
 *
 * These are store-level tests on purpose: the acceptance matrix is the pure
 * JVM contract, not the Compose wiring.
 */
class EditSessionTest {

    @TempDir
    lateinit var tmp: File

    private val id = "format-fixture"

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")

    private fun newStore(name: String = "library"): DocumentStore =
        DocumentStore(File(tmp, name))

    private fun thawed(name: String = "library"): DocumentStore {
        val store = newStore(name)
        val bundle = Bundle.parse(fixtureFile().readText())
        store.thaw(bundle, fixtureFile().readBytes(), patchesJson = null)
        return store
    }

    private fun dashObject(store: DocumentStore, id: String = this.id): JsonObject =
        Json.parseToJsonElement(store.dashJson(id)!!).jsonObject

    private fun layoutX(store: DocumentStore, gaugeRef: String = "fixture-tach"): Double =
        DocumentStore.instanceOf(dashObject(store), "page-main", gaugeRef)!!
            .let { it["layout"]!!.jsonObject["x"]!!.jsonPrimitive.doubleOrNull!! }

    private fun patch(x: Double): String {
        val instance = JsonObject(
            mapOf(
                "layout" to JsonObject(
                    mapOf(
                        "x" to JsonPrimitive(x),
                        "y" to JsonPrimitive(0.1),
                        "w" to JsonPrimitive(0.2),
                        "h" to JsonPrimitive(0.2),
                    ),
                ),
            ),
        )
        return JsonObject(
            mapOf(
                "pages" to JsonObject(
                    mapOf("page-main" to JsonObject(mapOf("fixture-tach" to instance))),
                ),
            ),
        ).toString()
    }

    /** Every document file's bytes, for "untouched" assertions. */
    private fun documentBytes(store: DocumentStore, id: String = this.id): Map<String, ByteArray> {
        val files = ArrayList<File>()
        files += store.dashFile(id)
        store.gaugeDir(id).listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.forEach { files += it }
        return files.associate { it.name to it.readBytes() }
    }

    private fun bufferGauges(store: DocumentStore, id: String = this.id): Map<String, String> {
        val dir = store.gaugeDir(id)
        return dir.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            .orEmpty()
            .mapNotNull { file ->
                val gaugeId = file.name.removeSuffix(".json")
                val doc = store.gaugeDocument(id, gaugeId) ?: return@mapNotNull null
                gaugeId to doc.toString()
            }
            .toMap()
    }

    private fun bufferState(store: DocumentStore, id: String = this.id): Pair<String, Map<String, String>> =
        store.dashJson(id)!! to bufferGauges(store, id)

    private fun writeAction(store: DocumentStore, x: Double) {
        store.patchDash(id, patch(x))
    }

    // -- open / edit / save -----------------------------------------------------

    @Test
    fun `open buffers edits and leaves every document byte-unchanged`() {
        val store = thawed()
        val before = documentBytes(store)

        val opened = store.openSession(id)!!
        assertFalse(opened.dirty)
        assertFalse(opened.canUndo)
        assertFalse(store.sessionDraftFile(id).exists())
        assertEquals(Json.parseToJsonElement(store.dashFile(id).readText()), Json.parseToJsonElement(opened.dashJson))

        store.patchDash(id, patch(0.42))
        store.setGaugeRange(id, "fixture-tach", 10.0, 90.0)

        assertTrue(store.sessionState(id)!!.dirty)
        assertTrue(store.sessionState(id)!!.canUndo)
        // The buffer the host renders has the edits …
        assertEquals(0.42, layoutX(store), 1e-9)
        assertEquals(10.0, store.gaugeFacts(id, "fixture-tach")!!.min)
        // … and not one committed document moved.
        for ((name, bytes) in before) {
            val file = if (name == "dash.json") store.dashFile(id) else store.gaugeFile(id, name.removeSuffix(".json"))
            assertTrue(file.readBytes().contentEquals(bytes), "$name was touched before Save")
        }
        assertTrue(store.sessionDraftFile(id).isFile, "the recovery draft mirrors the buffer")
    }

    @Test
    fun `save commits the buffer and clears dirty`() {
        val store = thawed()
        store.openSession(id)
        store.patchDash(id, patch(0.42))
        store.setGaugeRange(id, "fixture-tach", 10.0, 90.0)

        assertTrue(store.saveSession(id))

        val state = store.sessionState(id)!!
        assertFalse(state.dirty)
        assertFalse(store.sessionDraftFile(id).exists(), "Save consumes the draft")
        // The documents carry the edit now, not a patch layer.
        val disk = Json.parseToJsonElement(store.dashFile(id).readText()).jsonObject
        assertEquals(0.42, DocumentStore.instanceOf(disk, "page-main", "fixture-tach")!!
            ["layout"]!!.jsonObject["x"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(10.0, store.gaugeFacts(id, "fixture-tach")!!.min)
    }

    @Test
    fun `save writes only the documents that changed`() {
        val store = thawed()
        val sentinel = 1_000_000_000_000L
        val gaugeFiles = store.gaugeDir(id).listFiles { file -> file.isFile }!!.toList()
        val dashFile = store.dashFile(id)
        (gaugeFiles + dashFile).forEach { it.setLastModified(sentinel) }

        store.openSession(id)
        store.setGaugeUnits(id, "fixture-tach", "kN")
        store.saveSession(id)

        assertTrue(sentinel == dashFile.lastModified(), "untouched: a gauge-only Save must not rewrite the dash")
        val tach = store.gaugeFile(id, "fixture-tach")
        assertTrue(sentinel != tach.lastModified(), "the edited gauge was written")
        for (file in gaugeFiles.filter { it.name != "fixture-tach.json" }) {
            assertTrue(sentinel == file.lastModified(), "${file.name} was not touched")
        }
    }

    @Test
    fun `a dash-only save does not rewrite any gauge document`() {
        val store = thawed()
        val sentinel = 1_000_000_000_000L
        val gaugeFiles = store.gaugeDir(id).listFiles { file -> file.isFile }!!.toList()
        gaugeFiles.forEach { it.setLastModified(sentinel) }

        store.openSession(id)
        store.patchDash(id, patch(0.42))
        store.saveSession(id)

        for (file in gaugeFiles) {
            assertTrue(sentinel == file.lastModified(), "${file.name} was not touched")
        }
        assertTrue(store.dashFile(id).lastModified() != sentinel)
    }

    @Test
    fun `saving after an undo writes only what is still changed`() {
        val store = thawed()
        val sentinel = 1_000_000_000_000L
        val tach = store.gaugeFile(id, "fixture-tach")
        tach.setLastModified(sentinel)

        store.openSession(id)
        store.setGaugeUnits(id, "fixture-tach", "kN")
        store.undoSession(id)
        assertFalse(store.sessionState(id)!!.dirty)

        assertTrue(store.saveSession(id))
        assertTrue(sentinel == tach.lastModified(), "an undone edit is not written")
    }

    @Test
    fun `discard drops the buffer and leaves the documents byte-unchanged`() {
        val store = thawed()
        val before = documentBytes(store)
        store.openSession(id)
        store.patchDash(id, patch(0.42))
        store.setGaugeRange(id, "fixture-tach", 10.0, 90.0)
        val committedDash = store.dashFile(id).readText()
        val committedGauge = store.gaugeFile(id, "fixture-tach").readText()

        store.discardSession(id)

        assertNull(store.sessionState(id))
        assertFalse(store.sessionDraftFile(id).exists())
        assertEquals(committedDash, store.dashFile(id).readText())
        assertEquals(committedGauge, store.gaugeFile(id, "fixture-tach").readText())
        for ((name, bytes) in before) {
            val file = if (name == "dash.json") store.dashFile(id) else store.gaugeFile(id, name.removeSuffix(".json"))
            assertTrue(file.readBytes().contentEquals(bytes), "$name changed on Discard")
        }
        assertEquals(Json.parseToJsonElement(committedDash), Json.parseToJsonElement(store.dashJson(id)!!))
    }

    // -- the warning's three outcomes ------------------------------------------

    @Test
    fun `the exit warning's three outcomes are save discard and stay`() {
        val store = thawed()
        val committed = store.dashJson(id)
        store.openSession(id)
        store.patchDash(id, patch(0.42))
        assertTrue(store.sessionState(id)!!.dirty)

        // Stay: no store call at all; the buffer and its draft still stand.
        val stayed = store.sessionState(id)!!
        assertTrue(stayed.dirty)
        assertEquals(0.42, layoutX(store), 1e-9)
        assertTrue(store.sessionDraftFile(id).isFile)

        // Save: the documents take the buffer.
        assertTrue(store.saveSession(id))
        assertFalse(store.sessionState(id)!!.dirty)
        assertEquals(0.42, layoutX(store), 1e-9)
        assertNotEquals(committed, store.dashJson(id))

        // Discard: a second dirty buffer is dropped; the saved documents stand.
        store.patchDash(id, patch(0.71))
        store.discardSession(id)
        assertEquals(0.42, layoutX(store), 1e-9)
        assertNull(store.sessionState(id))
    }

    // -- the scratch snapshot ---------------------------------------------------

    @Test
    fun `the scratch survives a simulated process death and restores silently with a note`() {
        val store = thawed()
        store.openSession(id)
        store.patchDash(id, patch(0.42))
        store.setGaugeRange(id, "fixture-tach", 10.0, 90.0)
        val bufferedDash = store.dashJson(id)
        val bufferedGauge = store.gaugeDocument(id, "fixture-tach").toString()
        val diskBefore = store.dashFile(id).readText()
        assertTrue(store.sessionDraftFile(id).isFile)

        // Process death: a fresh store over the same library, no memory shared.
        val restarted = DocumentStore(store.dashFile(id).parentFile!!.parentFile!!)
        val restored = restarted.openSession(id)!!

        assertTrue(restored.restored)
        assertTrue(restored.note!!.contains("restored"), restored.note!!)
        assertEquals(bufferedDash, restored.dashJson)
        assertEquals(bufferedGauge, restarted.gaugeDocument(id, "fixture-tach").toString())
        assertEquals(diskBefore, restarted.dashFile(id).readText(), "the draft never overwrote the document")
        assertTrue(restored.dirty)

        assertTrue(restarted.saveSession(id))
        assertEquals(bufferedDash, restarted.dashJson(id))
        assertFalse(restarted.sessionDraftFile(id).exists())
    }

    @Test
    fun `the scratch mirrors the buffer after every completed action`() {
        val store = thawed()
        store.openSession(id)
        assertFalse(store.sessionDraftFile(id).exists(), "opening writes no draft")

        store.patchDash(id, patch(0.11))
        val first = scratchJson(store)
        assertEquals(1, first["actions"]!!.jsonPrimitive.content.toInt())
        assertEquals(Json.parseToJsonElement(store.dashJson(id)!!), first["dash"])

        store.patchDash(id, patch(0.22))
        val second = scratchJson(store)
        assertEquals(2, second["actions"]!!.jsonPrimitive.content.toInt())
        assertEquals(Json.parseToJsonElement(store.dashJson(id)!!), second["dash"])
        assertTrue(
            second["serial"]!!.jsonPrimitive.content.toLong() >
                first["serial"]!!.jsonPrimitive.content.toLong(),
        )

        // Undo is a buffer change too: the draft follows it.
        store.undoSession(id)
        val undone = scratchJson(store)
        assertEquals(1, undone["actions"]!!.jsonPrimitive.content.toInt())
        assertEquals(Json.parseToJsonElement(store.dashJson(id)!!), undone["dash"])
    }

    @Test
    fun `a torn scratch is ignored and never becomes a document`() {
        val store = thawed()
        val committed = store.dashFile(id).readText()
        store.sessionDraftFile(id).writeText("{ not a draft")

        val state = store.openSession(id)!!

        assertFalse(state.restored)
        assertFalse(state.dirty)
        assertTrue(state.note!!.contains("could not be read"), state.note!!)
        assertEquals(Json.parseToJsonElement(committed), Json.parseToJsonElement(store.dashJson(id)!!))
        assertTrue(store.sessionDraftFile(id).isFile, "the unreadable draft is left for inspection")
    }

    @Test
    fun `a torn gauge refuses to open the edit session`() {
        val store = thawed()
        store.gaugeFile(id, "fixture-tach").writeText("""{"id":"fixture-tach",""")
        assertFailsWith<DocumentException> { store.openSession(id) }
    }

    // -- history ----------------------------------------------------------------

    @Test
    fun `history is one action per step and only 100 deep`() {
        val store = thawed()
        store.openSession(id)
        for (i in 1..101) writeAction(store, i / 200.0)
        assertEquals(101 / 200.0, layoutX(store), 1e-9)
        val deepest = store.sessionState(id)!!

        var undos = 0
        while (store.undoSession(id) != null) undos++
        assertTrue(undos == 100, "the ring buffer keeps the last 100 actions")
        // The oldest step (from the authored layout to the first edit) was
        // evicted: undo bottoms out at the state after action one.
        assertEquals(1 / 200.0, layoutX(store), 1e-9)
        assertFalse(store.sessionState(id)!!.canUndo)

        var redos = 0
        while (store.redoSession(id) != null) redos++
        assertEquals(100, redos)
        assertEquals(101 / 200.0, layoutX(store), 1e-9)
        assertFalse(store.sessionState(id)!!.canRedo)
        assertTrue(deepest.canUndo)
    }

    @Test
    fun `a new action clears the redo stack`() {
        val store = thawed()
        store.openSession(id)
        writeAction(store, 0.21)
        writeAction(store, 0.22)
        store.undoSession(id)
        assertTrue(store.sessionState(id)!!.canRedo)

        writeAction(store, 0.23)

        assertFalse(store.sessionState(id)!!.canRedo)
        assertTrue(store.sessionState(id)!!.canUndo)
        assertEquals(0.23, layoutX(store), 1e-9)
    }

    @Test
    fun `a preview is not an action, does not dirty the buffer and writes no draft`() {
        val store = thawed()
        store.openSession(id)
        val preview = store.patchedDashJson(id, patch(0.42))

        assertNotNull(preview)
        assertEquals(0.42, Json.parseToJsonElement(preview).jsonObject
            .let { DocumentStore.instanceOf(it, "page-main", "fixture-tach")!! }
            ["layout"]!!.jsonObject["x"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertFalse(store.sessionState(id)!!.dirty)
        assertFalse(store.sessionState(id)!!.canUndo)
        assertFalse(store.sessionDraftFile(id).exists())
    }

    @Test
    fun `undo and redo restore the exact document set`() {
        val store = thawed()
        store.openSession(id)
        val initial = bufferState(store)
        writeAction(store, 0.42)
        val edited = bufferState(store)

        store.undoSession(id)
        assertEquals(initial, bufferState(store))
        store.redoSession(id)
        assertEquals(edited, bufferState(store))
    }

    // -- every action class is one undo step ------------------------------------

    @Test
    fun `undo covers every action class`() {
        assertUndoable("layout") { store, id -> store.patchDash(id, patch(0.42)) }
        assertUndoable("rename") { store, id -> store.rename(id, "Highway Dash") }
        assertUndoable("align") { store, id ->
            store.patchDash(
                id,
                JsonObject(
                    mapOf(
                        "pages" to JsonObject(
                            mapOf(
                                "page-main" to JsonObject(
                                    mapOf(
                                        "fixture-tach" to JsonObject(
                                            mapOf(
                                                "layout" to JsonObject(
                                                    mapOf("x" to JsonPrimitive(0.0), "y" to JsonPrimitive(0.0)),
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ).toString(),
            )
        }
        assertUndoable("gauge range") { store, id ->
            store.setGaugeRange(id, "fixture-tach", 10.0, 90.0)
        }
        assertUndoable("gauge units") { store, id ->
            store.setGaugeUnits(id, "fixture-tach", "kN")
        }
        assertUndoable("gauge typography") { store, id ->
            store.setGaugeTypography(
                id,
                "fixture-trim",
                GaugeEdits.Typography(family = "Broken Mono", size = 0.07, digits = 1),
            )
        }
        assertUndoable("gauge thresholds") { store, id ->
            store.setGaugeThresholds(
                id,
                "fixture-tach",
                Thresholds.Values(lowCrit = 1.0, lowWarn = 2.0, warn = 3.0, crit = 4.0),
                0.5,
                120.0,
            )
        }
        assertUndoable("gauge state colour") { store, id ->
            store.setGaugeStateColour(id, "fixture-tach", "warn", "#ff8800")
        }
        assertUndoable("background colour") { store, id ->
            store.setPageBackground(id, "page-main", "#112233", null)
        }
        assertUndoable(
            "group create",
            prepare = { _, _ -> },
        ) { store, id ->
            createdGroup(store, id)
        }
        assertUndoable(
            "group join",
            prepare = { store, id -> createdGroup(store, id) },
        ) { store, id ->
            store.joinGroup(id, "page-main", "fixture-boost", "coolant-loop")
        }
        assertUndoable(
            "group leave",
            prepare = { store, id ->
                createdGroup(store, id)
                store.joinGroup(id, "page-main", "fixture-boost", "coolant-loop")
            },
        ) { store, id ->
            store.leaveGroup(id, "page-main", "fixture-boost")
        }
        assertUndoable(
            "group thresholds",
            prepare = { store, id -> createdGroup(store, id) },
        ) { store, id ->
            store.setGroupThresholds(
                id,
                "coolant-loop",
                Thresholds.Values(warn = 75.0, crit = 115.0),
                mapOf("warn" to 0.5),
                250.0,
            )
        }
        assertUndoable(
            "member state colour",
            prepare = { store, id -> createdGroup(store, id) },
        ) { store, id ->
            store.setMemberStateColour(id, "page-main", "fixture-tach", "crit", "#cc0000")
        }
        assertUndoable(
            "reset this placement",
            prepare = { store, id -> store.patchDash(id, patch(0.42)) },
            // The reset puts the buffer back on the committed document (the
            // patch was never saved), so it is an action but not a diff.
            expectDirty = false,
        ) { store, id ->
            store.resetInstance(id, "page-main", "fixture-tach")
        }
        assertUndoable(
            "reset all",
            prepare = { store, id ->
                store.patchDash(id, patch(0.42))
                store.setGaugeUnits(id, "fixture-tach", "kN")
            },
            expectDirty = false,
        ) { store, id ->
            store.resetToBaseline(id)
        }
    }

    private fun createdGroup(store: DocumentStore, id: String): GroupEdits.Outcome =
        store.createGroup(
            id,
            "page-main",
            "fixture-tach",
            "Coolant Loop",
            "coolant",
            Thresholds.Values(warn = 90.0, crit = 110.0),
            emptyMap(),
            200.0,
        )

    /**
     * One action in, exactly one undo step out: the buffer returns to the
     * pre-action state and redo returns it to the post-action state. Neither
     * undo nor redo may touch a committed document.
     */
    private fun assertUndoable(
        name: String,
        prepare: (DocumentStore, String) -> Unit = { _, _ -> },
        expectDirty: Boolean = true,
        mutate: (DocumentStore, String) -> Unit,
    ) {
        val store = thawed("undo-${name.replace(' ', '-')}")
        store.openSession(id)
        prepare(store, id)
        val before = bufferState(store)
        val bytesBefore = documentBytes(store)
        val depthBefore = if (store.sessionDraftFile(id).isFile) undoDepth(store) else 0

        mutate(store, id)
        val after = bufferState(store)

        assertNotEquals(before, after, "$name did not change the buffer")
        assertEquals(expectDirty, store.sessionState(id)!!.dirty, "$name dirtiness")
        assertTrue(store.sessionState(id)!!.canUndo, "$name was not recorded as an action")
        assertEquals(depthBefore + 1, undoDepth(store), "$name must be one step")

        store.undoSession(id)
        assertEquals(before, bufferState(store), "$name's undo did not restore the buffer")
        store.redoSession(id)
        assertEquals(after, bufferState(store), "$name's redo did not reapply the action")

        for ((fileName, bytes) in bytesBefore) {
            val file = if (fileName == "dash.json") {
                store.dashFile(id)
            } else {
                store.gaugeFile(id, fileName.removeSuffix(".json"))
            }
            assertTrue(file.readBytes().contentEquals(bytes), "$name touched $fileName before Save")
        }
    }

    /** Walks the session's undo trail without changing it. */
    private fun undoDepth(store: DocumentStore, entry: String = id): Int {
        val scratch = scratchJson(store, entry)
        return scratch["actions"]!!.jsonPrimitive.content.toInt()
    }

    // -- resets and tombstones ---------------------------------------------------

    @Test
    fun `reset all is undoable in the buffer and its delete lands only on Save`() {
        val store = thawed()
        // A phone-added gauge the Baseline does not carry.
        store.gaugeFile(id, "phone-added")
            .writeText("""{"id":"phone-added","name":"Mine","data":{"channel":"fuelTankLevel"}}""")
        store.openSession(id)
        store.patchDash(id, patch(0.42))
        store.setGaugeUnits(id, "fixture-tach", "kN")
        val edited = bufferState(store)

        assertTrue(store.resetToBaseline(id))

        val resetDash = dashObject(store)
        assertEquals(
            Json.parseToJsonElement(store.baselineDash(id)!!.toString()),
            resetDash,
        )
        assertNull(store.gaugeDocument(id, "phone-added"), "the reset drops the orphan from the buffer")
        assertTrue(store.gaugeFile(id, "phone-added").isFile, "nothing is deleted before Save")
        assertTrue(store.sessionState(id)!!.dirty)

        // The reset is an ordinary action: undo brings the edited set back.
        assertTrue(store.undoSession(id) != null)
        assertEquals(edited, bufferState(store))
        assertTrue(store.gaugeDocument(id, "phone-added") != null)

        // Redo, then Save: the whole reset lands, including the tombstone.
        assertTrue(store.redoSession(id) != null)
        assertTrue(store.saveSession(id))
        assertFalse(store.gaugeFile(id, "phone-added").isFile)
        assertEquals(
            Json.parseToJsonElement(store.baselineDash(id)!!.toString()),
            Json.parseToJsonElement(store.dashFile(id).readText()).jsonObject,
        )
        assertFalse(store.sessionState(id)!!.dirty)

        // Undo after Save re-dirties the buffer and the next Save restores the
        // deleted gauge document rather than losing the action.
        assertTrue(store.undoSession(id) != null)
        assertTrue(store.sessionState(id)!!.dirty)
        assertNotNull(store.gaugeDocument(id, "phone-added"))
        assertTrue(store.saveSession(id))
        assertTrue(store.gaugeFile(id, "phone-added").isFile)
    }

    @Test
    fun `reset this placement restores only that item in the buffer`() {
        val store = thawed()
        store.openSession(id)
        store.patchDash(
            id,
            JsonObject(
                mapOf(
                    "pages" to JsonObject(
                        mapOf(
                            "page-main" to JsonObject(
                                mapOf(
                                    "fixture-tach" to JsonObject(
                                        mapOf(
                                            "layout" to JsonObject(
                                                mapOf(
                                                    "x" to JsonPrimitive(0.11),
                                                    "y" to JsonPrimitive(0.12),
                                                    "w" to JsonPrimitive(0.33),
                                                    "h" to JsonPrimitive(0.44),
                                                ),
                                            ),
                                            "channel" to JsonPrimitive("fuelTankLevel"),
                                        ),
                                    ),
                                    "fixture-boost" to JsonObject(
                                        mapOf("channel" to JsonPrimitive("fuelTankLevel")),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ).toString(),
        )
        val beforeReset = bufferState(store)

        store.resetInstance(id, "page-main", "fixture-tach")

        val baselineItem = DocumentStore.instanceOf(
            Json.parseToJsonElement(store.baselineDash(id)!!.toString()).jsonObject,
            "page-main",
            "fixture-tach",
        )
        assertEquals(
            baselineItem,
            DocumentStore.instanceOf(dashObject(store), "page-main", "fixture-tach"),
        )
        // The other instance's edit survives a one-instance reset.
        assertEquals(
            "fuelTankLevel",
            DocumentStore.instanceOf(dashObject(store), "page-main", "fixture-boost")!!
                ["channel_override"]!!.jsonPrimitive.content,
        )
        store.undoSession(id)
        assertEquals(beforeReset, bufferState(store))
    }

    // -- one Apply is one action -------------------------------------------------

    @Test
    fun `a gauge editor Apply is one action however many fields it writes`() {
        val store = thawed()
        store.openSession(id)
        val before = bufferState(store)

        store.batchSession(id) {
            store.setGaugeRange(id, "fixture-tach", 10.0, 90.0)
            store.setGaugeUnits(id, "fixture-tach", "kN")
        }

        assertEquals(1, undoDepth(store))
        store.undoSession(id)
        assertEquals(before, bufferState(store))
        store.redoSession(id)
        assertEquals(10.0, store.gaugeFacts(id, "fixture-tach")!!.min)
        assertEquals("kN", store.gaugeFacts(id, "fixture-tach")!!.units)
    }

    @Test
    fun `label and pictogram writes land in the buffered session and Save commits them`() {
        val entry = "label-pictogram"
        val labelId = "01J8DASHCAP100000000000001"
        val pictogramId = "01J8DASHPCT100000000000001"
        val fixture = File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("label-pictogram.gdash")
        val store = newStore("label-pictogram-library")
        val bundle = Bundle.parse(fixture.readText())
        store.thaw(bundle, fixture.readBytes(), patchesJson = null)

        val beforeLabel = store.gaugeFile(entry, labelId).readText()
        val beforePictogram = store.gaugeFile(entry, pictogramId).readText()
        store.openSession(entry)

        writtenOutcome(
            store.setGaugeLabelTypography(
                entry,
                labelId,
                GaugeEdits.LabelTypography(text = "Oil Temp °F", size = 0.5, align = "left"),
            ),
        )
        val art = (Backgrounds.prepare(
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><rect width=\"8\" height=\"8\"/></svg>"
                .toByteArray(Charsets.UTF_8),
        ) as Backgrounds.Check.Accepted).image
        writtenOutcome(store.setGaugePictogramImage(entry, pictogramId, "normal", art))

        // The buffer is the source of truth while editing; no document moved.
        assertEquals("Oil Temp °F", store.gaugeFacts(entry, labelId)?.label?.text)
        assertEquals(0.5, store.gaugeFacts(entry, labelId)?.label?.size)
        assertEquals(art.id, store.gaugeFacts(entry, pictogramId)?.pictogramImages?.get("normal"))
        assertEquals(beforeLabel, store.gaugeFile(entry, labelId).readText())
        assertEquals(beforePictogram, store.gaugeFile(entry, pictogramId).readText())
        assertTrue(store.sessionState(entry)!!.dirty)
        assertEquals(2, undoDepth(store, entry))

        // Undo walks each write as its own action.
        store.undoSession(entry)
        assertEquals("pict-normal", store.gaugeFacts(entry, pictogramId)?.pictogramImages?.get("normal"))
        assertEquals("Oil Temp °F", store.gaugeFacts(entry, labelId)?.label?.text)
        store.redoSession(entry)

        assertTrue(store.saveSession(entry))
        assertFalse(store.sessionState(entry)!!.dirty)
        assertTrue(store.gaugeFile(entry, labelId).readText() != beforeLabel)
        assertTrue(store.gaugeFile(entry, pictogramId).readText() != beforePictogram)
        // Committed documents are the buffer's facts.
        val reopened = DocumentStore(File(tmp, "label-pictogram-reopened"))
        reopened.thaw(Bundle.parse(store.exportText(entry, "test")), store.exportText(entry, "test").toByteArray(), null)
        assertEquals("Oil Temp °F", reopened.gaugeFacts(entry, labelId)?.label?.text)
        assertEquals(art.id, reopened.gaugeFacts(entry, pictogramId)?.pictogramImages?.get("normal"))
    }

    private fun writtenOutcome(outcome: GaugeEdits.Outcome): GaugeEdits.Outcome.Written {
        assertTrue(outcome is GaugeEdits.Outcome.Written, "expected a write, got $outcome")
        return outcome as GaugeEdits.Outcome.Written
    }

    // -- helpers ----------------------------------------------------------------

    private fun scratchJson(store: DocumentStore, entry: String = id): JsonObject =
        Json.parseToJsonElement(store.sessionDraftFile(entry).readText()).jsonObject
}
