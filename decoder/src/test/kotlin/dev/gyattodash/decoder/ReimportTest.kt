package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

/**
 * ADR 0004's re-import choice, exercised against real files: the new bundle
 * can become the Baseline while the phone's documents stand (the default),
 * replace the documents (adopt), or land beside them under a derived id
 * (keep both). A re-import never silently replaces anything.
 */
class ReimportTest {

    @TempDir
    lateinit var tmp: File

    private val id = "format-fixture"

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")

    private fun fixtureText(): String = fixtureFile().readText()

    /** A store with the fixture already thawed, as a previous import leaves it. */
    private fun newStore(): DocumentStore {
        val store = DocumentStore(tmp.resolve("library"))
        store.thaw(Bundle.parse(fixtureText()), fixtureFile().readBytes(), patchesJson = null)
        return store
    }

    /** A phone edit, the same shape the edit surface commits. */
    private val channelPatch =
        """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}"""

    /**
     * A later export of the same dashboard: a renamed dash, a renamed tach and
     * the tach moved. Every one of them must travel only when the user adopts.
     */
    private fun reworkedText(name: String = "Re-exported Fixture"): String {
        val root = Json.parseToJsonElement(fixtureText()).jsonObject
        val dash = root.getValue("dash").jsonObject
        val pages = (dash["pages"] as JsonArray).map { element ->
            val page = element.jsonObject
            val items = (page["items"] as JsonArray).map { itemElement ->
                val item = itemElement.jsonObject
                if (item["gauge_ref"]?.jsonPrimitive?.contentOrNull != "fixture-tach") {
                    itemElement
                } else {
                    JsonObject(
                        item + (
                            "layout" to JsonObject(
                                (item["layout"] as JsonObject) + ("x" to JsonPrimitive(0.5)),
                            )
                        ),
                    )
                }
            }
            JsonObject(page + ("items" to JsonArray(items)))
        }
        val gauges = (root["gauges"] as JsonArray).map { gaugeElement ->
            val gauge = gaugeElement.jsonObject
            if (gauge["id"]?.jsonPrimitive?.contentOrNull != "fixture-tach") {
                gaugeElement
            } else {
                JsonObject(gauge + ("name" to JsonPrimitive("$name tach")))
            }
        }
        return JsonObject(
            buildMap {
                putAll(root)
                put(
                    "dash",
                    JsonObject(
                        dash + mapOf(
                            "name" to JsonPrimitive(name),
                            "pages" to JsonArray(pages),
                        ),
                    ),
                )
                put("gauges", JsonArray(gauges))
            },
        ).toString()
    }

    private fun bytesOf(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    private fun File.snapshot(): Map<String, ByteArray> =
        listFiles().orEmpty().associate { it.name to it.readBytes() }

    private fun assertSameBytes(expected: ByteArray, actual: ByteArray, label: String) {
        assertTrue(actual.contentEquals(expected), "$label changed")
    }

    // -- the default: swap the Baseline, keep the documents ---------------------

    @Test
    fun `new baseline leaves the documents byte-identical and swaps only the file`() {
        val store = newStore()
        store.patchDash(id, channelPatch)
        val dashBefore = store.dashFile(id).readBytes()
        val gaugesBefore = store.gaugeDir(id).snapshot()

        val summary = store.reimportNewBaseline(id, reworkedText())

        // The documents are the user's work: not one byte moves.
        assertSameBytes(dashBefore, store.dashFile(id).readBytes(), "the dash document")
        assertEquals(gaugesBefore.keys, store.gaugeDir(id).snapshot().keys)
        gaugesBefore.forEach { (name, bytes) ->
            assertSameBytes(bytes, store.gaugeFile(id, name.removeSuffix(".json")).readBytes(), name)
        }
        // It is the new bundle that became the Baseline, untouched.
        assertSameBytes(bytesOf(reworkedText()), store.baselineFile(id).readBytes(), "the Baseline")
        // The entry's facts stay the standing documents', not the new bundle's.
        assertEquals("Format Fixture", summary.name)
        assertEquals(7, summary.gauges)
        assertTrue(store.dashJson(id)!!.contains("fuelTankLevel"))
        // And the documents have now legitimately moved away from the Baseline,
        // which is what "reset to Baseline" is for.
        assertTrue(store.dashDiffers(id))
    }

    // -- adopt: the new bundle replaces the documents ---------------------------

    @Test
    fun `adopt thaws the new bundle over the documents, discarding edits`() {
        val store = newStore()
        store.patchDash(id, channelPatch)
        // A gauge the phone added has no place in the new bundle.
        store.gaugeFile(id, "phone-added").writeText("""{"id":"phone-added","name":"Mine"}""")

        val summary = store.reimportAdopt(id, reworkedText())
        val incoming = Bundle.parse(reworkedText())

        assertEquals("Re-exported Fixture", summary.name)
        // The documents now equal the new bundle's dash and gauges.
        assertEquals(
            Json.parseToJsonElement(incoming.dashJson!!),
            Json.parseToJsonElement(store.dashJson(id)!!),
        )
        assertEquals(incoming.gaugesJson.size, store.gaugeDocuments(id).size)
        incoming.gaugesJson.forEach { text ->
            val gaugeId = Json.parseToJsonElement(text).jsonObject.getValue("id").jsonPrimitive.content
            assertEquals(
                Json.parseToJsonElement(text),
                Json.parseToJsonElement(store.gaugeFile(id, gaugeId).readText()),
            )
        }
        // The old edits are gone, including the gauge the new version dropped.
        assertFalse(store.dashJson(id)!!.contains("fuelTankLevel"))
        assertFalse(store.gaugeFile(id, "phone-added").exists())
        // The same new bundle is the Baseline, and the documents match it.
        assertSameBytes(bytesOf(reworkedText()), store.baselineFile(id).readBytes(), "the Baseline")
        assertFalse(store.dashDiffers(id))
    }

    // -- keep both: a separate entry under a derived id -------------------------

    @Test
    fun `keep both installs the new bundle beside the original under a derived id`() {
        val store = newStore()
        store.patchDash(id, channelPatch)
        val originalDash = store.dashFile(id).readBytes()
        val originalBaseline = store.baselineFile(id).readBytes()
        val originalGauges = store.gaugeDir(id).snapshot()

        val installed = store.reimportKeepBoth(id, reworkedText())

        assertEquals("format-fixture-2", installed.id)
        assertEquals("Re-exported Fixture", installed.summary.name)

        // The original entry is untouched: documents, Baseline and settings.
        assertSameBytes(originalDash, store.dashFile(id).readBytes(), "the original dash")
        assertSameBytes(originalBaseline, store.baselineFile(id).readBytes(), "the original Baseline")
        assertEquals(originalGauges.keys, store.gaugeDir(id).snapshot().keys)
        assertTrue(store.dashJson(id)!!.contains("fuelTankLevel"))

        // The copy has its own documents and its own Baseline, and that
        // Baseline answers to the copy's id so the two cannot collide again.
        assertTrue(store.hasDocuments(installed.id))
        assertEquals(7, store.gaugeDocuments(installed.id).size)
        assertEquals(
            "Re-exported Fixture",
            store.dashDocument(installed.id)!!.getValue("name").jsonPrimitive.content,
        )
        val copyBaseline = Bundle.parse(store.baselineFile(installed.id).readText())
        assertEquals(installed.id, copyBaseline.dashboardId)
        assertEquals(
            Json.parseToJsonElement(Bundle.parse(reworkedText()).dashJson!!),
            Json.parseToJsonElement(copyBaseline.dashJson!!),
        )
        assertFalse(store.dashDiffers(installed.id))

        // Both render independently, from their own documents.
        assertEquals(
            "Format Fixture",
            Json.parseToJsonElement(store.composeBundle(id)!!).jsonObject
                .getValue("dash").jsonObject.getValue("name").jsonPrimitive.content,
        )
        assertEquals(
            "Re-exported Fixture",
            Json.parseToJsonElement(store.composeBundle(installed.id)!!).jsonObject
                .getValue("dash").jsonObject.getValue("name").jsonPrimitive.content,
        )
        assertNotNull(Bundle.parse(store.composeBundle(installed.id)!!))
    }

    @Test
    fun `keep both skips ids the library already holds`() {
        val store = newStore()

        val first = store.reimportKeepBoth(id, reworkedText("First Copy"))
        assertEquals("format-fixture-2", first.id)

        // An entry already occupies -3; the next copy must not land on it.
        store.entryDir("format-fixture-3").mkdirs()
        val second = store.reimportKeepBoth(id, reworkedText("Second Copy"))
        assertEquals("format-fixture-4", second.id)

        // Each copy kept its own identity and documents.
        assertEquals(installedName(store, first.id), "First Copy")
        assertEquals(installedName(store, second.id), "Second Copy")
        assertFalse(store.hasDocuments("format-fixture-3"))
    }

    private fun installedName(store: DocumentStore, id: String): String =
        store.dashDocument(id)!!.getValue("name").jsonPrimitive.content

    // -- refusing a bundle for another entry ------------------------------------

    @Test
    fun `a re-import refuses a bundle that belongs to another entry`() {
        val store = newStore()
        val before = store.dashFile(id).readBytes()

        assertFailsWith<BundleException> { store.reimportNewBaseline("other-id", fixtureText()) }
        assertFailsWith<BundleException> { store.reimportAdopt("other-id", fixtureText()) }
        assertFailsWith<BundleException> { store.reimportKeepBoth("other-id", fixtureText()) }

        assertFalse(store.hasDocuments("other-id"))
        assertSameBytes(before, store.dashFile(id).readBytes(), "the entry's dash")
    }
}
