package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Factory gauges (issue #68): seeding is fill-missing-only and idempotent,
 * read-only is structural (the `factory/` subdirectory), and Duplicate forks a
 * factory gauge into an editable user entry with a fresh document id.
 */
class FactoryGaugesTest {

    @org.junit.jupiter.api.io.TempDir
    lateinit var tmp: File

    private val json = Json { ignoreUnknownKeys = true }

    private fun document(
        id: String,
        name: String,
        channel: String = "rpm",
        fallbacks: List<String> = listOf("RPM"),
        units: String = "rpm",
        min: Double = 0.0,
        max: Double = 8000.0,
        thresholds: Map<String, Double> = mapOf("warn" to 6500.0, "crit" to 7200.0),
    ): String {
        val data = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        data["channel"] = JsonPrimitive(channel)
        data["fallbacks"] = kotlinx.serialization.json.JsonArray(fallbacks.map(::JsonPrimitive))
        data["units"] = JsonPrimitive(units)
        data["range"] = JsonObject(
            linkedMapOf("min" to JsonPrimitive(min), "max" to JsonPrimitive(max)),
        )
        for (key in listOf("low_crit", "low_warn", "warn", "crit")) {
            thresholds[key]?.let { data[key] = JsonPrimitive(it) }
        }
        val doc = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        doc["schema_version"] = JsonPrimitive(2)
        doc["id"] = JsonPrimitive(id)
        doc["name"] = JsonPrimitive(name)
        doc["data"] = JsonObject(data)
        doc["renderer"] = JsonObject(mapOf("id" to JsonPrimitive("tach")))
        return JsonObject(doc).toString()
    }

    private val tach = document("01J8DASHTACH00000000000001", "Tachometer")
    private val coolant = document(
        id = "01J8DASHCOOL00000000000001",
        name = "Coolant",
        channel = "clt",
        fallbacks = listOf("coolant", "CLT"),
        units = "°F",
        min = 0.0,
        max = 280.0,
        thresholds = mapOf("low_warn" to 160.0, "warn" to 225.0, "crit" to 250.0),
    )

    private fun library(): GaugeLibrary = GaugeLibrary(File(tmp, "gauges"))

    private fun factoryFile(id: String): File = File(tmp, "gauges/factory/$id.json")

    private fun parsed(text: String): JsonObject = json.parseToJsonElement(text).jsonObject

    private fun entryId(outcome: GaugeLibrary.Outcome): GaugeLibrary.Entry =
        (outcome as? GaugeLibrary.Outcome.Ok)?.entry
            ?: error("expected Ok, got ${(outcome as GaugeLibrary.Outcome.Refused).message}")

    private fun refusal(outcome: GaugeLibrary.Outcome): String =
        (outcome as? GaugeLibrary.Outcome.Refused)?.message
            ?: error("expected Refused, got $outcome")

    @Test
    fun `seeding copies assets into the factory directory read-only and is idempotent`() {
        val lib = library()
        val sources = linkedMapOf("factory-tachometer" to tach, "factory-coolant" to coolant)

        val first = lib.seedFactory(sources)
        assertEquals(listOf("factory-tachometer", "factory-coolant"), first.added)
        assertTrue(first.refused.isEmpty())
        assertTrue(factoryFile("factory-tachometer").isFile)
        assertTrue(factoryFile("factory-coolant").isFile)
        // The factory files live in their own subdirectory, never beside user files.
        assertFalse(File(tmp, "gauges/factory-tachometer.json").exists())
        assertEquals(tach, factoryFile("factory-tachometer").readText())

        val entries = lib.entries()
        assertEquals(2, entries.size)
        assertTrue(entries.all { it.readOnly })
        assertEquals(setOf("factory-tachometer", "factory-coolant"), entries.map { it.id }.toSet())
        assertEquals(setOf("Tachometer", "Coolant"), entries.map { it.name }.toSet())
        assertEquals(2, lib.factoryEntries().size)

        // Second run: every file exists, nothing is added or rewritten.
        val before = factoryFile("factory-tachometer").lastModified()
        val second = lib.seedFactory(sources)
        assertTrue(second.added.isEmpty())
        assertTrue(second.refused.isEmpty())
        assertEquals(before, factoryFile("factory-tachometer").lastModified())
        assertEquals(2, lib.entries().size)
    }

    @Test
    fun `re-seeding refills a missing factory file and leaves user copies untouched`() {
        val lib = library()
        val sources = linkedMapOf("factory-tachometer" to tach, "factory-coolant" to coolant)
        lib.seedFactory(sources)

        // A user forks Coolant and tunes their copy (the overwrite keeps the
        // entry's own name and replaces its document data).
        val fork = entryId(lib.duplicate("factory-coolant"))
        assertFalse(fork.readOnly)
        val data = fork.document["data"]!!.jsonObject.let { original ->
            JsonObject(
                original + (
                    "range" to JsonObject(
                        mapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(300)),
                    )
                    ),
            )
        }
        val tuned = JsonObject(fork.document + ("data" to data))
        entryId(lib.save(tuned, "ignored", overwrite = fork.id))
        val userCopyBytes = lib.entryFile(fork.id).readBytes()

        // Delete one factory file to simulate a missing seed.
        assertTrue(factoryFile("factory-tachometer").delete())

        val again = lib.seedFactory(sources)
        assertEquals(listOf("factory-tachometer"), again.added)
        assertTrue(again.refused.isEmpty())
        assertEquals(tach, factoryFile("factory-tachometer").readText())
        // The user's copy was neither overwritten nor re-seeded.
        assertTrue(lib.entryFile(fork.id).readBytes().contentEquals(userCopyBytes))
        assertEquals("Coolant copy", lib.entry(fork.id)!!.name)
        assertFalse(lib.entry(fork.id)!!.readOnly)
        // The untouched factory file keeps its bytes.
        assertEquals(coolant, factoryFile("factory-coolant").readText())
        // The tuned range survived in the user's copy.
        val copyRange = lib.entry(fork.id)!!.document["data"]!!.jsonObject["range"]!!.jsonObject
        assertEquals(300.0, copyRange["max"]!!.jsonPrimitive.doubleOrNull)
    }

    @Test
    fun `a user file with the same id is never overwritten or shadowed`() {
        val lib = library()
        val userFile = File(tmp, "gauges/factory-tachometer.json")
        userFile.parentFile.mkdirs()
        val mine = document("01J8DASHUSERTACH0000000001", "My Tach")
        userFile.writeText(mine)

        val sources = linkedMapOf("factory-tachometer" to tach, "factory-coolant" to coolant)
        val report = lib.seedFactory(sources)

        // The colliding factory id is skipped: no factory file, no overwrite.
        assertEquals(listOf("factory-coolant"), report.added)
        assertFalse(factoryFile("factory-tachometer").exists())
        assertEquals(mine, userFile.readText())
        // The user's entry stays an editable user entry.
        val entry = lib.entry("factory-tachometer")!!
        assertFalse(entry.readOnly)
        assertEquals("My Tach", entry.name)
        // The factory gauge with the colliding id is not visible as factory.
        assertNull(lib.factoryEntryForGauge("01J8DASHTACH00000000000001"))
    }

    @Test
    fun `factory entries refuse rename overwrite and delete`() {
        val lib = library()
        lib.seedFactory(mapOf("factory-tachometer" to tach, "factory-coolant" to coolant))
        val originalBytes = factoryFile("factory-tachometer").readBytes()

        val renameRefusal = refusal(lib.rename("factory-tachometer", "Renamed"))
        assertTrue(renameRefusal.contains("read-only", ignoreCase = true), renameRefusal)
        assertTrue(renameRefusal.contains("Duplicate", ignoreCase = true), renameRefusal)
        assertEquals("Tachometer", lib.entry("factory-tachometer")!!.name)

        val overwriteRefusal = refusal(lib.save(parsed(tach), "x", overwrite = "factory-tachometer"))
        assertTrue(overwriteRefusal.contains("read-only", ignoreCase = true), overwriteRefusal)

        assertFalse(lib.delete("factory-tachometer"))
        assertTrue(factoryFile("factory-tachometer").isFile)
        assertTrue(factoryFile("factory-tachometer").readBytes().contentEquals(originalBytes))
        assertTrue(lib.entry("factory-tachometer")!!.readOnly)
    }

    @Test
    fun `duplicate forks a factory gauge into a fresh editable user entry`() {
        val lib = library()
        lib.seedFactory(mapOf("factory-tachometer" to tach))
        val factory = lib.entry("factory-tachometer")!!

        val fork = entryId(lib.duplicate("factory-tachometer"))

        assertFalse(fork.readOnly)
        assertEquals("tachometer-copy", fork.id)
        assertEquals("Tachometer copy", fork.name)
        // The fork gets its own document id, so it can never be mistaken for
        // the factory gauge (and its placements open editable in the editor).
        assertTrue(GaugeFiles.id(fork.document) != GaugeFiles.id(factory.document))
        assertTrue(lib.isFactoryGauge(GaugeFiles.id(factory.document)!!))
        assertFalse(lib.isFactoryGauge(GaugeFiles.id(fork.document)!!))
        assertNull(lib.factoryEntryForGauge(GaugeFiles.id(fork.document)!!))
        assertEquals(fork.id, lib.entryForGauge(GaugeFiles.id(fork.document)!!)?.id)

        // The fork is a normal user entry: rename and overwrite work.
        val renamed = entryId(lib.rename(fork.id, "My Tach"))
        assertEquals("My Tach", renamed.name)
        val tuned = GaugeFiles.withName(fork.document, "ignored")
        val saved = entryId(lib.save(tuned, "ignored", overwrite = fork.id))
        assertEquals("My Tach", saved.name)
        // The factory entry is still there, untouched and read-only.
        assertEquals("Tachometer", lib.entry("factory-tachometer")!!.name)
        assertTrue(lib.entry("factory-tachometer")!!.readOnly)
        assertTrue(lib.delete(fork.id))
        assertNotNull(lib.entry("factory-tachometer"))
    }

    @Test
    fun `seeding refuses a damaged asset or invalid thresholds and writes nothing`() {
        val lib = library()
        val badThresholds = document(
            id = "01J8DASHBADTHRESH000000001",
            name = "Bad Thresholds",
            thresholds = mapOf("low_warn" to 200.0, "warn" to 150.0),
        )
        val report = lib.seedFactory(
            linkedMapOf(
                "factory-torn" to "{ not json",
                "factory-thresholds" to badThresholds,
                "factory-tachometer" to tach,
            ),
        )

        assertEquals(listOf("factory-tachometer"), report.added)
        assertTrue(report.refused.containsKey("factory-torn"))
        assertTrue(report.refused.containsKey("factory-thresholds"))
        assertTrue(report.refused.getValue("factory-thresholds").contains("ascend"))
        assertFalse(factoryFile("factory-torn").exists())
        assertFalse(factoryFile("factory-thresholds").exists())
        assertEquals(listOf("factory-tachometer"), lib.factoryEntries().map { it.id })
    }

    @Test
    fun `an existing factory file is never rewritten by a later seed`() {
        val lib = library()
        lib.seedFactory(mapOf("factory-tachometer" to tach))
        // Simulate a factory file someone edited (or a newer asset's old file):
        // seeding must leave existing factory files alone.
        val edited = GaugeFiles.withName(parsed(tach), "Edited On Disk")
        factoryFile("factory-tachometer").writeText(edited.toString())

        val report = lib.seedFactory(mapOf("factory-tachometer" to tach))

        assertTrue(report.added.isEmpty())
        assertEquals("Edited On Disk", lib.entry("factory-tachometer")!!.name)
        assertEquals("Edited On Disk", factoryFile("factory-tachometer").let {
            parsed(it.readText())["name"]?.toString()?.trim('"')
        })
    }
}
