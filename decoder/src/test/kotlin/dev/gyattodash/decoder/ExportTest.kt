package dev.gyattodash.decoder

import java.io.File
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

/**
 * Stage 2 of ADR 0004: the phone re-bundles its documents.
 *
 * Equality below is **structural** (`JsonElement` / `ChannelManifest`), not
 * byte-level: the serializer itself is deterministic (insertion-ordered maps),
 * so the same inputs produce the same text, but documents on disk were written
 * as compact re-serializations, and the Baseline's own byte layout is not the
 * contract — the parsed bundle is.
 */
class ExportTest {

    @TempDir
    lateinit var tmp: File

    private val version = "0.5.12"

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")

    private fun fixtureText(): String = fixtureFile().readText()

    private fun fixture(): Bundle = Bundle.parse(fixtureText())

    private fun newStore(): DocumentStore = DocumentStore(tmp.resolve("library"))

    private fun thawedStore(): Pair<DocumentStore, Bundle> {
        val store = newStore()
        val fixture = fixture()
        store.thaw(fixture, fixtureFile().readBytes(), patchesJson = null)
        return store to fixture
    }

    private fun root(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonElement.obj(): JsonObject = jsonObject

    private fun JsonElement.string(): String = jsonPrimitive.content

    private fun JsonObject.string(key: String): String? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

    private fun JsonObject.gauge(id: String): JsonObject? =
        (this["gauges"] as? JsonArray)
            ?.map { it.obj() }
            ?.firstOrNull { it.string("id") == id }

    private fun JsonObject.entryNames(): List<String> =
        (this["channels"] as? JsonObject)
            ?.get("entries")
            ?.jsonArray
            ?.map { it.obj().string("name")!! }
            .orEmpty()

    // -- unchanged entry ---------------------------------------------------------

    @Test
    fun `an unedited entry re-bundles into its Baseline`() {
        val (store, fixture) = thawedStore()

        val result = store.exportBundle(fixture.dashboardId, version)
        val text = result.text
        val out = root(text)

        assertEquals("gdash", out.string("kind"))
        assertEquals(2, out["format_version"]!!.jsonPrimitive.content.toInt())
        assertEquals(2, out["min_reader"]!!.jsonPrimitive.content.toInt())
        assertEquals(fixture.dashboardId, out.string("dashboard_id"))
        assertEquals("Gyatt-O-Dash", out["exporter"]!!.obj().string("app"))
        assertEquals(version, out["exporter"]!!.obj().string("version"))

        val baseline = root(fixtureText())
        // The Baseline's hints and source travel without reinterpretation.
        assertEquals(baseline["orientation"], out["orientation"])
        assertEquals(baseline["viewport"], out["viewport"])
        assertEquals(baseline["source"], out["source"])

        // The documents are the live ones — here, the Baseline's own.
        assertEquals(baseline["dash"], out["dash"])
        assertEquals(baseline["gauges"], out["gauges"])

        // The catalogue and every envelope field are the Baseline's, verbatim.
        val parsed = Bundle.parse(text)
        assertEquals(fixture.channels.catalogue, parsed.channels.catalogue)
        assertEquals(fixture.channels.envelope, parsed.channels.envelope)
        assertEquals(fixture.channels.byteOrder, parsed.channels.byteOrder)
        assertEquals(fixture.channels.blockSize, parsed.channels.blockSize)
        assertEquals(fixture.channels.hasStatusByte, parsed.channels.hasStatusByte)
        assertEquals(fixture.channels.crc, parsed.channels.crc)

        // The ground truth: the unedited closure is exactly the Baseline's,
        // in the Baseline's evaluation order.
        assertEquals(fixture.channels.entries, parsed.channels.entries)
        // And nothing was skipped: the Baseline's own bindings resolve fully.
        assertTrue(result.unresolved.isEmpty(), "${result.unresolved}")
    }

    @Test
    fun `an unedited export reproduces the Baseline's entry order`() {
        // The desktop exporter emits `entries` in catalogue/topological order,
        // not gauge order. Reproducing it exactly is issue #55's sanity clause:
        // a z31-nb export must equal its Baseline, order included.
        val baseline = """
            {"kind":"gdash","format_version":2,"min_reader":2,
             "dashboard_id":"order-fixture",
             "channels":{"block_size":8,
               "entries":[
                 {"name":"alpha","source":"raw","raw":{"offset":0,"type":"u16"}},
                 {"name":"beta","source":"raw","raw":{"offset":2,"type":"u16"}}
               ],
               "catalogue":[
                 {"name":"beta","source":"raw","raw":{"offset":2,"type":"u16"}},
                 {"name":"alpha","source":"raw","raw":{"offset":0,"type":"u16"}}
               ]}}
        """.trimIndent()
        val dash = Json.parseToJsonElement(
            """
            {"pages":[{"name":"Main","items":[
              {"gauge_ref":"g-beta","layout":{"x":0.0,"y":0.0,"w":0.5,"h":0.5}},
              {"gauge_ref":"g-alpha","layout":{"x":0.5,"y":0.0,"w":0.5,"h":0.5}}
            ]}]}
            """.trimIndent(),
        ).jsonObject
        val gauges = listOf(
            Json.parseToJsonElement(
                """{"id":"g-beta","name":"Beta","data":{"channel":"beta"}}""",
            ).jsonObject,
            Json.parseToJsonElement(
                """{"id":"g-alpha","name":"Alpha","data":{"channel":"alpha"}}""",
            ).jsonObject,
        )

        val result = Exports.bundle(baseline, dash, gauges, version)
        val out = Bundle.parse(result.text)

        // Gauge order is beta, alpha; the Baseline's order is alpha, beta.
        assertEquals(listOf("alpha", "beta"), out.channels.entries.map { it.name })
        assertTrue(result.unresolved.isEmpty(), "${result.unresolved}")
    }

    @Test
    fun `the same inputs produce the same text`() {
        val (store, fixture) = thawedStore()
        val at = Instant.parse("2026-12-12T00:00:00Z")
        val baseline = fixtureText()
        val dash = Json.parseToJsonElement(store.dashJson(fixture.dashboardId)!!).obj()
        val gauges = store.gaugeDocuments(fixture.dashboardId)

        val first = Exports.bundle(baseline, dash, gauges, version, at)
        val second = Exports.bundle(baseline, dash, gauges, version, at)

        assertEquals(first.text, second.text)
        assertEquals("2026-12-12T00:00:00Z", root(first.text).string("exported_at"))
    }

    // -- a simulated edit --------------------------------------------------------

    @Test
    fun `a moved instance and a remapped channel travel in the export`() {
        val (store, fixture) = thawedStore()
        val id = fixture.dashboardId
        store.patchDash(
            id,
            """
            { "pages": { "page-main": {
                "fixture-boost": { "layout": { "x": 0.6, "y": 0.5, "w": 0.2, "h": 0.2 } },
                "fixture-tach": { "channel": "runningAirmass" }
            } } }
            """.trimIndent(),
        )

        val out = root(store.exportText(id, version))

        val dash = out["dash"]!!.obj()
        val boost = DocumentStore.instanceOf(dash, "page-main", "fixture-boost")!!
        assertEquals(0.6, boost["layout"]!!.obj()["x"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.5, boost["layout"]!!.obj()["y"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        val tach = DocumentStore.instanceOf(dash, "page-main", "fixture-tach")!!
        assertEquals("runningAirmass", tach.string("channel_override"))

        // The remap recomputes the closure from the catalogue: the new channel
        // is in, the binding it replaced is out.
        val names = out.entryNames()
        assertTrue(names.contains("runningAirmass"), "the remapped channel: $names")
        assertTrue(names.none { it.equals("RPMValue", ignoreCase = true) }, "the old binding: $names")

        // The document still travels verbatim: the gauge's own channel is the
        // authored one, the instance carries the remap.
        assertEquals("RPMValue", out.gauge("fixture-tach")!!["data"]!!.obj().string("channel"))

        Bundles.validateReferences(Bundle.parse(out.toString()))
    }

    // -- a new gauge -------------------------------------------------------------

    @Test
    fun `a gauge bound to a catalogue-only channel brings its entry`() {
        val (store, fixture) = thawedStore()
        val id = fixture.dashboardId
        // Painting a new gauge is a document write; it need not be placed yet.
        store.gaugeFile(id, "fixture-extra").writeText(
            """{"schema_version":2,"id":"fixture-extra","name":"Tank","data":{"channel":"fuelTankLevel"}}""",
        )
        assertTrue(fixture.channels.catalogue.any { it.name.equals("fuelTankLevel", ignoreCase = true) })

        val out = root(store.exportText(id, version))
        val names = out.entryNames()

        assertTrue(names.any { it.equals("fuelTankLevel", ignoreCase = true) }, "entries: $names")
        assertEquals(8, (out["gauges"] as JsonArray).size)
        assertEquals("Tank", out.gauge("fixture-extra")!!.string("name"))
        Bundles.validateReferences(Bundle.parse(out.toString()))
    }

    // -- skip-and-report ---------------------------------------------------------

    @Test
    fun `an unresolvable binding is skipped and reported, not fatal`() {
        val (store, fixture) = thawedStore()
        val id = fixture.dashboardId
        store.gaugeFile(id, "fixture-extra").writeText(
            """{"schema_version":2,"id":"fixture-extra","name":"Mystery","data":{"channel":"noSuchChannel"}}""",
        )

        val result = store.exportBundle(id, version)
        val out = root(result.text)
        val names = out.entryNames()

        assertFalse(names.any { it.equals("noSuchChannel", ignoreCase = true) }, "entries: $names")
        assertEquals(
            listOf(Exports.Unresolved("Mystery", "noSuchChannel")),
            result.unresolved,
        )
        // The gauge still travels: the device renders it unbound.
        assertEquals("Mystery", out.gauge("fixture-extra")!!.string("name"))
        Bundles.validateReferences(Bundle.parse(result.text))
    }

    @Test
    fun `a Cluster Shell gauge on a channel the catalogue omits still exports`() {
        // The regression issue #55 was: the z31-nb dash's shell asks for
        // `preview`, which the INI does not publish. That must not block the
        // export — the channel is simply absent from `entries`.
        val (store, fixture) = thawedStore()
        val id = fixture.dashboardId
        store.gaugeFile(id, "cluster-shell").writeText(
            """{"schema_version":2,"id":"cluster-shell","name":"Cluster Shell","data":{"channel":"preview"}}""",
        )

        val result = store.exportBundle(id, version)
        val out = root(result.text)

        assertFalse(out.entryNames().any { it.equals("preview", ignoreCase = true) })
        assertEquals(listOf(Exports.Unresolved("Cluster Shell", "preview")), result.unresolved)
        assertEquals("Cluster Shell", out.gauge("cluster-shell")!!.string("name"))
        Bundles.validateReferences(Bundle.parse(result.text))
    }

    @Test
    fun `absent fallbacks and named inputs are reported while decoded channels win`() {
        val (store, fixture) = thawedStore()
        val id = fixture.dashboardId
        store.gaugeFile(id, "fixture-mixed").writeText(
            """
            {"schema_version":2,"id":"fixture-mixed","name":"Mixed",
             "data":{"channel":"RPMValue","fallbacks":["preview","oilPress"],
                     "inputs":{"x":{"channel":"batt"},
                               "y":{"channel":"coolant","fallbacks":["noTypo"]}}}}
            """.trimIndent(),
        )

        val result = store.exportBundle(id, version)
        val names = root(result.text).entryNames()

        // A decoded channel still wins over an absent alternative...
        assertTrue(names.any { it.equals("RPMValue", ignoreCase = true) }, "entries: $names")
        assertTrue(names.any { it.equals("coolant", ignoreCase = true) }, "entries: $names")
        // ...while every absent fallback and named input is out and reported.
        for (absent in listOf("preview", "oilPress", "batt", "noTypo")) {
            assertFalse(names.any { it.equals(absent, ignoreCase = true) }, "$absent: $names")
        }
        assertEquals(
            listOf("preview", "oilPress", "batt", "noTypo"),
            result.unresolved.filter { it.gauge == "Mixed" }.map { it.channel },
        )
        Bundles.validateReferences(Bundle.parse(result.text))
    }

    @Test
    fun `a device channel is absent from entries and not an error`() {
        val (store, fixture) = thawedStore()
        val id = fixture.dashboardId
        store.gaugeFile(id, "fixture-compass").writeText(
            """{"schema_version":2,"id":"fixture-compass","name":"Compass","data":{"channel":"compassHeading"}}""",
        )

        val result = Exports.bundle(
            fixtureText(),
            Json.parseToJsonElement(store.dashJson(id)!!).obj(),
            store.gaugeDocuments(id),
            version,
        )

        assertTrue(root(result.text).entryNames().none { it.equals("compassHeading", ignoreCase = true) })
        assertEquals(listOf("compassHeading"), result.deviceChannels)
        // A device channel is supplied by the phone, not an unresolved typo.
        assertTrue(result.unresolved.isEmpty(), "${result.unresolved}")
        Bundles.validateReferences(Bundle.parse(result.text))
    }

    // -- refusals ----------------------------------------------------------------

    @Test
    fun `a dash that places a gauge the documents lost refuses the export`() {
        val (store, fixture) = thawedStore()
        val id = fixture.dashboardId
        store.gaugeFile(id, "fixture-tach").delete()

        val error = assertFailsWith<ExportException> { store.exportText(id, version) }

        assertTrue(error.message.orEmpty().contains("fixture-tach"), error.message.orEmpty())
    }

    // -- round trip --------------------------------------------------------------

    @Test
    fun `the export passes the reader's own parse and reference checks`() {
        val (store, fixture) = thawedStore()
        val id = fixture.dashboardId
        store.patchDash(
            id,
            """{ "pages": { "page-main": { "fixture-trim": { "channel": "runningAirmass" } } } }""",
        )
        store.gaugeFile(id, "fixture-extra").writeText(
            """{"schema_version":2,"id":"fixture-extra","name":"Tank","data":{"channel":"fuelTankLevel"}}""",
        )

        val text = store.exportText(id, version)
        val bundle = Bundle.parse(text)
        Bundles.validateReferences(bundle)

        assertEquals(fixture.dashboardId, bundle.dashboardId)
        assertEquals(8, bundle.gaugesJson.size)
        // The re-imported bundle renders: the dash document survives verbatim.
        assertEquals(
            Json.parseToJsonElement(store.dashJson(id)!!),
            Json.parseToJsonElement(bundle.dashJson!!),
        )
    }
}
