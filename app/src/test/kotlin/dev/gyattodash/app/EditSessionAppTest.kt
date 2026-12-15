package dev.gyattodash.app

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The app-facing half of the buffered edit session (issue #62): [LibraryStore]
 * delegates open/save/discard/undo to the document store, and a recreated
 * store (the real shape of an activity recreate, where `MainActivity` builds a
 * new `LibraryStore`) restores the recovery draft the old one left.
 */
class EditSessionAppTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var library: File

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun newStore(): LibraryStore {
        library = tmp.newFolder("library")
        return LibraryStore(library)
    }

    private fun edit(store: LibraryStore, id: String, channel: String): String? =
        store.patchDash(
            id,
            JsonObject(
                mapOf(
                    "pages" to JsonObject(
                        mapOf(
                            "page-main" to JsonObject(
                                mapOf(
                                    "fixture-tach" to JsonObject(
                                        mapOf("channel" to JsonPrimitive(channel)),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ).toString(),
        )

    private fun channelOf(store: LibraryStore, id: String): String? =
        Json.parseToJsonElement(store.dashJson(id)!!).jsonObject
            .let { dash ->
                (dash["pages"] as JsonArray)
                    .flatMap { (it as JsonObject)["items"] as JsonArray }
                    .map { it as JsonObject }
                    .first { it["gauge_ref"]!!.jsonPrimitive.content == "fixture-tach" }
            }["channel_override"]?.jsonPrimitive?.contentOrNull

    @Test
    fun `an edit session buffers then saves through the library store`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val diskDash = File(library, "${entry.id}/dash.json")
        val before = diskDash.readText()

        val opened = store.openEditSession(entry.id)!!
        assertFalse(opened.dirty)
        edit(store, entry.id, "sd_present")
        assertEquals("the document is untouched before Save", before, diskDash.readText())
        assertTrue(store.editSessionState(entry.id)!!.dirty)
        store.flushEditSessionScratch(entry.id)
        assertTrue(File(library, "${entry.id}/session-draft.json").isFile)

        assertTrue(store.saveEditSession(entry.id))

        assertEquals("sd_present", channelOf(store, entry.id))
        assertEquals("sd_present", channelOf(LibraryStore(library), entry.id))
        assertFalse(store.editSessionState(entry.id)!!.dirty)
        assertFalse(File(library, "${entry.id}/session-draft.json").isFile)
    }

    @Test
    fun `a recreated library restores the draft with a note and a discard leaves the files alone`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val committed = store.dashJson(entry.id)
        store.openEditSession(entry.id)
        edit(store, entry.id, "sd_present")
        val drafted = store.dashJson(entry.id)
        assertNotNull(drafted)
        store.flushEditSessionScratch(entry.id)

        // A recreate: a brand-new LibraryStore over the same directory, no
        // in-memory session carried over.
        val recreated = LibraryStore(library)
        val restored = recreated.openEditSession(entry.id)!!

        assertTrue(restored.restored)
        assertTrue("note names restoration", restored.note!!.contains("restored"))
        assertTrue(restored.dirty)
        assertEquals(drafted, restored.dashJson)
        assertEquals(
            "the draft never becomes the document",
            committed,
            File(library, "${entry.id}/dash.json").readText(),
        )

        recreated.discardEditSession(entry.id)

        assertNull(recreated.editSessionState(entry.id))
        assertEquals(committed, recreated.dashJson(entry.id))
        assertFalse(File(library, "${entry.id}/session-draft.json").isFile)
    }

    @Test
    fun `undo and redo walk the buffer through the library store`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.openEditSession(entry.id)
        val initial = store.dashJson(entry.id)
        edit(store, entry.id, "sd_present")

        assertNotNull(store.undoEditSession(entry.id))
        assertEquals(initial, store.dashJson(entry.id))
        assertNotNull(store.redoEditSession(entry.id))
        assertEquals("sd_present", channelOf(store, entry.id))
        store.flushEditSessionScratch(entry.id)
    }

    @Test
    fun `the exit guard reads dirty from the session state, not a screen mirror`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.openEditSession(entry.id)
        assertFalse(editSessionIsDirty(store, entry.id))

        edit(store, entry.id, "sd_present")
        assertTrue(editSessionIsDirty(store, entry.id))

        store.undoEditSession(entry.id)
        assertFalse(editSessionIsDirty(store, entry.id))

        store.redoEditSession(entry.id)
        store.discardEditSession(entry.id)
        assertFalse(editSessionIsDirty(store, entry.id))
    }

    @Test
    fun `discarding with a torn committed gauge falls back to the loaded bundle`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        val bundle = store.load(entry)!!
        store.openEditSession(entry.id)
        edit(store, entry.id, "sd_present")

        // The committed gauge document becomes unreadable on disk.
        val torn = File(library, "${entry.id}/gauges/fixture-tach.json")
        torn.writeText("""{"id":"fixture-tach",""")
        store.discardEditSession(entry.id)

        val (texts, problem) = discardGaugeTexts(
            store,
            entry.id,
            bundle.gaugesJson,
        )
        assertNotNull(problem, "the torn committed gauge must be reported")
        assertEquals("the host gets the loaded committed set, not nothing", bundle.gaugesJson, texts)
        assertTrue(texts.isNotEmpty())
    }
}
