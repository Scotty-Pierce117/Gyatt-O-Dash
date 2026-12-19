package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Pure naming and placement helpers shared by Duplicate and Paste. */
class InstanceCopiesTest {

    @Test
    fun `copy names step from copy to copy 2 avoiding names already in the dashboard`() {
        assertEquals("Tach copy", InstanceCopies.copyName("Tach", emptySet()))
        assertEquals("Tach copy 2", InstanceCopies.copyName("Tach", setOf("tach copy")))
        assertEquals("Tach copy 3", InstanceCopies.copyName("Tach", setOf("Tach copy", "TACH COPY 2")))
        assertEquals("Gauge copy", InstanceCopies.copyName("   ", emptySet()))
    }

    @Test
    fun `copy names stay within the gauge name cap`() {
        val base = "x".repeat(80)
        val name = InstanceCopies.copyName(base, emptySet())
        assertEquals(GaugeFiles.MAX_NAME_LENGTH, name.length)
        assertTrue(name.endsWith(" copy"))
    }

    @Test
    fun `offset placement is grid snapped and clamped fully inside the frame`() {
        val rect = OrientationLayouts.rectJson(0.02, 0.10, 0.30, 0.20)
        val moved = InstanceCopies.offsetLayout(rect)
        assertEquals(0.05, moved["x"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.13, moved["y"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.30, moved["w"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.20, moved["h"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)

        val edge = InstanceCopies.offsetLayout(OrientationLayouts.rectJson(0.68, 0.88, 0.30, 0.15))
        assertEquals(0.70, edge["x"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(0.85, edge["y"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)

        val offGrid = InstanceCopies.offsetLayout(
            JsonObject(
                mapOf(
                    "x" to JsonPrimitive(0.334),
                    "y" to JsonPrimitive(0.111),
                    "w" to JsonPrimitive(0.247),
                    "h" to JsonPrimitive(0.197),
                ),
            ),
        )
        for (field in listOf("x", "y", "w", "h")) {
            val value = offGrid[field]!!.jsonPrimitive.doubleOrNull!!
            assertEquals(0.0, value * 100.0 - kotlin.math.round(value * 100.0), 1e-6, "$field is not on the 1% grid")
        }
        assertTrue(offGrid["x"]!!.jsonPrimitive.doubleOrNull!! + offGrid["w"]!!.jsonPrimitive.doubleOrNull!! <= 1.0 + 1e-9)
    }
}
