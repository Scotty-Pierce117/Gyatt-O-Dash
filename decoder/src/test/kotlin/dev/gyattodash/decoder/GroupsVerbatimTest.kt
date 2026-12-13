package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

/**
 * Dash-level **groups** are a field the decoder deliberately does not model:
 * `Bucket.parse` reads `dash` as raw JSON and hands it to the host, so a newer
 * desktop's `groups` (plus each member instance's `state_style` and `group`)
 * is not something to ignore so much as something to carry. ADR 0004 says the
 * documents travel verbatim, and this proves it on a real group-carrying
 * bundle: import, migration, export and the composed render bundle all keep the
 * groups byte-for-byte in structure.
 *
 * The fixture (`docs/spec/fixtures/groups-demo.gdash`, regenerate with
 * `build-groups-fixture.mjs`) is LibreTune's own groups fixture verbatim — one
 * `coolant` group, four boundaries, three members with per-state style, and a
 * standalone gauge that is not a member.
 */
class GroupsVerbatimTest {

    @TempDir
    lateinit var tmp: File

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("groups-demo.gdash")

    private fun fixtureText(): String = fixtureFile().readText()

    private fun bundle(): Bundle = Bundle.parse(fixtureText())

    private fun sourceDash(): JsonObject =
        Json.parseToJsonElement(fixtureText()).jsonObject["dash"]!!.jsonObject

    private fun newStore(): DocumentStore = DocumentStore(tmp.resolve("library"))

    private fun thawed(): Pair<DocumentStore, Bundle> {
        val store = newStore()
        val bundle = bundle()
        store.thaw(bundle, fixtureFile().readBytes(), patchesJson = null)
        return store to bundle
    }

    private fun root(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonElement)?.jsonPrimitive?.contentOrNull

    // -- the fixture itself -----------------------------------------------------

    @Test
    fun `the group-carrying fixture is a bundle this reader accepts`() {
        val bundle = bundle()
        assertEquals("groups-demo", bundle.dashboardId)
        Bundles.validateReferences(bundle)

        val summary = Bundles.summary(bundle)
        assertEquals(1, summary.pages)
        assertEquals(4, summary.gauges)
        assertEquals(4, summary.instances)

        // The shape the rest of the test leans on: one group, four boundaries,
        // three members, and one gauge that is deliberately not a member.
        val groups = sourceDash()["groups"]!!.jsonArray.map { it.jsonObject }
        assertEquals(1, groups.size)
        val group = groups.single()
        assertEquals("coolant", group.string("id"))
        assertEquals("coolant", group.string("channel"))
        assertEquals(3, group["members"]!!.jsonArray.size)
        for (boundary in listOf("low_crit", "low_warn", "warn", "crit")) {
            assertNotNull(group[boundary], "the fixture group has no $boundary")
        }

        // The phone decodes what the bundle's closure carries (the desktop
        // exporter builds it from the gauges, group members included by their
        // own channel). The group's channel must therefore be one of them, or
        // a member would evaluate against a value nobody polls.
        val decoded = Bundles.channels(bundle)
        assertTrue(
            group.string("channel") in decoded,
            "the group channel is not in the decode set: $decoded",
        )
    }

    // -- import -----------------------------------------------------------------

    @Test
    fun `thaw writes the groups and the per-state style out verbatim`() {
        val (store, bundle) = thawed()
        val dash = store.dashDocument(bundle.dashboardId)!!

        assertEquals(sourceDash()["groups"], dash["groups"])
        assertEquals(
            sourceDash()["pages"],
            dash["pages"],
            "an instance's group membership and state_style must travel untouched",
        )
        assertEquals(4, store.gaugeDocuments(bundle.dashboardId).size)
    }

    // -- migration --------------------------------------------------------------

    @Test
    fun `the legacy migration thaws a group bundle with its groups intact`() {
        val store = newStore()
        store.legacyBundleFile("groups-demo").apply {
            parentFile.mkdirs()
            writeText(fixtureText())
        }

        val report = store.migrateAll()
        assertEquals(listOf("groups-demo"), report.migrated, "skipped: ${report.skipped}")
        assertTrue(!store.legacyBundleFile("groups-demo").exists())

        val dash = store.dashDocument("groups-demo")!!
        assertEquals(sourceDash()["groups"], dash["groups"])
        assertEquals(sourceDash()["pages"], dash["pages"])
    }

    // -- export -----------------------------------------------------------------

    @Test
    fun `an untouched entry exports its groups verbatim`() {
        val (store, bundle) = thawed()
        val text = store.exportText(bundle.dashboardId, "test")
        val exported = root(text)

        assertEquals(sourceDash()["groups"], exported["dash"]!!.jsonObject["groups"])
        assertEquals(sourceDash()["pages"], exported["dash"]!!.jsonObject["pages"])

        // The gauge documents travel too, so a member's `state_style` on the
        // instance and its per-state palette both reach the desktop.
        val gauges = exported["gauges"]!!.jsonArray.map { it.jsonObject }
        assertEquals(4, gauges.size)
        val source = Json.parseToJsonElement(fixtureText()).jsonObject["gauges"]!!.jsonArray
        assertEquals(
            source.map { it.jsonObject.string("id") }.toSet(),
            gauges.map { it.string("id") }.toSet(),
        )

        // A group bundle is still a bundle the reader accepts, and the export
        // reports the fallback-only names it could not resolve (they are not in
        // this INI's catalogue) rather than refusing to write the file. Each
        // fallback is reported once per gauge, case-folded (`clt` covers `CLT`).
        assertEquals("groups-demo", Bundle.parse(text).dashboardId)
        val reported = store.exportBundle(bundle.dashboardId, "test").unresolved
        assertEquals(setOf("clt", "oilPress"), reported.map { it.channel }.toSet())
        assertEquals(4, reported.size, "one report per member gauge: $reported")
    }

    @Test
    fun `a re-import of the export round-trips the groups unchanged`() {
        val (store, bundle) = thawed()
        val first = store.exportText(bundle.dashboardId, "test")

        val second = DocumentStore(tmp.resolve("second"))
        second.thaw(Bundle.parse(first), first.toByteArray(), patchesJson = null)
        val dash = second.dashDocument(bundle.dashboardId)!!
        assertEquals(sourceDash()["groups"], dash["groups"])

        val again = root(second.exportText(bundle.dashboardId, "test"))
        assertEquals(sourceDash()["groups"], again["dash"]!!.jsonObject["groups"])
        assertEquals(sourceDash()["pages"], again["dash"]!!.jsonObject["pages"])
    }

    // -- the host's own read ----------------------------------------------------

    @Test
    fun `the composed bundle the host renders carries the groups`() {
        val (store, bundle) = thawed()
        val composed = root(store.composeBundle(bundle.dashboardId)!!)

        assertEquals(sourceDash()["groups"], composed["dash"]!!.jsonObject["groups"])
        assertEquals(4, (composed["gauges"] as JsonArray).size)
    }
}
