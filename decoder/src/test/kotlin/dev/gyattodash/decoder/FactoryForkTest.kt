package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Fork on first edit (issue #68 re-scope): the pure fork-source decision and
 * the one-action gauge swap that re-points a placement (and its group
 * membership) from a factory document to the user's copy.
 */
class FactoryForkTest {

    @org.junit.jupiter.api.AfterEach
    fun drainScratchWrites() {
        EditSession.awaitScratchIdle()
    }

    @org.junit.jupiter.api.io.TempDir
    lateinit var tmp: File

    private val factoryId = "01J8DASHFG0000000000000001"
    private val remintedId = "01J8DASHFG0000000000000002"

    private fun factoryDoc(id: String, name: String = "Factory Tach"): JsonObject {
        val base = GaugeFiles.withName(
            GaugeFiles.withId(GaugeFiles.starter("tach")!!, id),
            name,
        )
        val data = base["data"] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(base + ("data" to JsonObject(data + ("channel" to JsonPrimitive("rpm")))))
    }

    private fun libraryWithFactory(): Pair<GaugeLibrary, GaugeLibrary.Entry> {
        val lib = GaugeLibrary(File(tmp, "gauges"))
        val report = lib.seedFactory(
            mapOf(
                "factory-tach" to factoryDoc(factoryId).toString(),
                "factory-coolant" to GaugeFiles.withName(
                    GaugeFiles.withId(GaugeFiles.starter("v-bar")!!, "01J8DASHFG0000000000000003"),
                    "Coolant",
                ).toString(),
            ),
        )
        assertTrue(report.refused.isEmpty(), "refused: ${report.refused}")
        val entry = lib.entry("factory-tach")
        assertNotNull(entry)
        return lib to entry
    }

    @Test
    fun `the exact factory document id selects its palette entry`() {
        val (lib, _) = libraryWithFactory()
        val source = lib.factoryEntryToFork(factoryId, factoryDoc(factoryId))
        assertEquals("factory-tach", source?.id)
        // The pure helper gives the same answer over the same entries.
        assertEquals(
            "factory-tach",
            FactoryFork.sourceFor(factoryId, factoryDoc(factoryId), lib.factoryEntries())?.id,
        )
    }

    @Test
    fun `a re-minted factory placement is matched by content without its id`() {
        val (lib, _) = libraryWithFactory()
        val reminted = factoryDoc(remintedId)
        val source = lib.factoryEntryToFork(remintedId, reminted)
        assertEquals("factory-tach", source?.id)
        // A document whose content differs from every factory gauge is not a
        // fork source even when it carries the reserved prefix.
        val edited = GaugeFiles.withName(reminted, "Edited elsewhere")
        assertNull(lib.factoryEntryToFork(remintedId, edited))
    }

    @Test
    fun `an edited document with the factory id does not fork`() {
        val (lib, _) = libraryWithFactory()
        // A pre-place transient edit (issue #72) changes the content while the
        // id may still be the factory document's: the exact-id match must not
        // fork an edited copy.
        val edited = GaugeFiles.withName(factoryDoc(factoryId), "Edited before placing")
        assertNull(lib.factoryEntryToFork(factoryId, edited))
        // The untouched document still forks as before.
        assertEquals("factory-tach", lib.factoryEntryToFork(factoryId, factoryDoc(factoryId))?.id)
    }

    @Test
    fun `a user gauge is never a factory fork source`() {
        val (lib, _) = libraryWithFactory()
        val user = GaugeFiles.starter("tach")!!
        assertFalse(GaugeFiles.id(user)!!.startsWith(GaugeLibrary.FACTORY_ID_PREFIX))
        assertNull(lib.factoryEntryToFork(GaugeFiles.id(user)!!, user))
    }

    private fun thawedStore(): Pair<DocumentStore, Bundle> {
        val fixture = File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
        val store = DocumentStore(File(tmp, "library"))
        val bundle = Bundle.parse(fixture.readText())
        store.thaw(bundle, fixture.readBytes(), patchesJson = null)
        return store to bundle
    }

    @Test
    fun `replacing a gauge re-points placements and group members and undo restores the factory gauge`() {
        val (store, bundle) = thawedStore()
        val id = bundle.dashboardId
        assertNotNull(store.openSession(id))
        val old = factoryDoc(factoryId)
        val added = store.addGauge(id, "page-main", old, GaugeFiles.centrePlacement())
            as DocumentStore.AddGaugeOutcome.Added
        assertEquals(factoryId, added.gaugeId)
        // Put the factory placement in a group so the membership rewrite is exercised.
        val group = store.createGroup(
            id,
            "page-main",
            factoryId,
            "Factory alarm",
            "rpm",
            Thresholds.Values(warn = 6500.0, crit = 7200.0),
            emptyMap(),
            null,
        )
        assertTrue(group is GroupEdits.Outcome.Written, "group create: $group")

        val freshId = "01J9USERCOPY00000000000001"
        val fork = GaugeFiles.withName(GaugeFiles.withId(old, freshId), "Factory Tach copy")
        val replaced = store.replaceGauge(id, factoryId, fork)
        assertTrue(replaced is DocumentStore.ReplaceGaugeOutcome.Replaced, "replace: $replaced")
        // cast below is safe after the assertion
        val state = (replaced as DocumentStore.ReplaceGaugeOutcome.Replaced).state
        assertEquals(freshId, replaced.gaugeId)
        assertTrue(state.dirty)

        val dash = runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(state.dashJson) as JsonObject
        }.getOrThrow()
        val item = DocumentStore.instanceOf(dash, "page-main", freshId)
        assertNotNull(item, "the placement is re-pointed at the copy")
        assertNull(DocumentStore.instanceOf(dash, "page-main", factoryId))
        val section = store.groupSection(id, "page-main", freshId)
        assertEquals("factory-alarm", section?.group?.id)
        assertNull(store.gaugeDocument(id, factoryId))
        assertEquals("Factory Tach copy", GaugeFiles.name(store.gaugeDocument(id, freshId)!!))

        // One action: Undo brings the factory document and placement back.
        val undone = store.undoSession(id)
        assertNotNull(undone)
        assertEquals(factoryId, GaugeFiles.id(store.gaugeDocument(id, factoryId)!!))
        assertNull(store.gaugeDocument(id, freshId))
        assertNotNull(DocumentStore.instanceOf(dashOf(store, id), "page-main", factoryId))
        assertEquals(
            "factory-alarm",
            store.groupSection(id, "page-main", factoryId)?.group?.id,
        )
    }

    @Test
    fun `replacing a gauge refuses a missing document or a colliding id`() {
        val (store, bundle) = thawedStore()
        val id = bundle.dashboardId
        assertNotNull(store.openSession(id))
        val added = store.addGauge(id, "page-main", factoryDoc(factoryId), GaugeFiles.centrePlacement())
            as DocumentStore.AddGaugeOutcome.Added
        // The fixture's own gauge id is already in this dashboard.
        val collision = GaugeFiles.withId(factoryDoc(factoryId), "fixture-tach")
        assertTrue(store.replaceGauge(id, added.gaugeId, collision) is DocumentStore.ReplaceGaugeOutcome.Refused)
        assertTrue(
            store.replaceGauge(id, "missing-gauge", GaugeFiles.withId(factoryDoc(factoryId), "01J9USERCOPY00000000000002"))
                is DocumentStore.ReplaceGaugeOutcome.Refused,
        )
    }

    private fun dashOf(store: DocumentStore, id: String): JsonObject =
        kotlinx.serialization.json.Json.parseToJsonElement(store.dashJson(id)!!) as JsonObject
}
