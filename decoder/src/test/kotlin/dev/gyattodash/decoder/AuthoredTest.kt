package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

/**
 * Stage 4 of ADR 0004 and ADR 0008: "From-scratch dashes clone a manifest."
 *
 * A dashboard authored on the phone has no desktop export to re-bundle
 * against, so it clones the **active ECU definition**'s channels block — a
 * copy, not a pointer — and exports against that. Its documents are a minimal
 * `DashFile` with one empty page and no gauges, which is a valid, empty closure.
 */
class AuthoredTest {

    @TempDir
    lateinit var tmp: File

    private val version = "0.5.12"

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")

    private fun fixtureText(): String = fixtureFile().readText()

    private fun fixture(): Bundle = Bundle.parse(fixtureText())

    private fun activeDefinition(): EcuDefinition {
        val fixture = fixture()
        return EcuDefinition(
            id = "bundled-demo",
            family = EcuFamily.RUSEFI,
            name = "demo",
            signature = fixture.iniSignature!!,
            revision = 1,
            provenance = DefinitionProvenance.BUNDLED,
            channels = fixture.channels,
            channelCount = fixture.channels.catalogue.size,
        )
    }

    private fun root(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.entryNames(): List<String> =
        ((this["channels"] as? JsonObject)?.get("entries") as? JsonArray)
            ?.map { it.jsonObject.string("name").orEmpty() }
            .orEmpty()

    private fun newStore(): DocumentStore = DocumentStore(tmp.resolve("library"))

    // -- creation ----------------------------------------------------------------

    @Test
    fun `creating clones the active definition channels block and writes no Baseline`() {
        val store = newStore()
        val definition = activeDefinition()
        val fixture = fixture()

        val created = store.createAuthored("My Phone Dash", definition)

        assertEquals("my-phone-dash", created.id)
        assertEquals("My Phone Dash", created.summary.name)
        assertEquals(1, created.summary.pages)
        assertEquals(0, created.summary.gauges)
        assertEquals(0, created.summary.instances)
        assertEquals(definition.signature, created.signature)
        assertEquals("sensor", created.orientation)

        // The clone is the definition's channels block, decoded equal to the manifest.
        val manifestJson = Json { ignoreUnknownKeys = true; classDiscriminator = "k" }
        val clone = manifestJson.decodeFromString(
            ChannelManifest.serializer(),
            store.channelsFile(created.id).readText(),
        )
        assertEquals(fixture.channels, clone)

        // The definition's source identity travels; no dashboard viewport is borrowed.
        val manifest = root(store.manifestFile(created.id).readText())
        assertEquals(definition.signature, manifest["source"]!!.jsonObject.string("ini_signature"))
        assertNull(manifest["viewport"])
        assertEquals("sensor", manifest.string("orientation"))

        // Documents: one empty page, an empty gauge directory, no Baseline.
        val dash = store.dashDocument(created.id)!!
        assertEquals(2, dash["schema_version"]?.jsonPrimitive?.content?.toInt())
        assertEquals("My Phone Dash", dash.string("name"))
        val pages = dash["pages"]!!.jsonArray
        assertEquals(1, pages.size)
        assertEquals(0, (pages.single().jsonObject["items"] as JsonArray).size)
        assertEquals(0, store.gaugeDocuments(created.id).size)
        assertFalse(store.hasBaseline(created.id))
        assertFalse(store.baselineFile(created.id).exists())
        // The copy is self-contained: the fixture's channels were the manifest used.
        assertEquals(fixture.channels, definition.channels)
    }

    @Test
    fun `the id is a name slug and collides with suffixed ids`() {
        val store = newStore()
        val definition = activeDefinition()

        assertEquals(
            "my-phone-dash",
            store.createAuthored("My Phone Dash", definition).id,
        )
        // A pre-existing directory claims -2, so the next copy must skip it.
        store.entryDir("my-phone-dash-2").mkdirs()
        assertEquals(
            "my-phone-dash-3",
            store.createAuthored("My Phone Dash", definition).id,
        )
        assertEquals(
            "my-phone-dash-4",
            store.createAuthored("My Phone Dash", definition).id,
        )
        // A name with nothing filename-safe left still yields a valid id.
        assertEquals("dashboard", store.createAuthored("!!!", definition).id)
    }

    @Test
    fun `a long name is trimmed to the format's limit`() {
        val store = newStore()
        val definition = activeDefinition()

        val created = store.createAuthored("a".repeat(80), definition)

        assertEquals(64, created.id.length)
        // What the id becomes must pass the reader's own check on export.
        Bundle.parse(store.exportText(created.id, version))
    }

    // -- independence ------------------------------------------------------------

    @Test
    fun `the entry still opens and exports from its own cloned contract`() {
        val store = newStore()
        val definition = activeDefinition()
        val created = store.createAuthored("Orphan", definition)

        // A fresh store over the same root reads the entry without any definition.
        val reopened = DocumentStore(tmp.resolve("library"))
        assertTrue(reopened.hasDocuments(created.id))
        val composed = Bundle.parse(reopened.composeBundle(created.id)!!)
        assertEquals(created.id, composed.dashboardId)
        assertEquals(definition.channels.catalogue, composed.channels.catalogue)

        val exported = Bundle.parse(reopened.exportText(created.id, version))
        assertEquals(created.id, exported.dashboardId)
        assertEquals(0, exported.gaugesJson.size)
        assertEquals(0, exported.channels.entries.size)
        Bundles.validateReferences(exported)
    }

    // -- export ------------------------------------------------------------------

    @Test
    fun `the export carries the clone, the definition signature and the entry's own id`() {
        val store = newStore()
        val definition = activeDefinition()
        val fixture = fixture()
        val created = store.createAuthored("Phone Dash", definition)

        val out = root(store.exportText(created.id, version))
        val definitionChannels = fixture.channels

        assertEquals("gdash", out.string("kind"))
        assertEquals(created.id, out.string("dashboard_id"))
        assertEquals(
            definition.signature,
            out["source"]!!.jsonObject.string("ini_signature"),
        )
        assertEquals("sensor", out.string("orientation"))

        val channels = out["channels"]!!.jsonObject
        assertEquals(
            definitionChannels.catalogue.size,
            (channels["catalogue"] as JsonArray).size,
        )
        assertEquals(definitionChannels.blockSize, channels.string("block_size")!!.toInt())
        assertEquals(
            definitionChannels.byteOrder.name,
            channels.string("byte_order"),
        )
        // A zero-gauge dash reaches nothing, so its closure is empty.
        assertEquals(0, (channels["entries"] as JsonArray).size)
        assertTrue(out.entryNames().isEmpty())

        val parsed = Bundle.parse(out.toString())
        assertEquals(definition.signature, parsed.iniSignature)
        assertEquals(definitionChannels.catalogue, parsed.channels.catalogue)
        assertEquals(definitionChannels.blockSize, parsed.channels.blockSize)
        assertEquals(0, parsed.channels.entries.size)
        Bundles.validateReferences(parsed)
    }

    @Test
    fun `placing a gauge recomputes the closure from the cloned catalogue`() {
        val store = newStore()
        val definition = activeDefinition()
        val created = store.createAuthored("Placed", definition)

        // Painting a gauge writes a document; placing it writes the dash.
        val phoneTach = """
            {"schema_version":2,"id":"phone-tach","name":"Tach",
             "data":{"channel":"RPMValue"},"renderer":{"id":"analog-dial"}}
        """.trimIndent()
        store.gaugeFile(created.id, "phone-tach").writeText(phoneTach)

        val dash = store.dashDocument(created.id)!!
        val page = dash["pages"]!!.jsonArray.single().jsonObject
        val item = JsonObject(
            mapOf(
                "gauge_ref" to JsonPrimitive("phone-tach"),
                "layout" to JsonObject(
                    mapOf(
                        "x" to JsonPrimitive(0.05),
                        "y" to JsonPrimitive(0.05),
                        "w" to JsonPrimitive(0.4),
                        "h" to JsonPrimitive(0.9),
                    ),
                ),
                "z" to JsonPrimitive(1),
            ),
        )
        store.dashFile(created.id).writeText(
            JsonObject(
                dash + (
                    "pages" to JsonArray(
                        listOf(JsonObject(page + ("items" to JsonArray(listOf(item))))),
                    )
                    ),
            ).toString(),
        )

        val out = root(store.exportText(created.id, version))

        assertEquals(1, (out["gauges"] as JsonArray).size)
        assertTrue(
            out.entryNames().any { it.equals("RPMValue", ignoreCase = true) },
            "the placed gauge's channel is in the closure: ${out.entryNames()}",
        )
        Bundles.validateReferences(Bundle.parse(out.toString()))
    }

    // -- the phone's own export is an ordinary bundle ------------------------------

    @Test
    fun `its own export imports cleanly into a fresh library`() {
        val store = newStore()
        val definition = activeDefinition()
        val created = store.createAuthored("Round Trip", definition)
        val text = store.exportText(created.id, version)

        val fresh = DocumentStore(tmp.resolve("elsewhere"))
        val bundle = Bundle.parse(text)
        Bundles.validateReferences(bundle)
        fresh.thaw(bundle, text.toByteArray(Charsets.UTF_8), patchesJson = null)

        assertTrue(fresh.hasDocuments(created.id))
        val summary = fresh.summary(created.id)!!
        assertEquals("Round Trip", summary.name)
        assertEquals(1, summary.pages)
        assertEquals(0, summary.gauges)
        // It gained a Baseline on the way in: it is an imported entry now.
        assertTrue(fresh.hasBaseline(created.id))
        assertTrue(fresh.dashDocument(created.id)!!["pages"] is JsonArray)
    }

    @Test
    fun `the edit surface's document operations are safe on an empty page`() {
        val store = newStore()
        val definition = activeDefinition()
        val created = store.createAuthored("Empty", definition)
        val before = store.dashJson(created.id)

        // A patch for an instance that is not on the page simply does not apply.
        val patched = store.patchDash(
            created.id,
            """{"pages":{"page-main":{"ghost":{"channel":"RPMValue"}}}}""",
        )
        assertEquals(before, patched)
        assertEquals(0, DocumentStore.channelOverridesOf(store.dashDocument(created.id)!!).size)

        // There is no Baseline to reset to; the call is a no-op, not an error.
        assertFalse(store.resetToBaseline(created.id))
        assertNull(store.resetInstance(created.id, "page-main", "ghost"))
        assertEquals(before, store.dashJson(created.id))
    }
}
