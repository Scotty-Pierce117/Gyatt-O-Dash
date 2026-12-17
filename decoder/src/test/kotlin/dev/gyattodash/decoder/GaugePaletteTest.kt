package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.io.TempDir

/**
 * The gauge palette (issue #65, decision #35): the `.ltgauge`-shaped library,
 * its CRUD and import/export, Save to palette's identity rule, and the
 * add-through-the-buffered-session path — including the from-scratch dash that
 * could not get its first gauge before this issue.
 */
class GaugePaletteTest {

    @AfterEach
    fun drainScratchWrites() {
        // The session's recovery draft writes asynchronously (the 0.7.x review
        // fixes); without the drain a pending write races this test's @TempDir
        // cleanup — the exact race EditSessionTest drains the same way.
        EditSession.awaitScratchIdle()
    }

    @TempDir
    lateinit var tmp: File

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * A real desktop-authored gauge document, embedded trimmed: the
     * `groups-demo` fixture's standalone oil gauge (`packages/gauge-core`),
     * with no non-ASCII and no embedded assets. It is the shape and the field
     * order LibreTune writes.
     */
    private val DESKTOP_GAUGE = """
        {
          "schema_version": 2,
          "id": "01J8DASHGRPSTD100000000000",
          "name": "Oil Pressure",
          "data": {
            "channel": "oilPressure",
            "fallbacks": ["oilPress"],
            "units": "psi",
            "range": { "min": 0, "max": 120 },
            "warn": 90,
            "crit": 110,
            "digits": 0
          },
          "renderer": { "id": "h-bar" },
          "style": {
            "palette": { "warn": "#f59e0b", "crit": "#ef4444" }
          },
          "motion": { "preset": "responsive" }
        }
    """.trimIndent()

    /** A second real-shaped document: the label family's authored text. */
    private val DESKTOP_LABEL = """
        {
          "schema_version": 2,
          "id": "01J8DASHCAP100000000000001",
          "name": "Coolant Caption",
          "data": { "channel": "", "range": { "min": 0, "max": 1 } },
          "renderer": { "id": "label" },
          "style": { "label": { "text": "Coolant", "size": 0.55, "align": "center" } }
        }
    """.trimIndent()

    private fun document(text: String = DESKTOP_GAUGE): JsonObject =
        json.parseToJsonElement(text).jsonObject

    private fun newLibrary(name: String = "gauges"): GaugeLibrary =
        GaugeLibrary(File(tmp, name))

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")

    private fun thawedLibrary(): DocumentStore {
        val store = DocumentStore(File(tmp, "library"))
        store.thaw(
            Bundle.parse(fixtureFile().readText()),
            fixtureFile().readBytes(),
            patchesJson = null,
        )
        return store
    }

    private fun EntryId(outcome: GaugeLibrary.Outcome): GaugeLibrary.Entry =
        (outcome as? GaugeLibrary.Outcome.Ok)?.entry
            ?: error("expected Ok, got ${(outcome as GaugeLibrary.Outcome.Refused).message}")

    private fun Refusal(outcome: GaugeLibrary.Outcome): String =
        (outcome as? GaugeLibrary.Outcome.Refused)?.message
            ?: error("expected a refusal")

    private fun documentBytes(store: DocumentStore, id: String): Map<String, ByteArray> {
        val files = ArrayList<File>()
        files += store.dashFile(id)
        store.gaugeDir(id).listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.forEach { files += it }
        return files.associate { it.name to it.readBytes() }
    }

    private fun dashRoot(store: DocumentStore, id: String): JsonObject =
        json.parseToJsonElement(store.dashJson(id)!!).jsonObject

    // -- the library -------------------------------------------------------------

    @Test
    fun `saving keeps the gauge's id and stores the chosen entry name`() {
        val library = newLibrary()
        val source = document()

        val entry = EntryId(library.save(source, "My Oil"))

        assertEquals("my-oil", entry.id)
        assertEquals("My Oil", entry.name)
        // The identity rule: the document's id is its own; the library entry's
        // id (file name) and name are the user's.
        assertEquals(GaugeFiles.id(source), GaugeFiles.id(entry.document))
        assertEquals("My Oil", GaugeFiles.name(entry.document))
        // Every tuned field travels verbatim.
        assertEquals(source["data"], entry.document["data"])
        assertEquals(source["style"], entry.document["style"])
        assertEquals(source["motion"], entry.document["motion"])
        assertEquals(entry.id, library.entryForGauge(GaugeFiles.id(source)!!)?.id)
        // One JSON document per saved gauge, nothing else.
        assertEquals(1, File(tmp, "gauges").listFiles()!!.size)
        assertEquals(entry.document, document(library.entryFile(entry.id).readText()))
    }

    @Test
    fun `entries list newest first with the name breaking a tie`() {
        val library = newLibrary()
        val older = EntryId(library.save(document(), "A Older"))
        val newer = EntryId(library.save(document(DESKTOP_LABEL), "Z Newer"))
        // The store reads the file's own stamp; set it so the order does not
        // depend on the filesystem's timestamp granularity.
        library.entryFile(older.id).setLastModified(1_000)
        library.entryFile(newer.id).setLastModified(2_000)

        assertEquals(listOf(newer.id, older.id), library.entries().map { it.id })

        // Same stamp: the name decides, deterministically.
        library.entryFile(older.id).setLastModified(2_000)
        assertEquals(listOf(older.id, newer.id), library.entries().map { it.id })
    }

    @Test
    fun `save refuses a blank or overlong name and a torn document`() {
        val library = newLibrary()
        assertTrue(Refusal(library.save(document(), " ")).contains("name"))
        assertTrue(Refusal(library.save(document(), "x".repeat(65))).contains("64"))

        val torn = json.parseToJsonElement("""{"schema_version":2,"id":"x"}""").jsonObject
        assertTrue(Refusal(library.save(torn, "Torn")).contains("gauge document"))
        assertTrue(library.entries().isEmpty(), "a refused save writes nothing")
    }

    @Test
    fun `duplicate copies the document under a new entry name and file`() {
        val library = newLibrary()
        val source = EntryId(library.save(document(), "Oil"))

        val copy = EntryId(library.duplicate(source.id))

        assertEquals("oil-copy", copy.id)
        assertEquals("Oil copy", copy.name)
        assertEquals(GaugeFiles.id(source.document), GaugeFiles.id(copy.document))
        assertEquals(2, library.entries().size)
        // The two entries now share a document id, so the editor cannot tell
        // which one a gauge came from: overwrite is not offered.
        assertNull(library.entryForGauge(GaugeFiles.id(source.document)!!))
        // The original is untouched.
        assertEquals("Oil", library.entry(source.id)!!.name)
    }

    @Test
    fun `rename follows the 64-character blank-refusing rule and does not move the file`() {
        val library = newLibrary()
        val entry = EntryId(library.save(document(), "Oil"))

        assertTrue(Refusal(library.rename(entry.id, "  ")).contains("name"))
        assertTrue(Refusal(library.rename(entry.id, "x".repeat(65))).contains("64"))

        val renamed = EntryId(library.rename(entry.id, "Oil Pressure"))
        assertEquals(entry.id, renamed.id)
        assertEquals(entry.id, library.entryFile(entry.id).name.removeSuffix(".json"))
        assertEquals("Oil Pressure", renamed.name)
        assertEquals("Oil Pressure", library.entryForGauge(GaugeFiles.id(entry.document)!!)!!.name)
    }

    @Test
    fun `delete removes one entry and answers false when it is gone`() {
        val library = newLibrary()
        val entry = EntryId(library.save(document(), "Oil"))

        assertTrue(library.delete(entry.id))
        assertFalse(library.delete(entry.id))
        assertFalse(library.entryFile(entry.id).exists())
        assertTrue(library.entries().isEmpty())
    }

    @Test
    fun `save overwrites the entry it came from or makes a new one`() {
        val library = newLibrary()
        val source = EntryId(library.save(document(), "Oil"))

        // The tuned copy keeps the source's document id; only its fields move.
        val tuned = GaugeFiles.withName(
            JsonObject(
                document() + (
                    "data" to JsonObject(
                        mapOf(
                            "channel" to JsonPrimitive("oilPressure"),
                            "units" to JsonPrimitive("kPa"),
                            "range" to JsonObject(
                                mapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(800)),
                            ),
                            "warn" to JsonPrimitive(600),
                            "crit" to JsonPrimitive(700),
                        ),
                    )
                ),
            ),
            "ignored on overwrite",
        )

        val replaced = EntryId(library.save(tuned, "ignored", overwrite = source.id))
        assertEquals(source.id, replaced.id)
        assertEquals("Oil", replaced.name)
        assertEquals(GaugeFiles.id(source.document), GaugeFiles.id(replaced.document))
        assertEquals(
            600.0,
            replaced.document["data"]!!.jsonObject["warn"]!!.jsonPrimitive.doubleOrNull,
        )
        assertEquals(1, library.entries().size)

        // New entry: the same document id travels with its own entry id/name.
        val second = EntryId(library.save(tuned, "Oil Tuned"))
        assertEquals("oil-tuned", second.id)
        assertEquals("Oil Tuned", second.name)
        assertEquals(GaugeFiles.id(source.document), GaugeFiles.id(second.document))
        assertEquals(2, library.entries().size)
        assertNull(library.entryForGauge(GaugeFiles.id(source.document)!!))

        val missing = Refusal(library.save(tuned, "x", overwrite = "nope"))
        assertTrue(missing.contains("no longer"))
    }

    // -- .ltgauge import and export ----------------------------------------------

    @Test
    fun `a real desktop gauge imports and exports verbatim`() {
        val library = newLibrary()
        val source = document()

        val imported = EntryId(library.importText(DESKTOP_GAUGE))
        assertEquals("oil-pressure", imported.id)
        assertEquals("Oil Pressure", imported.name)
        assertEquals(source, imported.document)

        // Export is the document verbatim — the same bytes a desktop reads.
        assertEquals(source.toString(), library.exportText(imported.id))

        // A second copy of the same file lands beside it, not over it.
        val again = EntryId(library.importText(DESKTOP_GAUGE))
        assertEquals("oil-pressure-2", again.id)
        assertEquals(source, again.document)

        val label = EntryId(library.importText(DESKTOP_LABEL))
        assertEquals("label", label.rendererId)
        assertEquals("Coolant Caption", label.name)
    }

    @Test
    fun `import refuses a dashboard bundle, a torn gauge and non-JSON by name`() {
        val library = newLibrary()
        val bundle = """
            {"kind":"gdash","format_version":2,"min_reader":2,"dashboard_id":"x",
             "dash":{"schema_version":2,"name":"X","pages":[]},"gauges":[],"channels":{}}
        """.trimIndent()

        val dashboard = Refusal(library.importText(bundle))
        assertTrue(dashboard.contains("dashboard"), dashboard)
        assertTrue(dashboard.contains(".ltgauge"), dashboard)

        val torn = Refusal(library.importText("""{"schema_version":2,"id":"x"}"""))
        assertTrue(torn.contains("gauge document"), torn)

        assertTrue(Refusal(library.importText("not json")).contains(".ltgauge"))
        assertTrue(library.entries().isEmpty())
    }

    // -- adding through the buffered session --------------------------------------

    @Test
    fun `adding a gauge is one undo step and discard leaves the dash byte-unchanged`() {
        val store = thawedLibrary()
        val id = "format-fixture"
        store.openSession(id)
        val before = documentBytes(store, id)
        val document = GaugeFiles.starter("digital-readout")!!

        val added = store.addGauge(id, "page-main", document, GaugeFiles.centrePlacement())
            as DocumentStore.AddGaugeOutcome.Added

        // It is in the buffer: the gauge doc and one instance at the centre.
        assertNotNull(store.gaugeDocument(id, added.gaugeId))
        val instance = DocumentStore.instanceOf(dashRoot(store, id), "page-main", added.gaugeId)
            ?: error("the added instance is not in the dash buffer")
        assertEquals(0.38, instance["layout"]!!.jsonObject["x"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(0.38, instance["layout"]!!.jsonObject["y"]!!.jsonPrimitive.doubleOrNull)
        assertTrue(store.sessionState(id)!!.dirty)
        assertTrue(store.sessionState(id)!!.canUndo)
        // No committed document moved.
        for ((name, bytes) in before) {
            val file = if (name == "dash.json") store.dashFile(id)
            else store.gaugeFile(id, name.removeSuffix(".json"))
            assertTrue(file.readBytes().contentEquals(bytes), "$name was touched before Save")
        }

        // One undo removes both halves and leaves nothing else to undo.
        store.undoSession(id)
        assertNull(store.gaugeDocument(id, added.gaugeId))
        assertNull(DocumentStore.instanceOf(dashRoot(store, id), "page-main", added.gaugeId))
        assertFalse(store.sessionState(id)!!.canUndo)
        // One redo brings both back.
        store.redoSession(id)
        assertNotNull(store.gaugeDocument(id, added.gaugeId))
        assertNotNull(DocumentStore.instanceOf(dashRoot(store, id), "page-main", added.gaugeId))

        // Discard: the buffer and draft go, the files never moved.
        store.discardSession(id)
        for ((name, bytes) in before) {
            val file = if (name == "dash.json") store.dashFile(id)
            else store.gaugeFile(id, name.removeSuffix(".json"))
            assertTrue(file.readBytes().contentEquals(bytes), "$name changed on discard")
        }
        assertFalse(store.gaugeFile(id, added.gaugeId).isFile)
    }

    @Test
    fun `saving an added gauge writes its document and the dash`() {
        val store = thawedLibrary()
        val id = "format-fixture"
        store.openSession(id)
        val document = GaugeFiles.starter("analog-dial")!!

        val added = store.addGauge(id, "page-main", document, GaugeFiles.centrePlacement())
            as DocumentStore.AddGaugeOutcome.Added
        assertTrue(store.saveSession(id))

        assertTrue(store.gaugeFile(id, added.gaugeId).isFile)
        assertTrue(DocumentStore.instanceOf(dashRoot(store, id), "page-main", added.gaugeId) != null)
        assertTrue(store.documentsComplete(id, listOf(added.gaugeId)))
        assertFalse(store.sessionState(id)!!.dirty)
        // A fresh store sees the same documents.
        val reopened = DocumentStore(File(tmp, "library"))
        assertNotNull(reopened.gaugeDocument(id, added.gaugeId))
    }

    @Test
    fun `a gauge id the dash already carries is minted afresh for the copy`() {
        val store = thawedLibrary()
        val id = "format-fixture"
        store.openSession(id)
        val document = GaugeFiles.starter("led")!!

        val first = store.addGauge(id, "page-main", document, GaugeFiles.centrePlacement())
            as DocumentStore.AddGaugeOutcome.Added
        assertEquals(GaugeFiles.id(document), first.gaugeId)
        val second = store.addGauge(id, "page-main", document, GaugeFiles.centrePlacement())
            as DocumentStore.AddGaugeOutcome.Added

        // Same source document, two independent gauge documents in the dash.
        assertTrue(first.gaugeId != second.gaugeId)
        assertEquals(GaugeFiles.id(document), first.gaugeId)
        assertNotNull(store.gaugeDocument(id, second.gaugeId))
        // Both instances are in the dash buffer, each naming its own document.
        val dash = dashRoot(store, id)
        assertNotNull(DocumentStore.instanceOf(dash, "page-main", first.gaugeId))
        assertNotNull(DocumentStore.instanceOf(dash, "page-main", second.gaugeId))
    }

    @Test
    fun `add refuses without a session, on a missing page and on a bad document`() {
        val store = thawedLibrary()
        val id = "format-fixture"
        val document = GaugeFiles.starter("led")!!

        val noSession = store.addGauge(id, "page-main", document, GaugeFiles.centrePlacement())
        assertTrue((noSession as DocumentStore.AddGaugeOutcome.Refused).message.contains("edit surface"))

        store.openSession(id)
        val badPage = store.addGauge(id, "no-such-page", document, GaugeFiles.centrePlacement())
        assertTrue((badPage as DocumentStore.AddGaugeOutcome.Refused).message.contains("page"))

        val torn = json.parseToJsonElement("""{"schema_version":2,"id":"x"}""").jsonObject
        val badDocument = store.addGauge(id, "page-main", torn, GaugeFiles.centrePlacement())
        assertTrue((badDocument as DocumentStore.AddGaugeOutcome.Refused).message.contains("gauge"))
    }

    // -- the from-scratch dash ----------------------------------------------------

    @Test
    fun `a zero-gauge authored dash becomes fillable and exports its new gauge`() {
        val store = thawedLibrary()
        val fixture = Bundle.parse(fixtureFile().readText())
        val definition = EcuDefinition(
            id = "bundled-demo",
            family = EcuFamily.RUSEFI,
            name = "demo",
            signature = fixture.iniSignature!!,
            channels = fixture.channels,
        )
        val authored = store.createAuthored("Phone Dash", definition)
        assertEquals(0, store.gaugeDocuments(authored.id).size)

        val opened = store.openSession(authored.id)
        assertNotNull(opened)
        val starter = GaugeFiles.starter("tach")!!
        val added = store.addGauge(
            authored.id,
            "page-main",
            starter,
            GaugeFiles.centrePlacement(),
        ) as DocumentStore.AddGaugeOutcome.Added
        assertTrue(store.saveSession(authored.id))

        // The documents now stand and the closure resolves.
        assertEquals(1, store.gaugeDocuments(authored.id).size)
        assertTrue(store.documentsComplete(authored.id, listOf(added.gaugeId)))
        val exported = store.exportText(authored.id, "0.7.5")
        val bundle = Bundle.parse(exported)
        Bundles.validateReferences(bundle)
        assertEquals(1, bundle.gaugesJson.size)
        val dash = json.parseToJsonElement(bundle.dashJson!!).jsonObject
        val items = dash["pages"]!!.jsonArray.single().jsonObject["items"]!!.jsonArray
        assertEquals(1, items.size)
        assertEquals(added.gaugeId, items.single().jsonObject["gauge_ref"]!!.jsonPrimitive.contentOrNull)
        // It re-bundles against the cloned contract: no Baseline appears.
        assertFalse(store.hasBaseline(authored.id))
    }

    @Test
    fun `a torn gauge file is refused by name rather than skipped`() {
        val library = newLibrary()
        File(tmp, "gauges").mkdirs()
        File(tmp, "gauges/garbage.json").writeText("{ torn")
        val refusal = assertFailsWith<DocumentException> { library.entries() }
        assertTrue(refusal.message!!.contains("garbage.json"), refusal.message)
        // The file was left exactly as it was: it is the only copy.
        assertEquals("{ torn", File(tmp, "gauges/garbage.json").readText())
    }
}
