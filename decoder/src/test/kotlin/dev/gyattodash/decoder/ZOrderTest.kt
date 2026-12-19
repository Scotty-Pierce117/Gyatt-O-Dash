package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Pure z-order contract: effective `(z, index)` order, block moves and rank normalization. */
class ZOrderTest {

    private fun item(ref: String, z: Int?): JsonObject = JsonObject(
        linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
            "gauge_ref" to JsonPrimitive(ref),
            "layout" to JsonObject(emptyMap()),
        ).also { map ->
            if (z != null) map["z"] = JsonPrimitive(z)
        },
    )

    private fun refs(items: List<JsonObject>): List<String> =
        ZOrder.effectiveOrder(items).map { it["gauge_ref"]!!.let { v -> (v as JsonPrimitive).content } }

    private fun zOf(items: List<JsonObject>): Map<String, Int> =
        items.associate { item ->
            val ref = (item["gauge_ref"] as JsonPrimitive).content
            ref to ((item["z"] as? JsonPrimitive)?.intOrNull ?: 0)
        }

    @Test
    fun `effective order sorts by z then by document item index`() {
        val items = listOf(item("a", 1), item("b", 0), item("c", 1), item("d", null))
        assertEquals(listOf("b", "d", "a", "c"), refs(items))
    }

    @Test
    fun `bring forward moves one step and normalizes all page z values`() {
        val items = listOf(item("a", 0), item("b", 0), item("c", 0))
        val moved = ZOrder.reorder(items, listOf("a"), ZOrderCommand.BringForward)
        assertTrue(moved !== items)
        assertEquals(listOf("b", "a", "c"), refs(moved))
        assertEquals(mapOf("a" to 1, "b" to 0, "c" to 2), zOf(moved))
    }

    @Test
    fun `send backward, front and back move within the effective order`() {
        val items = listOf(
            item("a", 0),
            item("b", 1),
            item("c", 2),
            item("d", 3),
        )
        val backward = ZOrder.reorder(items, listOf("c"), ZOrderCommand.SendBackward)
        assertEquals(listOf("a", "c", "b", "d"), refs(backward))
        assertEquals(mapOf("a" to 0, "b" to 2, "c" to 1, "d" to 3), zOf(backward))

        val front = ZOrder.reorder(items, listOf("b"), ZOrderCommand.BringToFront)
        assertEquals(listOf("a", "c", "d", "b"), refs(front))
        assertEquals(mapOf("a" to 0, "b" to 3, "c" to 1, "d" to 2), zOf(front))

        val back = ZOrder.reorder(items, listOf("c"), ZOrderCommand.SendToBack)
        assertEquals(listOf("c", "a", "b", "d"), refs(back))
        assertEquals(mapOf("a" to 1, "b" to 2, "c" to 0, "d" to 3), zOf(back))
    }

    @Test
    fun `a no-op returns the same list and does not normalize z`() {
        val items = listOf(item("a", 5), item("b", 5), item("c", 5))
        assertSame(items, ZOrder.reorder(items, listOf("c"), ZOrderCommand.BringForward))
        assertSame(items, ZOrder.reorder(items, listOf("a"), ZOrderCommand.SendBackward))
        assertSame(items, ZOrder.reorder(items, listOf("c"), ZOrderCommand.BringToFront))
        assertSame(items, ZOrder.reorder(items, listOf("a"), ZOrderCommand.SendToBack))
        assertFalse(ZOrder.canMove(items, listOf("c"), ZOrderCommand.BringForward))
        assertFalse(ZOrder.canMove(items, emptyList(), ZOrderCommand.BringToFront))
        assertTrue(ZOrder.canMove(items, listOf("b"), ZOrderCommand.BringForward))
    }

    @Test
    fun `multi selection moves as a block preserving relative and remaining order`() {
        val items = listOf(
            item("a", 0),
            item("b", 1),
            item("c", 2),
            item("d", 3),
        )
        val forward = ZOrder.reorder(items, listOf("b", "d"), ZOrderCommand.BringForward)
        assertEquals(listOf("a", "c", "b", "d"), refs(forward))
        assertEquals(mapOf("a" to 0, "b" to 2, "c" to 1, "d" to 3), zOf(forward))
        assertEquals(forward.map { it["z"]!!.let { z -> (z as JsonPrimitive).intOrNull } }, listOf(0, 2, 1, 3))

        val backward = ZOrder.reorder(items, listOf("b", "d"), ZOrderCommand.SendBackward)
        assertEquals(listOf("b", "d", "a", "c"), refs(backward))
        assertEquals(mapOf("a" to 2, "b" to 0, "c" to 3, "d" to 1), zOf(backward))

        val front = ZOrder.reorder(items, listOf("a", "c"), ZOrderCommand.BringToFront)
        assertEquals(listOf("b", "d", "a", "c"), refs(front))
        val back = ZOrder.reorder(items, listOf("b", "d"), ZOrderCommand.SendToBack)
        assertEquals(listOf("b", "d", "a", "c"), refs(back))
    }

    @Test
    fun `ties are selected by ref and moved past their next neighbour`() {
        val items = listOf(item("a", 2), item("b", 2), item("c", 2))
        val moved = ZOrder.reorder(items, listOf("a"), ZOrderCommand.BringForward)
        assertEquals(listOf("b", "a", "c"), refs(moved))
        assertEquals(mapOf("a" to 1, "b" to 0, "c" to 2), zOf(moved))
    }
}
