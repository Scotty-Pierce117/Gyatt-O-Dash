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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The staging lifecycle for whole-dashboard authoring (issue #73) at the file
 * seam: staging writes the pasted documents and clones the active ECU
 * definition's channels, accept promotes them under a collision-free slug,
 * discard deletes them, and the orphan sweep clears a crashed preview.
 */
class StagedPasteTest {

    @org.junit.jupiter.api.io.TempDir
    lateinit var tmp: File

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

    private fun newStore(): DocumentStore = DocumentStore(tmp.resolve("library"))

    private fun pastedBundle(orientation: String? = "portrait", viewportAspect: Double? = 1.5): String {
        val viewport = viewportAspect?.let {
            ""","viewport":{"aspect":$it,"safe_insets":{"top":0,"right":0,"bottom":0,"left":0}}"""
        } ?: ""
        val orientationField = orientation?.let { ""","orientation":"$it"""" } ?: ""
        return """
            {
              "kind":"gdash","format_version":2,"min_reader":2,"dashboard_id":"ignored",
              "dash":{
                "schema_version":2,"name":"Pasted Cruiser",
                "pages":[{"id":"main","name":"Main","items":[
                  {"gauge_ref":"g1","layout":{"x":0.1,"y":0.1,"w":0.4,"h":0.4}}
                ]}]
              },
              "gauges":[
                {"schema_version":2,"id":"g1","name":"Oil","data":{"channel":"oilPressure",
                 "range":{"min":0,"max":120}},"renderer":{"id":"analog-dial"}}
              ],
              "channels":{}
              $orientationField
              $viewport
            }
        """.trimIndent()
    }

    private fun parsed(text: String = pastedBundle()): PastedDashboard {
        val check = PastedDashboards.validate(text)
        assertTrue(check is PastedDashboards.Check.Ok, "expected valid, got $check")
        return (check as PastedDashboards.Check.Ok).dashboard
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    @Test
    fun `staging writes pasted documents and clones the active definition channels and source`() {
        val store = newStore()
        val definition = activeDefinition()
        val stagedId = store.newStagedId()
        val staged = store.stagePasted(stagedId, parsed(), definition)

        assertEquals(stagedId, staged.stagedId)
        assertEquals("Pasted Cruiser", staged.summary.name)
        assertEquals(1, staged.summary.pages)
        assertEquals(1, staged.summary.gauges)
        assertEquals(1, staged.summary.instances)
        assertEquals(definition.signature, staged.signature)
        // The pasted bundle's own orientation/viewport win over the defaults.
        assertEquals("portrait", staged.orientation)

        val stagedDir = store.stagedEntryDir(stagedId)
        assertTrue(File(stagedDir, "dash.json").isFile)
        assertTrue(File(stagedDir, "channels.json").isFile)
        assertTrue(File(stagedDir, "manifest.json").isFile)
        assertEquals(1, File(stagedDir, "gauges").listFiles()!!.size)
        assertTrue(File(stagedDir, "gauges/g1.json").isFile)

        // The channels block is the definition's manifest decoded equal.
        val manifestJson = Json { ignoreUnknownKeys = true; classDiscriminator = "k" }
        val clone = manifestJson.decodeFromString(
            ChannelManifest.serializer(),
            File(stagedDir, "channels.json").readText(),
        )
        assertEquals(activeDefinition().channels, clone)
        val manifest = root(File(stagedDir, "manifest.json").readText())
        assertEquals(1.5, manifest["viewport"]!!.jsonObject["aspect"]!!.jsonPrimitive.content.toDouble())
        assertEquals("portrait", manifest.string("orientation"))
        assertEquals(
            definition.signature,
            manifest["source"]!!.jsonObject.string("ini_signature"),
        )
        assertTrue(store.isStaged(stagedId))
    }

    @Test
    fun `staging defaults missing orientation and viewport to sensor and the phone frame`() {
        val store = newStore()
        val definition = activeDefinition()
        val stagedId = store.newStagedId()
        val staged = store.stagePasted(
            stagedId,
            parsed(pastedBundle(orientation = null, viewportAspect = null)),
            definition,
        )
        assertEquals("sensor", staged.orientation)
        val manifest = root(File(store.stagedEntryDir(stagedId), "manifest.json").readText())
        assertNull(manifest["viewport"])
        assertEquals("sensor", manifest.string("orientation"))

        val accepted = store.acceptStaged(stagedId)
        val exported = Bundle.parse(store.exportText(accepted.id, "0.5.12"))
        assertEquals("sensor", exported.orientation)
        assertEquals(Frames.LANDSCAPE, store.frameAspect(accepted.id), 1e-9)
    }

    @Test
    fun `accept promotes the staged set under a slug and removes staging`() {
        val store = newStore()
        val definition = activeDefinition()
        val stagedId = store.newStagedId()
        store.stagePasted(stagedId, parsed(), definition)

        val accepted = store.acceptStaged(stagedId)
        assertEquals("pasted-cruiser", accepted.id)
        assertEquals("Pasted Cruiser", accepted.summary.name)
        assertEquals("portrait", accepted.orientation)
        assertEquals(definition.signature, accepted.signature)
        assertFalse(store.isStaged(stagedId))
        assertFalse(store.stagedEntryDir(stagedId).exists())
        assertTrue(store.hasDocuments(accepted.id))
        assertTrue(store.channelsFile(accepted.id).isFile)
        assertTrue(store.manifestFile(accepted.id).isFile)
        assertFalse(store.hasBaseline(accepted.id))
        assertEquals(1, store.gaugeDocuments(accepted.id).size)
        assertEquals("Pasted Cruiser", store.summary(accepted.id)!!.name)

        // A second accept collides on the slug and suffixes -2.
        val second = store.newStagedId()
        store.stagePasted(second, parsed(), definition)
        assertEquals("pasted-cruiser-2", store.acceptStaged(second).id)
    }

    @Test
    fun `accept applies an optional name override to the dash document and entry slug`() {
        val store = newStore()
        val definition = activeDefinition()
        val stagedId = store.newStagedId()
        store.stagePasted(stagedId, parsed(), definition)

        val accepted = store.acceptStaged(stagedId, "  Track Monster  ")
        assertEquals("track-monster", accepted.id)
        assertEquals("Track Monster", accepted.summary.name)
        assertEquals("Track Monster", store.summary(accepted.id)!!.name)
        val dash = store.dashDocument(accepted.id)!!
        assertEquals("Track Monster", dash.string("name"))
        assertEquals(1, store.gaugeDocuments(accepted.id).size)
        assertEquals(definition.signature, accepted.signature)
        assertFalse(store.isStaged(stagedId))

        // A blank override falls back to the dashboard document's own name.
        val second = store.newStagedId()
        store.stagePasted(second, parsed(), definition)
        val defaulted = store.acceptStaged(second, "   ")
        assertEquals("pasted-cruiser", defaulted.id)
        assertEquals("Pasted Cruiser", defaulted.summary.name)
    }

    @Test
    fun `discard deletes the staged files and sweep clears orphans`() {
        val store = newStore()
        val definition = activeDefinition()
        val stagedId = store.newStagedId()
        store.stagePasted(stagedId, parsed(), definition)
        assertTrue(store.isStaged(stagedId))

        assertTrue(store.discardStaged(stagedId))
        assertFalse(store.stagedEntryDir(stagedId).exists())
        assertFalse(store.isStaged(stagedId))

        val orphan = store.newStagedId()
        store.stagePasted(orphan, parsed(), definition)
        assertEquals(1, store.sweepStaging())
        assertFalse(store.stagedEntryDir(orphan).exists())
        assertFalse(store.isStaged(orphan))
    }

    @Test
    fun `the same gauge on two pages stages and accepts as two instances`() {
        val store = newStore()
        val definition = activeDefinition()
        val sharedGaugeText = """
            {
              "kind":"gdash","format_version":2,"min_reader":2,"dashboard_id":"ignored",
              "dash":{
                "schema_version":2,"name":"Shared Gauge Dash",
                "pages":[
                  {"id":"main","name":"Main","items":[
                    {"gauge_ref":"g1","layout":{"x":0.1,"y":0.1,"w":0.4,"h":0.4}}
                  ]},
                  {"id":"second","name":"Second","items":[
                    {"gauge_ref":"g1","layout":{"x":0.1,"y":0.1,"w":0.4,"h":0.4}}
                  ]}
                ]
              },
              "gauges":[
                {"schema_version":2,"id":"g1","name":"Oil","data":{"channel":"oilPressure",
                 "range":{"min":0,"max":120}},"renderer":{"id":"analog-dial"}}
              ],
              "channels":{}
            }
        """.trimIndent()
        val stagedId = store.newStagedId()
        val staged = store.stagePasted(stagedId, parsed(sharedGaugeText), definition)
        assertEquals(1, staged.summary.gauges)
        assertEquals(2, staged.summary.instances)
        assertEquals(2, staged.summary.pages)

        val accepted = store.acceptStaged(stagedId)
        assertEquals("shared-gauge-dash", accepted.id)
        assertEquals(1, accepted.summary.gauges)
        assertEquals(2, accepted.summary.instances)
        assertEquals(1, store.gaugeDocuments(accepted.id).size)
    }

    @Test
    fun `a failed staging write removes its own directory`() {
        val store = newStore()
        val definition = activeDefinition()
        val stagedId = store.newStagedId()
        val brokenDash = root(pastedBundle()).let { root ->
            // Valid to construct, but the gauge has no id so staging fails mid-write.
            val badGauge = JsonObject(mapOf("schema_version" to JsonPrimitive(2)))
            PastedDashboard(
                dash = root["dash"]!!.jsonObject,
                gauges = listOf(badGauge),
                viewport = null,
                orientation = null,
                name = "Broken",
            )
        }
        assertFailsWith<Exception> {
            store.stagePasted(stagedId, brokenDash, definition)
        }
        assertFalse(store.stagedEntryDir(stagedId).exists())
    }
}
