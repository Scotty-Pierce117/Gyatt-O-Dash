package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

/**
 * The two curated renderers added for the label/pictogram decision (issue #44):
 * a `label` carrying authored text + typography and binding nothing, and a
 * `pictogram` carrying five-state threshold art. The decoder deliberately does
 * not model `style.label` / `style.pictogram`, so a newer desktop's dash and
 * gauge documents must travel **verbatim** through import, migration, export and
 * the composed render bundle (ADR 0004).
 *
 * The fixture (`docs/spec/fixtures/label-pictogram.gdash`, regenerate with
 * `build-label-pictogram-fixture.mjs`) copies LibreTune's own label-pictogram
 * dashboard and gauge documents verbatim, wrapped in this repo's fixture
 * envelope.
 */
class LabelPictogramVerbatimTest {

    @TempDir
    lateinit var tmp: File

    private val labelId = "01J8DASHCAP100000000000001"
    private val pictogramId = "01J8DASHPCT100000000000001"

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("label-pictogram.gdash")

    private fun fixtureText(): String = fixtureFile().readText()

    private fun bundle(): Bundle = Bundle.parse(fixtureText())

    private fun sourceRoot(): JsonObject = Json.parseToJsonElement(fixtureText()).jsonObject

    private fun sourceDash(): JsonObject = sourceRoot()["dash"]!!.jsonObject

    private fun sourceGauges(): Map<String, JsonObject> =
        sourceRoot()["gauges"]!!.jsonArray
            .map { it.jsonObject }
            .associateBy { it["id"]!!.jsonPrimitive.content }

    private fun newStore(): DocumentStore = DocumentStore(tmp.resolve("library"))

    private fun thawed(): Pair<DocumentStore, Bundle> {
        val store = newStore()
        val bundle = bundle()
        store.thaw(bundle, fixtureFile().readBytes(), patchesJson = null)
        return store to bundle
    }

    private fun root(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.string(key: String): String? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

    // -- the fixture itself -----------------------------------------------------

    @Test
    fun `the label and pictogram fixture is a bundle this reader accepts`() {
        val bundle = bundle()
        assertEquals("label-pictogram", bundle.dashboardId)
        Bundles.validateReferences(bundle)

        val summary = Bundles.summary(bundle)
        assertEquals(1, summary.pages)
        assertEquals(2, summary.gauges)
        assertEquals(2, summary.instances)

        val gauges = sourceGauges()
        val label = gauges.getValue(labelId)
        assertEquals("label", label["renderer"]!!.jsonObject.string("id"))
        assertEquals("Coolant Caption", label.string("name"))
        assertEquals("Coolant °F", label["style"]!!.jsonObject["label"]!!.jsonObject.string("text"))
        // A label binds nothing: empty channel, not a group member.
        assertEquals("", label["data"]!!.jsonObject.string("channel"))
        assertTrue(sourceDash()["groups"] == null, "the fixture carries no groups")

        val pictogram = gauges.getValue(pictogramId)
        assertEquals("pictogram", pictogram["renderer"]!!.jsonObject.string("id"))
        val images = pictogram["style"]!!.jsonObject["pictogram"]!!.jsonObject["images"]!!.jsonObject
        assertEquals(
            setOf("low_crit", "low_warn", "normal", "warn", "crit"),
            images.keys,
        )
        val assetIds = pictogram["assets"]!!.jsonObject["images"]!!.jsonArray
            .map { it.jsonObject.string("id")!! }
            .toSet()
        assertEquals(5, assetIds.size)
        for ((_, id) in images) {
            assertTrue(id.jsonPrimitive.content in assetIds, "pictogram art ${id.jsonPrimitive.content} is missing")
        }
    }

    // -- import -----------------------------------------------------------------

    @Test
    fun `thaw writes the label and pictogram documents out verbatim`() {
        val (store, bundle) = thawed()
        val dash = store.dashDocument(bundle.dashboardId)!!
        assertEquals(sourceDash(), dash)

        val source = sourceGauges()
        assertEquals(2, store.gaugeDocuments(bundle.dashboardId).size)
        for ((id, expected) in source) {
            val actual = store.gaugeDocument(bundle.dashboardId, id)
            assertNotNull(actual, "thaw lost gauge $id")
            assertEquals(expected, actual, "gauge $id did not thaw verbatim")
        }
        // The style blocks and embedded artwork are the exact authored shapes.
        val label = store.gaugeDocument(bundle.dashboardId, labelId)!!
        assertEquals(
            source.getValue(labelId)["style"]!!.jsonObject["label"],
            label["style"]!!.jsonObject["label"],
        )
        val pictogram = store.gaugeDocument(bundle.dashboardId, pictogramId)!!
        assertEquals(
            source.getValue(pictogramId)["style"]!!.jsonObject["pictogram"],
            pictogram["style"]!!.jsonObject["pictogram"],
        )
        assertEquals(
            source.getValue(pictogramId)["assets"],
            pictogram["assets"],
        )
    }

    // -- migration --------------------------------------------------------------

    @Test
    fun `the legacy migration thaws a label and pictogram bundle intact`() {
        val store = newStore()
        store.legacyBundleFile("label-pictogram").apply {
            parentFile.mkdirs()
            writeText(fixtureText())
        }

        val report = store.migrateAll()
        assertEquals(listOf("label-pictogram"), report.migrated, "skipped: ${report.skipped}")
        assertTrue(!store.legacyBundleFile("label-pictogram").exists())

        val dash = store.dashDocument("label-pictogram")!!
        assertEquals(sourceDash(), dash)
        for ((id, expected) in sourceGauges()) {
            assertEquals(expected, store.gaugeDocument("label-pictogram", id))
        }
    }

    // -- export -----------------------------------------------------------------

    @Test
    fun `an untouched entry exports its label and pictogram verbatim`() {
        val (store, bundle) = thawed()
        val text = store.exportText(bundle.dashboardId, "test")
        val exported = root(text)

        assertEquals(sourceDash(), exported["dash"])
        val gauges = exported["gauges"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, gauges.size)
        val byId = gauges.associateBy { it.string("id")!! }
        assertEquals(sourceGauges().keys, byId.keys)
        for ((id, expected) in sourceGauges()) {
            assertEquals(expected, byId.getValue(id), "gauge $id did not export verbatim")
        }

        // It is still a bundle the reader accepts; the pictogram's fallback
        // names (clt/CLT) are reported once per gauge case-folded, while the
        // label's empty channel binds nothing and is not an unresolved binding.
        assertEquals("label-pictogram", Bundle.parse(text).dashboardId)
        val result = store.exportBundle(bundle.dashboardId, "test")
        assertEquals(listOf("clt"), result.unresolved.map { it.channel })
        assertEquals(listOf("Coolant"), result.unresolved.map { it.gauge })
    }

    @Test
    fun `a re-import of the export round-trips label and pictogram unchanged`() {
        val (store, bundle) = thawed()
        val first = store.exportText(bundle.dashboardId, "test")

        val second = DocumentStore(tmp.resolve("second"))
        second.thaw(Bundle.parse(first), first.toByteArray(), patchesJson = null)
        assertEquals(sourceDash(), second.dashDocument(bundle.dashboardId))
        for ((id, expected) in sourceGauges()) {
            assertEquals(expected, second.gaugeDocument(bundle.dashboardId, id))
        }

        val again = root(second.exportText(bundle.dashboardId, "test"))
        assertEquals(sourceDash(), again["dash"])
        val byId = again["gauges"]!!.jsonArray.map { it.jsonObject }
            .associateBy { it.string("id")!! }
        for ((id, expected) in sourceGauges()) {
            assertEquals(expected, byId.getValue(id))
        }
    }

    // -- the host's own read ----------------------------------------------------

    @Test
    fun `the composed bundle the host renders carries label and pictogram`() {
        val (store, bundle) = thawed()
        val composed = root(store.composeBundle(bundle.dashboardId)!!)

        assertEquals(sourceDash(), composed["dash"])
        val gauges = (composed["gauges"] as JsonArray).map { it.jsonObject }
        val byId = gauges.associateBy { it.string("id")!! }
        assertEquals(sourceGauges().getValue(labelId), byId.getValue(labelId))
        assertEquals(sourceGauges().getValue(pictogramId), byId.getValue(pictogramId))
    }
}
