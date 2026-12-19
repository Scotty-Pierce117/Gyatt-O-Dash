package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Pure gauge-attribute paste contract: document fields only, never identity or layout. */
class GaugeAttributesTest {

    private val source = JsonObject(
        mapOf(
            "schema_version" to JsonPrimitive(2),
            "id" to JsonPrimitive("source-id"),
            "name" to JsonPrimitive("Source name"),
            "data" to JsonObject(mapOf("channel" to JsonPrimitive("map"), "range" to JsonObject(mapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(10))))),
            "renderer" to JsonObject(mapOf("id" to JsonPrimitive("label"))),
            "style" to JsonObject(mapOf("palette" to JsonObject(mapOf("warn" to JsonPrimitive("#ff0000"))))),
            "motion" to JsonObject(mapOf("preset" to JsonPrimitive("smooth"))),
            "assets" to JsonObject(mapOf("images" to JsonArray(listOf(JsonObject(mapOf("id" to JsonPrimitive("img"))))))),
        ),
    )

    private val target = JsonObject(
        mapOf(
            "schema_version" to JsonPrimitive(2),
            "id" to JsonPrimitive("target-id"),
            "name" to JsonPrimitive("Target name"),
            "data" to JsonObject(mapOf("channel" to JsonPrimitive("rpm"))),
            "renderer" to JsonObject(mapOf("id" to JsonPrimitive("digital-readout"))),
            "style" to JsonObject(mapOf("palette" to JsonObject(mapOf("warn" to JsonPrimitive("#00ff00"))))),
            "motion" to JsonObject(mapOf("preset" to JsonPrimitive("snappy"))),
            "assets" to JsonObject(mapOf("images" to JsonArray(emptyList()))),
        ),
    )

    @Test
    fun `All replaces data style motion and assets and keeps identity and renderer`() {
        val result = GaugeAttributes.applyAttributes(target, source, AttributeSubset.All)
        assertEquals("target-id", result["id"]!!.jsonPrimitive.content)
        assertEquals("Target name", result["name"]!!.jsonPrimitive.content)
        assertEquals("digital-readout", result["renderer"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(2, result["schema_version"]!!.jsonPrimitive.content.toInt())
        assertEquals(source["data"], result["data"])
        assertEquals(source["style"], result["style"])
        assertEquals(source["motion"], result["motion"])
        assertEquals(source["assets"], result["assets"])
        assertFalse(result.toString().contains("source-id"))
        assertFalse(result.toString().contains("Source name"))
    }

    @Test
    fun `Look copies style and assets without touching data or motion`() {
        val result = GaugeAttributes.applyAttributes(target, source, AttributeSubset.Look)
        assertEquals(source["style"], result["style"])
        assertEquals(source["assets"], result["assets"])
        assertEquals(target["data"], result["data"])
        assertEquals(target["motion"], result["motion"])
    }

    @Test
    fun `Motion copies only motion and Data copies only data`() {
        val motion = GaugeAttributes.applyAttributes(target, source, AttributeSubset.Motion)
        assertEquals(source["motion"], motion["motion"])
        assertEquals(target["style"], motion["style"])
        assertEquals(target["data"], motion["data"])

        val data = GaugeAttributes.applyAttributes(target, source, AttributeSubset.Data)
        assertEquals(source["data"], data["data"])
        assertEquals(target["style"], data["style"])
        assertEquals(target["motion"], data["motion"])
    }

    @Test
    fun `keys absent from the source are removed so paste is a true replace`() {
        val sparse = JsonObject(
            mapOf(
                "schema_version" to JsonPrimitive(2),
                "id" to JsonPrimitive("sparse"),
                "name" to JsonPrimitive("Sparse"),
                "data" to JsonObject(mapOf("channel" to JsonPrimitive("coolant"), "range" to JsonObject(mapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(1))))),
                "renderer" to JsonObject(mapOf("id" to JsonPrimitive("label"))),
            ),
        )
        val all = GaugeAttributes.applyAttributes(target, sparse, AttributeSubset.All)
        assertEquals(sparse["data"], all["data"])
        assertFalse("style" in all)
        assertFalse("motion" in all)
        assertFalse("assets" in all)
        assertTrue(all["renderer"] is JsonObject)

        val look = GaugeAttributes.applyAttributes(target, sparse, AttributeSubset.Look)
        assertFalse("style" in look)
        assertFalse("assets" in look)
        assertEquals(target["data"], look["data"])
    }
}
