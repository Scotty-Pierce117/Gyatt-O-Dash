package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.io.TempDir

/** Adversarial edge cases for z-order ties, legacy z shapes and block moves. */
class ZOrderAdversarialTest {

    @TempDir
    lateinit var tmp: File

    @AfterEach
    fun drainScratchWrites() {
        EditSession.awaitScratchIdle()
    }

    private fun item(ref: String, z: JsonElement?): JsonObject = JsonObject(
        linkedMapOf<String, JsonElement>(
            "gauge_ref" to JsonPrimitive(ref),
            "layout" to JsonObject(emptyMap()),
        ).also { map ->
            if (z != null) map["z"] = z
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
    fun `effective order handles negative legacy decimal string and missing z values`() {
        val items = listOf(
            item("neg", JsonPrimitive(-2)),
            item("string", JsonPrimitive("not-a-number")),
            item("decimal", JsonPrimitive(0.9)),
            item("missing", null),
            item("two", JsonPrimitive(2)),
            item("neg2", JsonPrimitive(-1)),
        )
        // z parses as: neg -2, neg2 -1, string 0, decimal 0 (truncated), missing 0, two 2.
        // Equal z falls back to document item index.
        assertEquals(listOf("neg", "neg2", "string", "decimal", "missing", "two"), refs(items))
    }

    @Test
    fun `a real move normalizes legacy negative and decimal z to non-negative integer ranks`() {
        val items = listOf(
            item("a", JsonPrimitive(-1)),
            item("b", JsonPrimitive(4)),
            item("c", JsonPrimitive(-1)),
            item("d", JsonPrimitive(4)),
        )
        assertEquals(listOf("a", "c", "b", "d"), refs(items))
        val moved = ZOrder.reorder(items, listOf("c"), ZOrderCommand.BringToFront)
        assertEquals(listOf("a", "b", "d", "c"), refs(moved))
        assertEquals(mapOf("a" to 0, "b" to 1, "c" to 3, "d" to 2), zOf(moved))
        for (item in moved) {
            val z = item["z"] as JsonPrimitive
            assertTrue(z.intOrNull != null, "expected an integer z, got ${z.content}")
            assertTrue(z.intOrNull!! >= 0)
            assertEquals(z.intOrNull!!.toString(), z.content)
        }
        // A subsequent command is stable over already-normalized ranks.
        val back = ZOrder.reorder(moved, listOf("c"), ZOrderCommand.SendToBack)
        assertEquals(listOf("c", "a", "b", "d"), refs(back))
        assertEquals(mapOf("a" to 1, "b" to 2, "c" to 0, "d" to 3), zOf(back))
    }

    @Test
    fun `non-contiguous blocks preserve selected and remaining relative order for all four commands`() {
        val items = listOf(
            item("a", JsonPrimitive(0)),
            item("b", JsonPrimitive(1)),
            item("c", JsonPrimitive(2)),
            item("d", JsonPrimitive(3)),
            item("e", JsonPrimitive(4)),
        )
        val forward = ZOrder.reorder(items, listOf("b", "d"), ZOrderCommand.BringForward)
        assertEquals(listOf("a", "c", "b", "d", "e"), refs(forward))
        assertEquals(mapOf("a" to 0, "b" to 2, "c" to 1, "d" to 3, "e" to 4), zOf(forward))

        val backward = ZOrder.reorder(items, listOf("b", "d"), ZOrderCommand.SendBackward)
        assertEquals(listOf("b", "d", "a", "c", "e"), refs(backward))
        assertEquals(mapOf("a" to 2, "b" to 0, "c" to 3, "d" to 1, "e" to 4), zOf(backward))

        val front = ZOrder.reorder(items, listOf("b", "d"), ZOrderCommand.BringToFront)
        assertEquals(listOf("a", "c", "e", "b", "d"), refs(front))
        assertEquals(mapOf("a" to 0, "b" to 3, "c" to 1, "d" to 4, "e" to 2), zOf(front))

        val back = ZOrder.reorder(items, listOf("b", "d"), ZOrderCommand.SendToBack)
        assertEquals(listOf("b", "d", "a", "c", "e"), refs(back))

        assertTrue(ZOrder.canMove(items, listOf("b", "d"), ZOrderCommand.BringForward))
        assertTrue(ZOrder.canMove(items, listOf("b", "d"), ZOrderCommand.SendBackward))
        assertTrue(ZOrder.canMove(items, listOf("b", "d"), ZOrderCommand.BringToFront))
        assertTrue(ZOrder.canMove(items, listOf("b", "d"), ZOrderCommand.SendToBack))
    }

    @Test
    fun `block no-ops return the same list and never renumber ties`() {
        val tied = listOf(item("a", JsonPrimitive(5)), item("b", JsonPrimitive(5)), item("c", JsonPrimitive(5)))
        assertSame(tied, ZOrder.reorder(tied, listOf("a", "b"), ZOrderCommand.SendToBack))
        assertSame(tied, ZOrder.reorder(tied, listOf("b", "c"), ZOrderCommand.BringForward))
        assertSame(tied, ZOrder.reorder(tied, listOf("a", "b"), ZOrderCommand.SendBackward))
        assertSame(tied, ZOrder.reorder(tied, listOf("b", "c"), ZOrderCommand.BringToFront))
        assertSame(tied, ZOrder.reorder(tied, listOf("a", "b", "c"), ZOrderCommand.BringToFront))
        assertSame(tied, ZOrder.reorder(tied, listOf("missing"), ZOrderCommand.SendToBack))
        assertSame(emptyList(), ZOrder.reorder(emptyList(), listOf("a"), ZOrderCommand.BringToFront))
        assertFalse(ZOrder.canMove(tied, emptyList(), ZOrderCommand.BringToFront))
        assertFalse(ZOrder.canMove(tied, listOf("missing"), ZOrderCommand.BringForward))
        assertFalse(ZOrder.canMove(tied, listOf("a", "b"), ZOrderCommand.SendBackward))
    }

    @Test
    fun `z is shared across orientation layouts when reordered in the alternate session`() {
        val store = DocumentStore(File(tmp, "library"))
        val fixture = File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
        store.thaw(Bundle.parse(fixture.readText()), fixture.readBytes(), patchesJson = null)
        val id = "format-fixture"
        val page = "page-main"
        store.openSession(id, "portrait")
        val moved = store.reorderInstances(id, page, listOf("fixture-trim"), ZOrderCommand.BringToFront)
        assertTrue(moved != null)
        assertTrue(store.saveSession(id))
        val committed = Json.parseToJsonElement(store.dashFile(id).readText()).jsonObject
        val items = (committed["pages"] as JsonArray).first().jsonObject["items"] as JsonArray
        val zs = items.associate {
            val obj = it.jsonObject
            (obj["gauge_ref"] as JsonPrimitive).content to
                ((obj["z"] as? JsonPrimitive)?.intOrNull ?: 0)
        }
        assertEquals(setOf(0, 1, 2, 3, 4, 5, 6), zs.values.toSet())
        assertEquals(6, zs["fixture-trim"], "bring to front normalizes the page to 0..n-1")
        val altDash = store.resolvedLayout(id, "portrait", null)!!.dash
        val altItems = (altDash["pages"] as JsonArray).first().jsonObject["items"] as JsonArray
        assertEquals(
            zs,
            altItems.associate {
                val obj = it.jsonObject
                (obj["gauge_ref"] as JsonPrimitive).content to
                    ((obj["z"] as? JsonPrimitive)?.intOrNull ?: 0)
            },
            "both orientation layouts share the item z and order",
        )
        store.discardSession(id)
    }
}
