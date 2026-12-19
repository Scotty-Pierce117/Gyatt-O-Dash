package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Pure attribute-paste edge cases: identity isolation and true-key replacement per subset. */
class GaugeAttributesAdversarialTest {

    private val target = JsonObject(
        mapOf(
            "schema_version" to JsonPrimitive(2),
            "id" to JsonPrimitive("target-id"),
            "name" to JsonPrimitive("Target name"),
            "data" to JsonObject(mapOf("channel" to JsonPrimitive("rpm"))),
            "renderer" to JsonObject(mapOf("id" to JsonPrimitive("digital-readout"))),
            "style" to JsonObject(mapOf("palette" to JsonObject(mapOf("warn" to JsonPrimitive("#00ff00"))))),
            "motion" to JsonObject(mapOf("preset" to JsonPrimitive("snappy"))),
            "assets" to JsonObject(mapOf("images" to kotlinx.serialization.json.JsonArray(emptyList()))),
        ),
    )

    private val hostileIdentity = JsonObject(
        mapOf(
            "schema_version" to JsonPrimitive(99),
            "id" to JsonPrimitive("evil-id"),
            "name" to JsonPrimitive("Evil name"),
            "renderer" to JsonObject(mapOf("id" to JsonPrimitive("evil-renderer"))),
            "data" to JsonObject(mapOf("channel" to JsonPrimitive("map"))),
        ),
    )

    @Test
    fun `identity and renderer fields are never copied from the source in any subset`() {
        for (subset in AttributeSubset.values()) {
            val result = GaugeAttributes.applyAttributes(target, hostileIdentity, subset)
            assertEquals("target-id", result["id"]!!.let { (it as JsonPrimitive).content }, subset.name)
            assertEquals("Target name", result["name"]!!.let { (it as JsonPrimitive).content }, subset.name)
            assertEquals(2, result["schema_version"]!!.let { (it as JsonPrimitive).content.toInt() }, subset.name)
            assertEquals(
                "digital-readout",
                result["renderer"]!!.let { (it as JsonObject)["id"]!! }.let { (it as JsonPrimitive).content },
                subset.name,
            )
            assertFalse(result.toString().contains("evil"), "$subset leaked source identity")
        }
    }

    @Test
    fun `missing source keys remove target keys only for the chosen subset`() {
        val noMotion = JsonObject(target - "motion")
        val motion = GaugeAttributes.applyAttributes(target, noMotion, AttributeSubset.Motion)
        assertFalse("motion" in motion)
        assertEquals(target["style"], motion["style"])
        assertEquals(target["data"], motion["data"])
        assertEquals(target["assets"], motion["assets"])

        val noData = JsonObject(target - "data")
        val data = GaugeAttributes.applyAttributes(target, noData, AttributeSubset.Data)
        assertFalse("data" in data)
        assertEquals(target["style"], data["style"])
        assertEquals(target["motion"], data["motion"])
        assertEquals(target["assets"], data["assets"])
        // The resulting document is no longer a valid gauge document, confirming
        // the pure paste is a replace; callers pasting real gauge snapshots always
        // carry `data`.
        assertTrue(GaugeFiles.problem(data, "data-less") != null)
    }

    @Test
    fun `Look replaces style and assets together while leaving data and motion untouched`() {
        val source = JsonObject(
            mapOf(
                "data" to JsonObject(mapOf("channel" to JsonPrimitive("map"))),
                "style" to JsonObject(mapOf("palette" to JsonObject(mapOf("crit" to JsonPrimitive("#ff0000"))))),
                "motion" to JsonObject(mapOf("preset" to JsonPrimitive("instant"))),
            ),
        )
        val look = GaugeAttributes.applyAttributes(target, source, AttributeSubset.Look)
        assertEquals(source["style"], look["style"])
        assertFalse("assets" in look, "target assets removed because the source carries none in Look")
        assertEquals(target["data"], look["data"])
        assertEquals(target["motion"], look["motion"])
        assertEquals(target["renderer"], look["renderer"])

        val all = GaugeAttributes.applyAttributes(target, source, AttributeSubset.All)
        assertEquals(source["data"], all["data"])
        assertEquals(source["style"], all["style"])
        assertEquals(source["motion"], all["motion"])
        assertFalse("assets" in all)
    }
}
