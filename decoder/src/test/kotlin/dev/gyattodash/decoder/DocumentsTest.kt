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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

/**
 * The document store behind ADR 0004: a bundle thaws into a `DashFile`
 * document and its `GaugeFile`s, the imported file stays byte-untouched as
 * the Baseline, and the frozen-bundle era's patches bake into the documents.
 *
 * These tests pin the **document-commit primitives** (the paths Save uses and
 * the library's non-edit writes). Since issue #62 the edit surface no longer
 * calls them directly: it buffers through [EditSession], and `EditSessionTest`
 * is the contract for open/edit/save/discard, history and the recovery draft.
 */
class DocumentsTest {

    @TempDir
    lateinit var tmp: File

    private fun fixtureText(): String =
        fixtureFile().readText()

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")

    private fun newStore(): DocumentStore = DocumentStore(tmp.resolve("library"))

    private fun bundle(text: String = fixtureText()): Bundle = Bundle.parse(text)

    private fun patch(vararg pair: Pair<String, Any>): JsonObject {
        // helper for terse patch maps
        return JsonObject(pair.associate { (k, v) ->
            k to when (v) {
                is Number -> kotlinx.serialization.json.JsonPrimitive(v)
                is String -> kotlinx.serialization.json.JsonPrimitive(v)
                is JsonObject -> v
                else -> throw IllegalArgumentException()
            }
        })
    }

    private fun patches(pageId: String, gaugeRef: String, instancePatch: JsonObject): JsonObject =
        JsonObject(
            mapOf(
                "pages" to JsonObject(
                    mapOf(pageId to JsonObject(mapOf(gaugeRef to instancePatch))),
                ),
            ),
        )

    // -- thaw -------------------------------------------------------------------

    @Test
    fun `thaw writes the dash and every gauge as its own document`() {
        val store = newStore()
        val fixture = bundle()

        store.thaw(fixture, fixtureFile().readBytes(), patchesJson = null)

        val id = fixture.dashboardId
        assertTrue(store.dashFile(id).isFile)
        assertEquals(7, store.gaugeDocuments(id).size)
        // One file per gauge, named by the gauge's own id.
        assertTrue(store.gaugeFile(id, "fixture-tach").isFile)
        assertTrue(store.gaugeFile(id, "fixture-wb-fault-lamp").isFile)

        // The documents are exactly the bundle's dash and gauges, verbatim.
        assertEquals(
            Json.parseToJsonElement(fixture.dashJson!!),
            Json.parseToJsonElement(store.dashJson(id)!!),
        )
        assertEquals(fixture.gaugesJson.size, store.gaugeDocuments(id).size)
        store.gaugeDocuments(id).forEach { gauge ->
            val id2 = gauge["id"]!!.jsonPrimitive.content
            val original = fixture.gaugesJson
                .map { Json.parseToJsonElement(it).jsonObject }
                .single { it["id"]!!.jsonPrimitive.content == id2 }
            assertEquals(original, gauge)
        }
    }

    @Test
    fun `the baseline is the imported file, byte untouched`() {
        val store = newStore()
        val fixture = bundle()
        val bytes = fixtureFile().readBytes()

        store.thaw(fixture, bytes, patchesJson = null)

        assertTrue(store.baselineFile(fixture.dashboardId).isFile, "the bundle file itself is the Baseline")
        assertTrue(
            store.baselineFile(fixture.dashboardId).readBytes().contentEquals(bytes),
            "the Baseline is read-only input, not a re-serialization",
        )
        assertFalse(store.legacyBundleFile(fixture.dashboardId).exists())
        assertFalse(store.sidecarFile(fixture.dashboardId).exists())
    }

    @Test
    fun `thaw itself does not validate the closure — import's rules stay import's`() {
        val store = newStore()
        val broken = fixtureText().replaceFirst("\"fixture-tach\"", "\"fixture-missing\"")
        // LibraryStore refuses a bundle with holes before thawing (unchanged
        // validation); thaw only stores what it is given.
        store.thaw(Bundle.parse(broken), broken.toByteArray(), null)
        assertNotNull(store.dashJson(bundle().dashboardId))
    }

    @Test
    fun `thaw refuses a gauge id that is a path, without writing outside the entry`() {
        val store = newStore()
        val fixture = bundle()
        // Constructed directly, as a re-baseline could: the id never went
        // through Bundle.parse, so the store has to hold the line itself.
        val escaping = Bundle(
            formatVersion = fixture.formatVersion,
            minReader = fixture.minReader,
            dashboardId = fixture.dashboardId,
            orientation = fixture.orientation,
            channels = fixture.channels,
            dashJson = fixture.dashJson,
            gaugesJson = listOf("""{"id":"../../escaped","name":"Mine"}"""),
            iniSignature = fixture.iniSignature,
        )

        val error = assertFailsWith<DocumentException> {
            store.thaw(escaping, fixtureFile().readBytes(), null)
        }

        assertTrue(error.message.orEmpty().contains("Gauge id"), error.message.orEmpty())
        assertFalse(File(tmp, "escaped.json").exists())
        assertFalse(File(tmp, "library/escaped.json").exists())
        assertFalse(File(tmp, "library/format-fixture/escaped.json").exists())
    }

    @Test
    fun `a skipped legacy entry says it was not migrated`() {
        val store = newStore()
        installLegacy(store, "format-fixture", fixtureText(), "{ not json")
        val report = store.migrateAll()
        assertEquals(listOf("format-fixture"), report.skipped.map { it.id })

        val blocker = store.editBlocker("format-fixture")

        assertTrue(blocker!!.contains("could not be migrated"), blocker)
        // Viewing is still allowed: the legacy bundle renders.
        assertEquals(fixtureText(), store.composeBundle("format-fixture"))
        // Exporting is not: there are no documents to re-bundle, and the
        // message names the repair instead of failing with a parse surprise.
        val error = assertFailsWith<ExportException> {
            store.exportText("format-fixture", "0.0.1")
        }
        assertTrue(error.message!!.contains("Re-import"), error.message!!)
    }

    @Test
    fun `a healthy entry has no edit blocker, a torn one names the damage`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        assertNull(store.editBlocker(fixture.dashboardId))

        store.dashFile(fixture.dashboardId).writeText("""{"name":""")
        val blocker = store.editBlocker(fixture.dashboardId)
        assertTrue(blocker!!.contains("could not be read"), blocker)
    }

    // -- bake (each override kind lands in the document fields) -----------------

    @Test
    fun `a layout patch becomes the instance's rect`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)

        val result = store.patchedDashJson(
            fixture.dashboardId,
            patches(
                "page-main",
                "fixture-tach",
                patch("layout" to patch("x" to 0.11, "y" to 0.12, "w" to 0.33, "h" to 0.44)),
            ).toString(),
        )!!

        val item = DocumentStore.instanceOf(
            Json.parseToJsonElement(result).jsonObject,
            "page-main",
            "fixture-tach",
        )!!
        val layout = item["layout"]!!.jsonObject
        assertEquals(0.11, layout["x"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.12, layout["y"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.33, layout["w"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.44, layout["h"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        // Other instances keep their authored rect.
        val untouched = DocumentStore.instanceOf(
            Json.parseToJsonElement(result).jsonObject,
            "page-main",
            "fixture-boost",
        )!!
        assertEquals(0.44, untouched["layout"]!!.jsonObject["x"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
    }

    @Test
    fun `a z patch replaces the draw order`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)

        val result = store.patchedDashJson(
            fixture.dashboardId,
            patches("page-main", "fixture-boost", patch("z" to 7)).toString(),
        )!!

        assertEquals(
            7,
            DocumentStore.instanceOf(
                Json.parseToJsonElement(result).jsonObject,
                "page-main",
                "fixture-boost",
            )!!["z"]!!.jsonPrimitive.intOrNull!!,
        )
    }

    @Test
    fun `a channel patch becomes the instance's channel_override`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)

        val result = store.patchedDashJson(
            fixture.dashboardId,
            patches("page-main", "fixture-tach", patch("channel" to "fuelTankLevel")).toString(),
        )!!

        assertEquals(
            "fuelTankLevel",
            DocumentStore.instanceOf(
                Json.parseToJsonElement(result).jsonObject,
                "page-main",
                "fixture-tach",
            )!!["channel_override"]!!.jsonPrimitive.content,
        )
        assertEquals(
            listOf("fixture-tach" to "fuelTankLevel"),
            DocumentStore.channelOverridesOf(Json.parseToJsonElement(result).jsonObject)
                .map { it.gauge to it.channel },
        )
    }

    @Test
    fun `a motion patch becomes the resolved spec fields`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)

        val result = store.patchedDashJson(
            fixture.dashboardId,
            patches("page-main", "fixture-tach", patch("motion" to patch("preset" to "racing"))).toString(),
        )!!

        val motion = DocumentStore.instanceOf(
            Json.parseToJsonElement(result).jsonObject,
            "page-main",
            "fixture-tach",
        )!!["motion_overrides"]!!.jsonObject
        assertEquals("racing", motion["preset"]!!.jsonPrimitive.content)
        assertEquals(900.0, motion["stiffness"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.55, motion["damping_ratio"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.5, motion["fall_scale"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
    }

    @Test
    fun `an unknown preset is not baked`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)

        val result = store.patchedDashJson(
            fixture.dashboardId,
            patches("page-main", "fixture-tach", patch("motion" to patch("preset" to "bogus"))).toString(),
        )!!

        assertNull(
            DocumentStore.instanceOf(
                Json.parseToJsonElement(result).jsonObject,
                "page-main",
                "fixture-tach",
            )!!["motion_overrides"],
        )
    }

    @Test
    fun `a patch for a gauge_ref the document lost does not apply`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)

        val result = store.patchedDashJson(
            fixture.dashboardId,
            patches("page-main", "fixture-gone", patch("channel" to "fuelTankLevel")).toString(),
        )!!

        // Nothing changed: a dropped patch must not leave a hole.
        assertEquals(
            Json.parseToJsonElement(fixture.dashJson!!),
            Json.parseToJsonElement(result),
        )
    }

    @Test
    fun `a patch keyed under a stale page follows the ref to its page`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)

        val result = store.patchedDashJson(
            fixture.dashboardId,
            patches("page-old", "fixture-tach", patch("channel" to "fuelTankLevel")).toString(),
        )!!

        assertEquals(
            "fuelTankLevel",
            DocumentStore.instanceOf(
                Json.parseToJsonElement(result).jsonObject,
                "page-main",
                "fixture-tach",
            )!!["channel_override"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `patchDash persists and patchedDashJson previews without writing`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        val patchText = patches("page-main", "fixture-tach", patch("channel" to "fuelTankLevel")).toString()

        val preview = store.patchedDashJson(fixture.dashboardId, patchText)
        assertEquals(fixture.dashJson, store.dashJson(fixture.dashboardId))
        assertNotNull(preview)

        val committed = store.patchDash(fixture.dashboardId, patchText)
        assertEquals(preview, committed)
        assertEquals(preview, store.dashJson(fixture.dashboardId))
    }

    // -- the dashboard's own name (issue #57) -----------------------------------

    @Test
    fun `rename writes the dash name and leaves the baseline and the rest alone`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        val before = store.dashDocument(fixture.dashboardId)!!
        val baselineBefore = store.baselineFile(fixture.dashboardId).readBytes()

        val stored = store.rename(fixture.dashboardId, "Highway Dash")

        assertEquals("Highway Dash", stored)
        val after = store.dashDocument(fixture.dashboardId)!!
        assertEquals("Highway Dash", after["name"]!!.jsonPrimitive.content)
        // Only the name moved: the pages, items and every other field stand,
        // and the imported Baseline is untouched.
        assertEquals(before["pages"], after["pages"])
        assertEquals(before.keys, after.keys)
        assertTrue(store.baselineFile(fixture.dashboardId).readBytes().contentEquals(baselineBefore))
        // The next read (a rebuilt index, the export) sees the new name.
        assertEquals("Highway Dash", store.summary(fixture.dashboardId)!!.name)
    }

    @Test
    fun `rename answers null for an entry with no dash document`() {
        val store = newStore()
        assertNull(store.rename("never-installed", "Nope"))
    }

    // -- migration --------------------------------------------------------------

    /** A frozen-bundle-era library: the bundle file plus a sidecar. */
    private fun installLegacy(store: DocumentStore, id: String, text: String, sidecar: String?) {
        store.legacyBundleFile(id).parentFile!!.mkdirs()
        store.legacyBundleFile(id).writeText(text)
        sidecar?.let { store.sidecarFile(id).writeText(it) }
    }

    @Test
    fun `migration thaws a legacy pair with its patches baked in`() {
        val store = newStore()
        val sidecar = patches(
            "page-main",
            "fixture-tach",
            patch(
                "layout" to patch("x" to 0.11, "y" to 0.12, "w" to 0.33, "h" to 0.44),
                "z" to 5,
                "channel" to "fuelTankLevel",
                "motion" to patch("preset" to "racing"),
            ),
        ).toString()
        installLegacy(store, "format-fixture", fixtureText(), sidecar)

        val report = store.migrateAll()

        assertEquals(listOf("format-fixture"), report.migrated)
        assertTrue(report.skipped.isEmpty())
        val id = "format-fixture"
        // The patches are in the document now, not in a patch layer.
        val item = DocumentStore.instanceOf(
            Json.parseToJsonElement(store.dashJson(id)!!).jsonObject,
            "page-main",
            "fixture-tach",
        )!!
        assertEquals(0.11, item["layout"]!!.jsonObject["x"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(5, item["z"]!!.jsonPrimitive.intOrNull!!)
        assertEquals("fuelTankLevel", item["channel_override"]!!.jsonPrimitive.content)
        assertEquals("racing", item["motion_overrides"]!!.jsonObject["preset"]!!.jsonPrimitive.content)
        // The old files are gone; the bundle lives on as the Baseline.
        assertFalse(store.legacyBundleFile(id).exists())
        assertFalse(store.sidecarFile(id).exists())
        assertTrue(store.baselineFile(id).readBytes().contentEquals(fixtureFile().readBytes()))
        assertTrue(store.documentsComplete(id, bundle().gaugesJson.map { it.gaugeId() }))
    }

    @Test
    fun `migration without a sidecar thaws the authored document`() {
        val store = newStore()
        installLegacy(store, "format-fixture", fixtureText(), null)

        val report = store.migrateAll()

        assertEquals(listOf("format-fixture"), report.migrated)
        assertEquals(
            Json.parseToJsonElement(bundle().dashJson!!),
            Json.parseToJsonElement(store.dashJson("format-fixture")!!),
        )
    }

    @Test
    fun `migration is idempotent`() {
        val store = newStore()
        installLegacy(store, "format-fixture", fixtureText(), null)

        val first = store.migrateAll()
        val dashAfterFirst = store.dashJson("format-fixture")
        val baselineAfterFirst = store.baselineFile("format-fixture").readBytes()
        val second = store.migrateAll()

        // The second run is a no-op: there is no legacy pair left to migrate.
        assertTrue(first.migrated.contains("format-fixture"))
        assertTrue(second.migrated.isEmpty())
        assertTrue(second.skipped.isEmpty())
        assertEquals(dashAfterFirst, store.dashJson("format-fixture"))
        assertTrue(store.baselineFile("format-fixture").readBytes().contentEquals(baselineAfterFirst))
    }

    @Test
    fun `migration survives an interruption between writing and deleting`() {
        val store = newStore()
        installLegacy(store, "format-fixture", fixtureText(), null)

        // Simulate a crash after the documents landed but before the legacy
        // files were removed: the same state a re-run must clean up.
        store.thaw(bundle(), fixtureFile().readBytes(), null)
        installLegacy(store, "format-fixture", fixtureText(), null)

        val report = store.migrateAll()

        assertTrue(report.migrated.contains("format-fixture"))
        assertFalse(store.legacyBundleFile("format-fixture").exists())
        assertEquals(
            Json.parseToJsonElement(bundle().dashJson!!),
            Json.parseToJsonElement(store.dashJson("format-fixture")!!),
        )
    }

    @Test
    fun `an incomplete document directory is redone, not trusted`() {
        val store = newStore()
        installLegacy(store, "format-fixture", fixtureText(), null)
        // A half-written thaw: the dash landed, a gauge file did not.
        store.entryDir("format-fixture").mkdirs()
        store.dashFile("format-fixture").writeText(bundle().dashJson!!)
        store.gaugeDir("format-fixture").mkdirs()

        val report = store.migrateAll()

        assertTrue(report.migrated.contains("format-fixture"))
        assertTrue(store.documentsComplete("format-fixture", bundle().gaugesJson.map { it.gaugeId() }))
    }

    @Test
    fun `documentsComplete proves readability, not existence`() {
        val store = newStore()
        val fixture = bundle()
        val ids = fixture.gaugesJson.map { it.gaugeId() }
        store.thaw(fixture, fixtureFile().readBytes(), null)
        assertTrue(store.documentsComplete(fixture.dashboardId, ids))

        // A truncated JSON document exists and is a file: that is not enough.
        store.gaugeFile(fixture.dashboardId, "fixture-tach").writeText("""{"id":"fixture-tach","name":""")
        assertFalse(store.documentsComplete(fixture.dashboardId, ids))

        // The same for an empty one.
        store.gaugeFile(fixture.dashboardId, "fixture-tach").writeText("")
        assertFalse(store.documentsComplete(fixture.dashboardId, ids))

        // And the dash is held to the same standard.
        store.gaugeFile(fixture.dashboardId, "fixture-tach")
            .writeText(fixture.gaugesJson.first { it.gaugeId() == "fixture-tach" })
        assertTrue(store.documentsComplete(fixture.dashboardId, ids))
        store.dashFile(fixture.dashboardId).writeText("""{"pages":[""")
        assertFalse(store.documentsComplete(fixture.dashboardId, ids))
    }

    @Test
    fun `a torn gauge document redraws the thaw while the legacy pair exists`() {
        val store = newStore()
        val fixture = bundle()
        installLegacy(store, "format-fixture", fixtureText(), null)
        // A completed thaw whose gauge document was torn afterwards — the state
        // an interrupted disk leaves behind, with the legacy pair still there.
        store.thaw(fixture, fixtureFile().readBytes(), null)
        store.gaugeFile(fixture.dashboardId, "fixture-tach").writeText("""{"id":""")
        installLegacy(store, "format-fixture", fixtureText(), null)

        val report = store.migrateAll()

        // Trusting existence here would delete the legacy pair and leave the
        // entry with a torn document and no way back.
        assertTrue(report.migrated.contains("format-fixture"))
        assertTrue(store.documentsComplete(fixture.dashboardId, fixture.gaugesJson.map { it.gaugeId() }))
        assertFalse(store.legacyBundleFile(fixture.dashboardId).exists())
    }

    @Test
    fun `documentsComplete reads the dash's own placed gauges when none are given`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        assertTrue(store.documentsComplete(fixture.dashboardId))

        // A placed gauge without a readable document is incomplete.
        store.gaugeFile(fixture.dashboardId, "fixture-tach").delete()
        assertFalse(store.documentsComplete(fixture.dashboardId))

        store.gaugeFile(fixture.dashboardId, "fixture-tach")
            .writeText(fixture.gaugesJson.first { it.gaugeId() == "fixture-tach" })
        assertTrue(store.documentsComplete(fixture.dashboardId))

        // A torn document is incomplete even when the dash does not place it:
        // a torn thaw is a torn thaw.
        store.gaugeFile(fixture.dashboardId, "fixture-unplaced")
            .writeText("""{"id":"fixture-unplaced",""")
        assertFalse(store.documentsComplete(fixture.dashboardId))
    }

    @Test
    fun `thaw clears gauge documents the new bundle does not carry`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        store.gaugeFile(fixture.dashboardId, "phone-added")
            .writeText("""{"id":"phone-added","name":"Mine"}""")

        store.thaw(fixture, fixtureFile().readBytes(), null)

        assertFalse(store.gaugeFile(fixture.dashboardId, "phone-added").exists())
        assertEquals(7, store.gaugeDocuments(fixture.dashboardId).size)
    }

    @Test
    fun `a corrupt bundle is left in place with its sidecar`() {
        val store = newStore()
        installLegacy(store, "broken", "{ this is not a bundle", """{"pages":{}}""")
        installLegacy(store, "format-fixture", fixtureText(), null)

        val report = store.migrateAll()

        assertEquals(listOf("format-fixture"), report.migrated)
        assertEquals(listOf("broken"), report.skipped.map { it.id })
        assertTrue(store.legacyBundleFile("broken").exists())
        assertTrue(store.sidecarFile("broken").exists())
        assertFalse(store.hasDocuments("broken"))
    }

    @Test
    fun `a corrupt sidecar is skipped and the legacy pair is never deleted`() {
        val store = newStore()
        installLegacy(store, "format-fixture", fixtureText(), "{ not json")
        val legacyBefore = store.legacyBundleFile("format-fixture").readBytes()

        val report = store.migrateAll()

        // The sidecar is the only copy of the user's pre-migration edits:
        // baking "nothing" and deleting it would silently lose them.
        assertTrue(report.migrated.isEmpty())
        assertEquals(listOf("format-fixture"), report.skipped.map { it.id })
        assertTrue(
            report.skipped.single().reason.contains("override file could not be read"),
            report.skipped.single().reason,
        )
        assertTrue(store.legacyBundleFile("format-fixture").exists())
        assertTrue(store.legacyBundleFile("format-fixture").readBytes().contentEquals(legacyBefore))
        assertEquals("{ not json", store.sidecarFile("format-fixture").readText())
        assertFalse(store.hasDocuments("format-fixture"))
    }

    @Test
    fun `a mismatched legacy dashboard id is skipped instead of re-thawed every launch`() {
        val store = newStore()
        // The file says format-fixture; the bundle says something else. Thawing
        // would land documents under the bundle's id while completeness is
        // checked under the file's, so every launch would re-thaw and wipe the
        // entry's edits.
        val renamed = fixtureText().replaceFirst(
            "\"dashboard_id\": \"format-fixture\"",
            "\"dashboard_id\": \"some-other-dash\"",
        )
        installLegacy(store, "format-fixture", renamed, """{"pages":{}}""")
        val legacyBefore = store.legacyBundleFile("format-fixture").readBytes()

        val first = store.migrateAll()
        val second = store.migrateAll()

        assertEquals(listOf("format-fixture"), first.skipped.map { it.id })
        assertTrue(
            first.skipped.single().reason.contains("some-other-dash"),
            first.skipped.single().reason,
        )
        assertEquals(listOf("format-fixture"), second.skipped.map { it.id })
        assertTrue(store.legacyBundleFile("format-fixture").readBytes().contentEquals(legacyBefore))
        assertTrue(store.sidecarFile("format-fixture").exists())
        assertFalse(store.hasDocuments("format-fixture"))
        assertFalse(store.hasDocuments("some-other-dash"))
    }

    @Test
    fun `a sidecar survives until the standing documents prove they carry it`() {
        val store = newStore()
        val sidecar = patches("page-main", "fixture-tach", patch("channel" to "fuelTankLevel")).toString()
        installLegacy(store, "format-fixture", fixtureText(), sidecar)
        store.migrateAll()

        // A later reset puts the document back on the Baseline while the
        // legacy pair (simulating a lost delete) is still on disk.
        store.resetToBaseline("format-fixture")
        installLegacy(store, "format-fixture", fixtureText(), sidecar)

        val report = store.migrateAll()

        // The documents no longer carry the patch: deleting the sidecar now
        // would destroy the only copy of it.
        assertEquals(listOf("format-fixture"), report.skipped.map { it.id })
        assertTrue(
            report.skipped.single().reason.contains("do not carry"),
            report.skipped.single().reason,
        )
        assertTrue(store.sidecarFile("format-fixture").exists())
        assertTrue(store.legacyBundleFile("format-fixture").exists())
    }

    @Test
    fun `a sidecar is deleted once an interrupted migration has baked it`() {
        val store = newStore()
        val sidecar = patches("page-main", "fixture-tach", patch("channel" to "fuelTankLevel")).toString()
        installLegacy(store, "format-fixture", fixtureText(), sidecar)

        // A first run thaws (bakes the sidecar) but loses the delete step.
        store.thaw(bundle(), fixtureFile().readBytes(), sidecar)
        installLegacy(store, "format-fixture", fixtureText(), sidecar)

        val report = store.migrateAll()

        assertEquals(listOf("format-fixture"), report.migrated)
        assertFalse(store.sidecarFile("format-fixture").exists())
        assertFalse(store.legacyBundleFile("format-fixture").exists())
        assertTrue(store.dashJson("format-fixture")!!.contains("fuelTankLevel"))
    }

    @Test
    fun `the baseline file is never mistaken for a legacy bundle`() {
        val store = newStore()
        installLegacy(store, "format-fixture", fixtureText(), null)
        store.migrateAll()

        val report = store.migrateAll()

        assertTrue(report.migrated.isEmpty())
        assertTrue(store.baselineFile("format-fixture").isFile)
    }

    // -- reset to baseline ------------------------------------------------------

    @Test
    fun `reset all restores the dash document from the baseline`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        store.patchDash(
            fixture.dashboardId,
            patches(
                "page-main",
                "fixture-tach",
                patch(
                    "layout" to patch("x" to 0.11, "y" to 0.12, "w" to 0.33, "h" to 0.44),
                    "channel" to "fuelTankLevel",
                ),
            ).toString(),
        )
        assertTrue(store.dashDiffers(fixture.dashboardId))

        assertTrue(store.resetToBaseline(fixture.dashboardId))

        assertEquals(
            Json.parseToJsonElement(fixture.dashJson!!),
            Json.parseToJsonElement(store.dashJson(fixture.dashboardId)!!),
        )
        assertFalse(store.dashDiffers(fixture.dashboardId))
        // The Baseline file itself is never rewritten by a reset.
        assertTrue(store.baselineFile(fixture.dashboardId).readBytes().contentEquals(fixtureFile().readBytes()))
    }

    @Test
    fun `reset all restores the gauge documents too`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        val tach = store.gaugeFile(fixture.dashboardId, "fixture-tach")
        tach.writeText("""{"id":"fixture-tach","name":"Edited"}""")

        assertTrue(store.resetToBaseline(fixture.dashboardId))

        assertEquals(
            Json.parseToJsonElement(fixture.gaugesJson.first { it.gaugeId() == "fixture-tach" }),
            Json.parseToJsonElement(tach.readText()),
        )
    }

    @Test
    fun `reset all removes gauge documents the baseline does not carry`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        // A gauge the phone added (or one a newer Baseline dropped) that the
        // Baseline knows nothing about.
        store.gaugeFile(fixture.dashboardId, "phone-added")
            .writeText("""{"id":"phone-added","name":"Mine","data":{"channel":"fuelTankLevel"}}""")

        assertTrue(store.resetToBaseline(fixture.dashboardId))

        // The reset restores a complete document set: no orphan left to travel
        // in an export as an unreferenced gauge.
        assertFalse(store.gaugeFile(fixture.dashboardId, "phone-added").exists())
        assertEquals(7, store.gaugeDocuments(fixture.dashboardId).size)
        val exported = store.exportText(fixture.dashboardId, "0.0.1")
        assertFalse(exported.contains("phone-added"))
    }

    @Test
    fun `reset instance restores one item from the baseline`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        store.patchDash(
            fixture.dashboardId,
            patches(
                "page-main",
                "fixture-tach",
                patch(
                    "layout" to patch("x" to 0.11, "y" to 0.12, "w" to 0.33, "h" to 0.44),
                    "channel" to "fuelTankLevel",
                ),
            ).toString(),
        )

        store.resetInstance(fixture.dashboardId, "page-main", "fixture-tach")

        val dash = Json.parseToJsonElement(store.dashJson(fixture.dashboardId)!!).jsonObject
        val item = DocumentStore.instanceOf(dash, "page-main", "fixture-tach")!!
        val baselineItem = DocumentStore.instanceOf(
            Json.parseToJsonElement(fixture.dashJson!!).jsonObject,
            "page-main",
            "fixture-tach",
        )!!
        assertTrue(store.canResetInstance(fixture.dashboardId, "page-main", "fixture-tach"))
        assertEquals(baselineItem, item)
        // A different instance's edit survives a one-instance reset.
        store.patchDash(
            fixture.dashboardId,
            patches("page-main", "fixture-boost", patch("channel" to "fuelTankLevel")).toString(),
        )
        store.resetInstance(fixture.dashboardId, "page-main", "fixture-tach")
        assertTrue(store.dashDiffers(fixture.dashboardId))
    }

    @Test
    fun `reset instance keeps the document when the baseline lacks the instance`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        val before = store.dashJson(fixture.dashboardId)
        assertFalse(store.canResetInstance(fixture.dashboardId, "page-main", "fixture-gone"))

        store.resetInstance(fixture.dashboardId, "page-main", "fixture-gone")

        assertEquals(before, store.dashJson(fixture.dashboardId))
    }

    // -- composition ------------------------------------------------------------

    @Test
    fun `composeBundle serves the baseline envelope with the live documents`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        store.patchDash(
            fixture.dashboardId,
            patches("page-main", "fixture-tach", patch("channel" to "fuelTankLevel")).toString(),
        )

        val composed = store.composeBundle(fixture.dashboardId)!!
        val root = Json.parseToJsonElement(composed).jsonObject

        // The envelope is the Baseline's, untouched.
        assertEquals("gdash", root["kind"]!!.jsonPrimitive.content)
        assertEquals(2, root["format_version"]!!.jsonPrimitive.intOrNull!!)
        assertEquals(fixture.channels, Bundle.parse(composed).channels)
        // The documents are the live ones.
        assertEquals("fuelTankLevel", DocumentStore.instanceOf(
            root["dash"]!!.jsonObject,
            "page-main",
            "fixture-tach",
        )!!["channel_override"]!!.jsonPrimitive.content)
        assertEquals(7, (root["gauges"] as JsonArray).size)
    }

    @Test
    fun `an entry without documents still serves its legacy bundle`() {
        val store = newStore()
        installLegacy(store, "broken", fixtureText(), null)

        assertEquals(fixtureText(), store.composeBundle("broken"))
    }

    @Test
    fun `a torn dash document refuses instead of rendering the baseline`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        // A process death mid-write, without atomic writes: the document is
        // half of a dash, the Baseline is intact.
        store.dashFile(fixture.dashboardId).writeText("""{"name":"Half a dash","pages":[""")

        val error = assertFailsWith<DocumentException> { store.composeBundle(fixture.dashboardId) }

        assertTrue(
            error.message.orEmpty().contains("document could not be read"),
            error.message.orEmpty(),
        )
        // The torn file is the user's data too: it is refused, not replaced.
        assertTrue(store.dashFile(fixture.dashboardId).readText().contains("Half a dash"))
    }

    @Test
    fun `an empty dash document is unreadable, not absent`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        store.dashFile(fixture.dashboardId).writeText("")

        assertFailsWith<DocumentException> { store.composeBundle(fixture.dashboardId) }
    }

    @Test
    fun `a torn baseline refuses at the store boundary`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        store.baselineFile(fixture.dashboardId).writeText("""{"kind":"gdash","format_version":2,"channels":{""")

        val error = assertFailsWith<DocumentException> { store.composeBundle(fixture.dashboardId) }

        assertTrue(
            error.message.orEmpty().contains("Baseline could not be read"),
            error.message.orEmpty(),
        )
    }

    @Test
    fun `a torn gauge document refuses instead of quietly dropping the gauge`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        store.gaugeFile(fixture.dashboardId, "fixture-tach").writeText("")

        val error = assertFailsWith<DocumentException> { store.composeBundle(fixture.dashboardId) }

        assertTrue(
            error.message.orEmpty().contains("fixture-tach.json"),
            error.message.orEmpty(),
        )
    }

    @Test
    fun `a torn gauge document refuses an export by name`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        store.gaugeFile(fixture.dashboardId, "fixture-extra").writeText("""{"id":""")

        val error = assertFailsWith<DocumentException> {
            store.exportText(fixture.dashboardId, "0.0.1")
        }

        assertTrue(
            error.message.orEmpty().contains("fixture-extra.json"),
            error.message.orEmpty(),
        )
    }

    @Test
    fun `composeBundle parses as a bundle the decoder accepts`() {
        val store = newStore()
        store.thaw(bundle(), fixtureFile().readBytes(), patches(
            "page-main",
            "fixture-tach",
            patch("motion" to patch("preset" to "racing")),
        ).toString())

        val parsed = Bundle.parse(store.composeBundle("format-fixture")!!)
        assertEquals("racing", DocumentStore.instanceOf(
            Json.parseToJsonElement(parsed.dashJson!!).jsonObject,
            "page-main",
            "fixture-tach",
        )!!["motion_overrides"]!!.jsonObject["preset"]!!.jsonPrimitive.content)
    }

    // -- the engine's presets, pinned ------------------------------------------

    @Test
    fun `the six feel presets match the vendored engine`() {
        // Source of truth: LibreTune packages/gauge-core/src/motion/presets.ts.
        val expected = mapOf(
            "instant" to mapOf("model" to "instant"),
            "responsive" to mapOf("model" to "ema", "tau_ms" to 45.0),
            "smooth" to mapOf("model" to "ema", "tau_ms" to 160.0),
            "analog" to mapOf(
                "model" to "spring",
                "stiffness" to 300.0,
                "damping_ratio" to 0.9,
                "fall_scale" to 0.7,
            ),
            "heavy" to mapOf(
                "model" to "spring",
                "stiffness" to 90.0,
                "damping_ratio" to 1.0,
                "fall_scale" to 0.8,
            ),
            "racing" to mapOf(
                "model" to "spring",
                "stiffness" to 900.0,
                "damping_ratio" to 0.55,
                "fall_scale" to 0.5,
            ),
        )
        assertEquals(expected.keys, FeelPresets.specs.keys)
        expected.forEach { (id, fields) ->
            val spec = FeelPresets.specs.getValue(id)
            assertEquals(fields.keys, spec.keys.filter { it != "preset" }.toSet())
            fields.forEach { (key, value) ->
                val actual = spec[key]!!.jsonPrimitive
                if (value is String) assertEquals(value, actual.content)
                else assertEquals(value as Double, actual.doubleOrNull!!, 1e-9)
            }
        }
    }

    // -- duplicate and trash primitives (issue #84) -----------------------------

    @Test
    fun `duplicate writes the dash under a new name and re-maps the baseline id`() {
        val store = newStore()
        val fixture = bundle()
        store.thaw(fixture, fixtureFile().readBytes(), null)
        val newId = store.freshIdForName("Copy of Format Fixture")
        assertEquals("copy-of-format-fixture", newId)

        val summary = store.duplicate(fixture.dashboardId, newId, "Copy of Format Fixture")

        assertEquals("Copy of Format Fixture", summary.name)
        assertEquals("Copy of Format Fixture", store.dashDocument(newId)!!["name"]!!.jsonPrimitive.content)
        assertEquals(7, store.gaugeDocumentsChecked(newId).size)
        val baseline = Json.parseToJsonElement(store.baselineFile(newId).readText()).jsonObject
        assertEquals(newId, baseline["dashboard_id"]!!.jsonPrimitive.content)
        assertEquals(
            fixture.dashboardId,
            Json.parseToJsonElement(store.baselineFile(fixture.dashboardId).readText())
                .jsonObject["dashboard_id"]!!.jsonPrimitive.content,
        )
        assertEquals(newId, Bundle.parse(store.composeBundle(newId)!!).dashboardId)
        // The source documents are untouched.
        assertEquals(
            "Format Fixture",
            store.dashDocument(fixture.dashboardId)!!["name"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `quarantine moves live files and restore puts them back until purged`() {
        val store = newStore()
        val fixture = bundle()
        val id = fixture.dashboardId
        store.thaw(fixture, fixtureFile().readBytes(), null)
        val dash = store.dashFile(id).readBytes()
        val baseline = store.baselineFile(id).readBytes()
        val token = store.newTrashToken()

        store.quarantineEntry(id, "{\"note\":\"test\"}", token)
        assertFalse(store.dashFile(id).exists())
        assertFalse(store.baselineFile(id).exists())
        assertFalse(store.isLive(id))
        val q = store.readQuarantined(token)!!
        assertEquals(id, q.id)
        assertEquals("{\"note\":\"test\"}", q.metadata)

        val restored = store.restoreQuarantined(token)
        assertEquals(id, restored.id)
        assertTrue(dash.contentEquals(store.dashFile(id).readBytes()))
        assertTrue(baseline.contentEquals(store.baselineFile(id).readBytes()))
        assertNull(store.readQuarantined(token))

        // Unknown, malformed and already-gone tokens read as absent.
        assertNull(store.readQuarantined("missing"))
        assertNull(store.readQuarantined("../escape"))
        assertFalse(store.purgeQuarantined("missing"))

        // Purging removes a quarantined entry for good.
        val second = store.newTrashToken()
        store.quarantineEntry(id, "{}", second)
        assertTrue(store.purgeQuarantined(second))
        assertFalse(store.isLive(id))
    }

    // -- helpers ----------------------------------------------------------------

    private fun String.gaugeId(): String =
        Json.parseToJsonElement(this).jsonObject["id"]!!.jsonPrimitive.content
}


