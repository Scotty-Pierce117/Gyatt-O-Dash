package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.io.TempDir

/**
 * The analog editor's store and transient-draft write seams (issue #201):
 * validated per-control edits land as one buffered undoable action, a refused
 * edit writes nothing, and section resets clear only the section's keys.
 */
class AnalogStoreEditTest {

    @TempDir
    lateinit var tmp: File

    @org.junit.jupiter.api.AfterEach
    fun drainScratchWrites() {
        EditSession.awaitScratchIdle()
    }

    private val id = "format-fixture"
    private val tach = "fixture-tach"

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")

    private fun newStore(): DocumentStore {
        val store = DocumentStore(tmp.resolve("library"))
        val fixture = Bundle.parse(fixtureFile().readText())
        store.thaw(fixture, fixtureFile().readBytes(), patchesJson = null)
        return store
    }

    private fun written(outcome: GaugeEdits.Outcome): String {
        assertTrue(outcome is GaugeEdits.Outcome.Written, "expected a write, got $outcome")
        return (outcome as GaugeEdits.Outcome.Written).text
    }

    private fun refused(outcome: GaugeEdits.Outcome): String {
        assertTrue(outcome is GaugeEdits.Outcome.Refused, "expected a refusal, got $outcome")
        return (outcome as GaugeEdits.Outcome.Refused).message
    }

    @Test
    fun `a validated analog store edit writes once and undo restores the document`() {
        val store = newStore()
        store.openSession(id)
        val dial = AnalogEdits.Dial(shape = "partial", faceDeg = 240.0)
        written(
            store.setGaugeAnalog(
                id,
                tach,
                problem = { AnalogEdits.dialProblem(dial) },
                edit = { AnalogEdits.withDial(it, dial) },
            ),
        )
        assertEquals(dial, store.gaugeFacts(id, tach)!!.analog.dial)
        assertTrue(store.sessionState(id)!!.canUndo)
        store.undoSession(id)
        assertEquals(AnalogEdits.Dial(), store.gaugeFacts(id, tach)!!.analog.dial)
        assertFalse(store.sessionState(id)!!.dirty)
    }

    @Test
    fun `a refused analog store edit writes nothing and leaves no undo step`() {
        val store = newStore()
        store.openSession(id)
        val before = store.gaugeDocument(id, tach)!!.toString()
        val message = refused(
            store.setGaugeAnalog(
                id,
                tach,
                problem = { AnalogEdits.dialProblem(AnalogEdits.Dial(shape = "hexagon")) },
                edit = { AnalogEdits.withDial(it, AnalogEdits.Dial(shape = "hexagon")) },
            ),
        )
        assertTrue(message.contains("style.dial.shape"))
        assertEquals(before, store.gaugeDocument(id, tach)!!.toString())
        assertFalse(store.sessionState(id)!!.canUndo)
        assertFalse(store.sessionState(id)!!.dirty)
    }

    @Test
    fun `a section reset through the store is one undoable action`() {
        val store = newStore()
        val initial = store.gaugeDocument(id, tach)!!
        written(
            store.setGaugeAnalog(
                id,
                tach,
                problem = { AnalogEdits.dialProblem(AnalogEdits.Dial(shape = "partial")) },
                edit = { AnalogEdits.withDial(it, AnalogEdits.Dial(shape = "partial")) },
            ),
        )
        store.openSession(id)
        val beforeReset = store.gaugeDocument(id, tach)!!
        written(
            store.setGaugeAnalog(
                id,
                tach,
                problem = { null },
                edit = { AnalogEdits.resetGeometry(it) },
            ),
        )
        assertNull(AnalogEdits.facts(store.gaugeDocument(id, tach)!!).dial.shape)
        store.undoSession(id)
        assertEquals(beforeReset.toString(), store.gaugeDocument(id, tach)!!.toString())
        // The earlier dial write was a committed write, so the reset is its own
        // single buffered action, not merged with the initial baseline.
        assertTrue(initial.isNotEmpty())
    }

    @Test
    fun `transient palette draft applies a validated analog edit and refuses an invalid one`() {
        val base = GaugeFiles.starter("tach")!!
        val draft = PaletteDraft.of(base)
        val dial = AnalogEdits.Dial(shape = "square", startDeg = 90.0)
        val edited = draft.withAnalogEdit(
            problem = { AnalogEdits.dialProblem(dial) },
            edit = { AnalogEdits.withDial(it, dial) },
        ) as PaletteDraft.Result.Edited
        assertEquals(dial, AnalogEdits.facts(edited.draft.document).dial)
        assertFalse(edited.draft.document.toString() == base.toString())

        val bad = AnalogEdits.Dial(faceDeg = 10.0)
        val refused = draft.withAnalogEdit(
            problem = { AnalogEdits.dialProblem(bad) },
            edit = { AnalogEdits.withDial(it, bad) },
        ) as PaletteDraft.Result.Refused
        assertTrue(refused.message.contains("style.dial.face_deg"))
        assertEquals(base.toString(), draft.document.toString())
    }

    @Test
    fun `transient palette draft analog edit forks a factory origin id`() {
        val starter = GaugeFiles.starter("tach")!!
        val factoryId = GaugeLibrary.FACTORY_ID_PREFIX + "tach"
        val factoryDoc = JsonObject(starter + ("id" to JsonPrimitive(factoryId)))
        val draft = PaletteDraft.of(factoryDoc)
        val edited = draft.withAnalogEdit(
            problem = { AnalogEdits.dialProblem(AnalogEdits.Dial(shape = "partial")) },
            edit = { AnalogEdits.withDial(it, AnalogEdits.Dial(shape = "partial")) },
        ) as PaletteDraft.Result.Edited
        val newId = GaugeFiles.id(edited.draft.document)
        assertTrue(newId != null && !newId.startsWith(GaugeLibrary.FACTORY_ID_PREFIX))
        assertEquals("partial", AnalogEdits.facts(edited.draft.document).dial.shape)
    }
}
