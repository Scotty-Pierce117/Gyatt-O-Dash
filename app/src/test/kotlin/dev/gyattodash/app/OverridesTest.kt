package dev.gyattodash.app

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The overrides sidecar: sparse, normalized, pruned against the bundle it
 * belongs to, and never written into the bundle (ADR 0003).
 */
class OverridesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun newStore(): LibraryStore = LibraryStore(tmp.newFolder("library"))

    private fun imported(store: LibraryStore): LibraryEntry =
        (store.importText(fixtureText()) as ImportResult.Ok).entry

    @Test
    fun `an edit round-trips through its own sidecar`() {
        val store = newStore()
        val entry = imported(store)
        val patch = InstanceOverride(
            layout = LayoutRect(0.1234, 0.5678, 0.3333, 0.2222),
            channel = "fuelTankLevel",
            motion = MotionOverride("racing"),
        )

        store.writeOverrides(entry.id, Overrides().with("page-main", "fixture-tach", patch))
        val read = store.overrides(entry.id)

        val layout = read.patch("page-main", "fixture-tach")!!.layout!!
        assertEquals(0.12, layout.x, 1e-9)
        assertEquals(0.57, layout.y, 1e-9)
        assertEquals(0.33, layout.w, 1e-9)
        assertEquals(0.22, layout.h, 1e-9)
        assertEquals("fuelTankLevel", read.patch("page-main", "fixture-tach")!!.channel)
        assertEquals("racing", read.patch("page-main", "fixture-tach")!!.motion?.preset)

        val sidecar = File(store.overridesFile(entry.id).parentFile, "${entry.id}.overrides.json")
        assertTrue("the sidecar is beside the bundle", sidecar.isFile)
        assertEquals(
            "the bundle itself is untouched",
            fixtureText(),
            File(sidecar.parentFile, "${entry.id}.gdash").readText(),
        )
    }

    @Test
    fun `a re-import keeps edits that still have a gauge_ref`() {
        val store = newStore()
        val entry = imported(store)
        val patch = InstanceOverride(channel = "fuelTankLevel")
        store.writeOverrides(entry.id, Overrides().with("page-main", "fixture-tach", patch))

        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)

        assertEquals("fuelTankLevel", store.overrides(entry.id).patch("page-main", "fixture-tach")?.channel)
    }

    @Test
    fun `a re-import prunes a patch whose gauge_ref is gone`() {
        val store = newStore()
        val entry = imported(store)
        val overrides = Overrides()
            .with("page-main", "fixture-tach", InstanceOverride(channel = "fuelTankLevel"))
            .with("page-main", "fixture-coolant", InstanceOverride(channel = "RPMValue"))
        store.writeOverrides(entry.id, overrides)

        assertTrue(store.importText(bundleWithout("fixture-tach")) is ImportResult.Ok)

        val kept = store.overrides(entry.id)
        assertNull("the removed gauge's patch must not survive", kept.patch("page-main", "fixture-tach"))
        assertEquals("RPMValue", kept.patch("page-main", "fixture-coolant")?.channel)
    }

    @Test
    fun `a patch follows its gauge_ref to a renamed page`() {
        val store = newStore()
        val entry = imported(store)
        store.writeOverrides(
            entry.id,
            Overrides().with("page-old", "fixture-tach", InstanceOverride(channel = "fuelTankLevel")),
        )

        assertTrue(store.importText(fixtureText()) is ImportResult.Ok)

        // Same bundle, stale page key: the ref still exists and identifies it.
        assertEquals("fuelTankLevel", store.overrides(entry.id).patch("page-main", "fixture-tach")?.channel)
        assertNull(store.overrides(entry.id).patch("page-old", "fixture-tach"))
    }

    @Test
    fun `reset to bundle removes one instance and reset all removes the file`() {
        val store = newStore()
        val entry = imported(store)
        val both = Overrides()
            .with("page-main", "fixture-tach", InstanceOverride(channel = "fuelTankLevel"))
            .with("page-main", "fixture-coolant", InstanceOverride(motion = MotionOverride("smooth")))
        store.writeOverrides(entry.id, both)

        val one = both.without("page-main", "fixture-tach")
        store.writeOverrides(entry.id, one)
        assertNull(store.overrides(entry.id).patch("page-main", "fixture-tach"))
        assertEquals("smooth", store.overrides(entry.id).patch("page-main", "fixture-coolant")?.motion?.preset)

        store.clearOverrides(entry.id)
        assertFalse(store.overridesFile(entry.id).exists())
        assertEquals(Overrides.EMPTY, store.overrides(entry.id))
    }

    @Test
    fun `only channel patches become decoder overrides`() {
        val overrides = Overrides()
            .with("page-main", "fixture-tach", InstanceOverride(layout = LayoutRect(0.1, 0.1, 0.2, 0.2)))
            .with("page-main", "fixture-coolant", InstanceOverride(channel = "RPMValue"))

        assertEquals(
            listOf("fixture-coolant" to "RPMValue"),
            overrides.channelOverrides().map { it.gauge to it.channel },
        )
    }

    /** The bundle with one gauge and every instance of it removed. */
    private fun bundleWithout(gaugeRef: String): String {
        val root = Json.parseToJsonElement(fixtureText()).jsonObject
        val gauges = JsonArray(
            root.getValue("gauges").jsonArray.filter {
                it.jsonObject["id"]?.jsonPrimitive?.contentOrNull != gaugeRef
            },
        )
        val dash = root.getValue("dash").jsonObject
        val pages = JsonArray(
            dash.getValue("pages").jsonArray.map { page ->
                val obj = page.jsonObject
                val items = JsonArray(
                    obj.getValue("items").jsonArray.filter {
                        it.jsonObject["gauge_ref"]?.jsonPrimitive?.contentOrNull != gaugeRef
                    },
                )
                JsonObject(obj + ("items" to items))
            },
        )
        val next = JsonObject(
            root + mapOf("gauges" to gauges, "dash" to JsonObject(dash + ("pages" to pages))),
        )
        return next.toString()
    }
}
