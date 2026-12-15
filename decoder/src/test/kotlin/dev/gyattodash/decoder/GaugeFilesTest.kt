package dev.gyattodash.decoder

import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The gauge document's own facts (issue #65): the curated starter list, the
 * identity the phone mints, and the placement the add flow centres.
 */
class GaugeFilesTest {

    @Test
    fun `the starter list is the engine's fourteen curated renderers`() {
        // The same list `verify-host.mjs` pins against the vendored
        // GaugeCore.BUILTIN_RENDERERS. Mirroring it here is what keeps the
        // palette's "Start from type" complete.
        assertEquals(
            listOf(
                "analog-dial", "tach", "arc-sweep", "round",
                "h-bar", "v-bar", "segmented-bar", "digital-readout",
                "trend", "histogram", "fuel-meter", "led", "label", "pictogram",
            ),
            GaugeFiles.STARTER_RENDERERS,
        )
        // Every curated renderer has a human label, not its id.
        for (renderer in GaugeFiles.STARTER_RENDERERS) {
            assertTrue(GaugeFiles.starterLabel(renderer) != renderer, renderer)
        }
    }

    @Test
    fun `a starter is a blank valid gauge document with family defaults`() {
        for (renderer in GaugeFiles.STARTER_RENDERERS) {
            val starter = GaugeFiles.starter(renderer) ?: error("$renderer starter")
            assertNull(GaugeFiles.problem(starter), "$renderer starter must be a gauge document")
            assertEquals(2, starter["schema_version"]!!.jsonPrimitive.intOrNull)
            assertEquals(renderer, GaugeFiles.rendererId(starter))
            assertEquals(GaugeFiles.starterLabel(renderer), GaugeFiles.name(starter))
            val data = starter["data"]!!.jsonObject
            assertEquals("", data["channel"]!!.jsonPrimitive.contentOrNull)
            assertEquals(0.0, data["range"]!!.jsonObject["min"]!!.jsonPrimitive.doubleOrNull)
            assertEquals(100.0, data["range"]!!.jsonObject["max"]!!.jsonPrimitive.doubleOrNull)
            // No style/motion partial: the engine's family defaults are the
            // first look, and no field pretends to be authored.
            assertNull(starter["style"])
            assertNull(starter["motion"])
        }
        assertNull(GaugeFiles.starter("not-a-renderer"))
    }

    @Test
    fun `minted ids are ULIDs the desktop validates`() {
        val ids = List(200) { GaugeFiles.newId() }
        assertEquals(ids.size, ids.toSet().size, "ids must be unique")
        for (id in ids) {
            assertEquals(26, id.length, id)
            assertTrue(id.all { it in "0123456789ABCDEFGHJKMNPQRSTVWXYZ" }, id)
            // I, L, O and U are excluded by Crockford base32, and the engine's
            // validator refuses them.
            assertFalse(id.any { it in "ILOU" }, id)
            assertTrue(FILE_ID_PATTERN.matches(id), id)
        }
    }

    @Test
    fun `the centre placement is square, grid-snapped and centred`() {
        val placement = GaugeFiles.centrePlacement()
        assertEquals(0.24, placement.w, 1e-12)
        assertEquals(0.24, placement.h, 1e-12)
        assertEquals(0.38, placement.x, 1e-12)
        assertEquals(0.38, placement.y, 1e-12)
        assertNull(GaugeFiles.placementProblem(placement))
        assertEquals(0.5, placement.x + placement.w / 2, 1e-12)
        assertEquals(0.5, placement.y + placement.h / 2, 1e-12)
        // Every value is one of the 1% page grid's stops.
        for (value in listOf(placement.x, placement.y, placement.w, placement.h)) {
            assertEquals(value, round(value * 100.0) / 100.0, 1e-12)
        }
        // An off-page or sizeless rect is refused by the add path.
        assertNotNull(GaugeFiles.placementProblem(GaugeFiles.Placement(0.9, 0.1, 0.2, 0.2)))
        assertNotNull(GaugeFiles.placementProblem(GaugeFiles.Placement(0.1, 0.1, 0.0, 0.2)))
    }

    @Test
    fun `a dashboard bundle and a torn gauge are refused by name`() {
        val bundle = Json.parseToJsonElement(
            """{"kind":"gdash","format_version":2,"dashboard_id":"x"}""",
        ).jsonObject
        val refused = GaugeFiles.problem(bundle)
        assertNotNull(refused)
        assertTrue(refused.contains("dashboard"), refused)

        val torn = Json.parseToJsonElement("""{"schema_version":2,"id":"x"}""").jsonObject
        assertTrue(GaugeFiles.problem(torn)!!.contains("gauge document"))

        val unsafe = Json.parseToJsonElement(
            """{"schema_version":2,"id":"../x","name":"X","data":{"channel":"","range":{"min":0,"max":1}},"renderer":{"id":"led"}}""",
        ).jsonObject
        assertTrue(GaugeFiles.problem(unsafe)!!.contains("safe document name"))
    }

    @Test
    fun `the export file name is the gauge name and the format extension`() {
        assertEquals("Oil Pressure.ltgauge", GaugeFiles.exportFileName("Oil Pressure"))
        assertEquals("a-b-c.ltgauge", GaugeFiles.exportFileName("a/b:c"))
        assertEquals("gauge.ltgauge", GaugeFiles.exportFileName("   "))
        assertTrue(GaugeFiles.exportFileName("x".repeat(100)).length <= 64 + ".ltgauge".length)
    }

    @Test
    fun `with name and with id keep the document's other fields`() {
        val document = GaugeFiles.starter("digital-readout") ?: error("readout starter")
        val renamed = GaugeFiles.withName(document, "Boost")
        assertEquals("Boost", GaugeFiles.name(renamed))
        assertEquals(GaugeFiles.id(document), GaugeFiles.id(renamed))
        val moved = GaugeFiles.withId(renamed, "01J8DASHTEST00000000000000")
        assertEquals("01J8DASHTEST00000000000000", GaugeFiles.id(moved))
        assertEquals("Boost", GaugeFiles.name(moved))
        assertEquals(2, moved["schema_version"]!!.jsonPrimitive.intOrNull)
    }

    @Test
    fun `an empty object is not a gauge document`() {
        assertNotNull(GaugeFiles.problem(JsonObject(emptyMap())))
        assertNull(GaugeFiles.starter("led")?.let { GaugeFiles.problem(it) })
    }
}
