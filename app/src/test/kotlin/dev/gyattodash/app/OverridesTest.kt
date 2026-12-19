package dev.gyattodash.app

import java.io.File
import dev.gyattodash.decoder.DocumentStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The phone-side edit: sparse while in flight, baked into the entry's dash
 * document when it commits (ADR 0004). The Baseline is what a reset restores
 * from — there is no sidecar file any more.
 */
class OverridesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** Where the store under test actually lives, set by [newStore]. */
    private lateinit var library: File

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun newStore(): LibraryStore {
        library = tmp.newFolder("library")
        return LibraryStore(library)
    }

    private fun imported(store: LibraryStore): LibraryEntry =
        (store.importText(fixtureText()) as ImportResult.Ok).entry

    private fun patchJson(overrides: Overrides): String = overrides.toJson()

    private fun instance(dashText: String, gaugeRef: String): JsonObject =
        DocumentStore.instanceOf(
            Json.parseToJsonElement(dashText).jsonObject,
            "page-main",
            gaugeRef,
        )!!

    @Test
    fun `a committed edit lands in the document, not in a sidecar`() {
        val store = newStore()
        val entry = imported(store)
        val patch = Overrides().with(
            "page-main",
            "fixture-tach",
            InstanceOverride(
                layout = LayoutRect(0.1234, 0.5678, 0.3333, 0.2222),
                channel = "fuelTankLevel",
                motion = MotionOverride("racing"),
            ),
        )

        val dash = store.patchDash(entry.id, patchJson(patch.normalized()))!!

        val item = instance(dash, "fixture-tach")
        val layout = item["layout"]!!.jsonObject
        assertEquals(0.12, layout["x"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.57, layout["y"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.33, layout["w"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.22, layout["h"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals("fuelTankLevel", item.channelOverride())
        assertEquals("racing", item.motionPresetId())
        // The frozen-bundle era's sidecar does not exist in this design.
        assertFalse(library.resolve("${entry.id}.overrides.json").exists())
        // The Baseline is untouched: reset still has something to restore.
        assertTrue(
            library.resolve("${entry.id}.baseline.gdash").readBytes()
                .contentEquals(fixtureText().toByteArray(Charsets.UTF_8)),
        )
        assertTrue(store.dashDiffers(entry.id))
    }

    @Test
    fun `the preview composes in memory and persists nothing`() {
        val store = newStore()
        val entry = imported(store)
        val before = store.dashJson(entry.id)

        val preview = store.patchedDashJson(
            entry.id,
            patchJson(
                Overrides().with(
                    "page-main",
                    "fixture-tach",
                    InstanceOverride(channel = "fuelTankLevel"),
                ),
            ),
        )

        assertTrue(preview!!.contains("fuelTankLevel"))
        assertEquals("the document is unchanged by a preview", before, store.dashJson(entry.id))
        assertFalse(store.dashDiffers(entry.id))
    }

    @Test
    fun `a re-import lets the documents stand`() {
        val store = newStore()
        val entry = imported(store)
        store.patchDash(
            entry.id,
            patchJson(
                Overrides().with("page-main", "fixture-tach", InstanceOverride(channel = "fuelTankLevel")),
            ),
        )

        val prompt = store.importText(fixtureText())
        assertTrue(prompt is ImportResult.NeedsDecision)
        store.resolve((prompt as ImportResult.NeedsDecision).pending, ReimportChoice.KeepEdits)

        // The documents are the phone's work; a re-export does not erase them.
        assertTrue(store.dashJson(entry.id)!!.contains("fuelTankLevel"))
    }

    @Test
    fun `reset to Baseline restores one instance and reset all restores the document`() {
        val store = newStore()
        val entry = imported(store)
        val baselineDash = Json.parseToJsonElement(fixtureText()).jsonObject["dash"]!!.jsonObject
        val baselineItem = DocumentStore.instanceOf(baselineDash, "page-main", "fixture-tach")!!
        val both = Overrides()
            .with("page-main", "fixture-tach", InstanceOverride(channel = "fuelTankLevel"))
            .with("page-main", "fixture-coolant", InstanceOverride(motion = MotionOverride("smooth")))
        store.patchDash(entry.id, patchJson(both))

        // One instance: the Baseline's item is put back, the other edit stands.
        store.resetInstance(entry.id, "page-main", "fixture-tach")
        val afterOne = store.dashJson(entry.id)!!
        assertEquals(baselineItem, instance(afterOne, "fixture-tach"))
        assertEquals("smooth", instance(afterOne, "fixture-coolant").motionPresetId())

        // All of it: the document is the Baseline's again.
        assertTrue(store.resetToBaseline(entry.id))
        assertFalse(store.dashDiffers(entry.id))
        assertEquals(baselineDash, Json.parseToJsonElement(store.dashJson(entry.id)!!))
    }

    @Test
    fun `an unsnapped commit keeps its clean sub-grid rect in the document`() {
        val store = newStore()
        val entry = imported(store)
        val rect = LayoutRect(0.1234, 0.5678, 0.3333, 0.2222)
        val patch = Overrides().with(
            "page-main",
            "fixture-tach",
            InstanceOverride(layout = rect),
        )

        val unsnapped = store.patchDash(
            entry.id,
            patchJson(patch.normalized(snap = false)),
        )!!
        val layout = instance(unsnapped, "fixture-tach")["layout"]!!.jsonObject
        assertEquals(0.1234, layout["x"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.5678, layout["y"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.3333, layout["w"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.2222, layout["h"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)

        // The default (snap on) path still rounds the same patch to the grid.
        val snapped = store.patchDash(entry.id, patchJson(patch.normalized()))!!
        val snappedLayout = instance(snapped, "fixture-tach")["layout"]!!.jsonObject
        assertEquals(0.12, snappedLayout["x"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
    }

    @Test
    fun `only channel edits become decoder overrides`() {
        val overrides = Overrides()
            .with("page-main", "fixture-tach", InstanceOverride(layout = LayoutRect(0.1, 0.1, 0.2, 0.2)))
            .with("page-main", "fixture-coolant", InstanceOverride(channel = "RPMValue"))

        assertEquals(
            listOf("fixture-coolant" to "RPMValue"),
            overrides.channelOverrides().map { it.gauge to it.channel },
        )
    }
}
