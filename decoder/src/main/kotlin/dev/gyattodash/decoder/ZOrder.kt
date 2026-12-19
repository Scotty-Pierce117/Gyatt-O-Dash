package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** The four z-order commands the edit bubble offers for a selection. */
enum class ZOrderCommand { BringForward, SendBackward, BringToFront, SendToBack }

/**
 * Pure draw-order math for one page's `items[]`.
 *
 * The effective order is `(z, document item index)` ascending, matching the
 * host's CSS painting and the overlay's hit-test: higher `z` is on top and
 * equal `z` falls back to the later item in `items[]`. A selection is treated
 * as one block in that effective order: Bring forward / Send backward moves
 * the block one unselected item, Bring to front / Send to back moves it to the
 * end, and the relative order inside the selection and among the remaining
 * items is preserved.
 *
 * Every effective reorder renumbers every item on the page to ranks
 * `0..(n-1)` — non-negative integers with no ties, the shape LibreTune's
 * `u32` `z` accepts. A command that would not change the effective order
 * returns the original list untouched (no renumbering, no history).
 */
object ZOrder {

    /** Items in effective bottom-to-top draw order. */
    fun effectiveOrder(items: List<JsonObject>): List<JsonObject> {
        val indices = effectiveIndices(items)
        return indices.map { items[it] }
    }

    /** Whether [command] would change the page's effective order for [refs]. */
    fun canMove(
        items: List<JsonObject>,
        refs: Collection<String>,
        command: ZOrderCommand,
    ): Boolean {
        if (refs.isEmpty()) return false
        return reorder(items, refs, command) !== items
    }

    /**
     * Applies [command] to the items whose `gauge_ref` is in [refs]. Returns
     * the same list instance when the command is a no-op; otherwise returns a
     * new list (same item order) whose z values are normalized to `0..(n-1)`.
     */
    fun reorder(
        items: List<JsonObject>,
        refs: Collection<String>,
        command: ZOrderCommand,
    ): List<JsonObject> {
        if (items.isEmpty() || refs.isEmpty()) return items
        val selected = refs.toSet()
        val order = effectiveIndices(items)
        fun isSelected(index: Int): Boolean =
            (items[index]["gauge_ref"] as? JsonPrimitive)?.contentOrNull in selected

        val selectedIndices = order.filter(::isSelected)
        if (selectedIndices.isEmpty()) return items
        val unselectedIndices = order.filterNot(::isSelected)
        val firstSelectedPosition = order.indexOfFirst(::isSelected)
        // Every position before the first selected item is unselected, so this
        // is the number of unselected items currently below the block.
        val base = firstSelectedPosition
        val targetIndex = when (command) {
            ZOrderCommand.BringForward -> minOf(base + 1, unselectedIndices.size)
            ZOrderCommand.SendBackward -> maxOf(base - 1, 0)
            ZOrderCommand.BringToFront -> unselectedIndices.size
            ZOrderCommand.SendToBack -> 0
        }
        val targetOrder = unselectedIndices.take(targetIndex) +
            selectedIndices +
            unselectedIndices.drop(targetIndex)
        if (targetOrder == order) return items
        val rank = IntArray(items.size)
        targetOrder.forEachIndexed { position, itemIndex -> rank[itemIndex] = position }
        return items.mapIndexed { index, item ->
            JsonObject(item + ("z" to JsonPrimitive(rank[index])))
        }
    }

    private fun effectiveIndices(items: List<JsonObject>): List<Int> =
        items.indices.sortedWith(compareBy({ zOf(items[it]) }, { it }))

    /** One item's draw order: a non-negative integer, defaulting missing/bad values to 0. */
    fun zOf(item: JsonObject): Int {
        val primitive = item["z"] as? JsonPrimitive ?: return 0
        return primitive.intOrNull ?: primitive.doubleOrNull?.toInt() ?: 0
    }
}
