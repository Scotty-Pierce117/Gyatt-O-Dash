package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure thumbnail sizing, stamp freshness and render-queue rules (issue #104). */
class ThumbnailLogicTest {

    @Test
    fun `size preserves landscape, portrait and square frame aspects`() {
        val landscape = ThumbnailRules.sizeFor(19.5 / 9.0)
        assertEquals(480, landscape.width)
        assertEquals(222, landscape.height)

        val portrait = ThumbnailRules.sizeFor(9.0 / 19.5)
        assertEquals(222, portrait.width)
        assertEquals(480, portrait.height)

        val square = ThumbnailRules.sizeFor(1.0)
        assertEquals(ThumbnailSize(480, 480), square)

        val small = ThumbnailRules.sizeFor(2.0, maxEdge = 100)
        assertEquals(ThumbnailSize(100, 50), small)
    }

    @Test
    fun `size falls back to the landscape panel for unusable aspects`() {
        val expected = ThumbnailRules.sizeFor(ThumbnailRules.DEFAULT_ASPECT)
        for (bad in listOf(0.0, -1.5, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals("$bad", expected, ThumbnailRules.sizeFor(bad))
        }
    }

    @Test
    fun `decision reports unavailable when no readable document exists`() {
        assertEquals(
            ThumbnailDecision.Unavailable,
            ThumbnailRules.decision(null, thumbnailExists = true, stampText = "v2:abc"),
        )
        assertEquals(
            ThumbnailDecision.Unavailable,
            ThumbnailRules.decision("  ", thumbnailExists = false, stampText = null),
        )
    }

    @Test
    fun `decision distinguishes missing, unstamped, changed and fresh`() {
        val fp = "a1b2c3"
        assertEquals(
            ThumbnailDecision.Render(ThumbnailReason.Missing),
            ThumbnailRules.decision(fp, thumbnailExists = false, stampText = null),
        )
        assertEquals(
            ThumbnailDecision.Render(ThumbnailReason.Unstamped),
            ThumbnailRules.decision(fp, thumbnailExists = true, stampText = null),
        )
        // Unversioned and stale-version stamps are not trusted.
        assertEquals(
            ThumbnailDecision.Render(ThumbnailReason.Unstamped),
            ThumbnailRules.decision(fp, thumbnailExists = true, stampText = "a1b2c3"),
        )
        assertEquals(
            ThumbnailDecision.Render(ThumbnailReason.Unstamped),
            ThumbnailRules.decision(fp, thumbnailExists = true, stampText = "v1:$fp"),
        )
        assertEquals(
            ThumbnailDecision.Render(ThumbnailReason.Changed),
            ThumbnailRules.decision(fp, thumbnailExists = true, stampText = "v2:other"),
        )
        val fresh = ThumbnailRules.stampFor(fp)
        assertEquals(fp, ThumbnailRules.parseStamp(fresh))
        assertEquals(ThumbnailDecision.Fresh, ThumbnailRules.decision(fp, true, fresh))
    }

    @Test
    fun `queue runs one ticket at a time and drains in order`() {
        val queue = ThumbnailRenderQueue()
        val a = ThumbnailTicket("a", "fp-a")
        val b = ThumbnailTicket("b", "fp-b")
        queue.sync(listOf(a, b))
        assertEquals(listOf(a, b), queue.pendingTickets())

        assertEquals(a, queue.take())
        assertNull("a single worker cannot start a second render", queue.take())
        // Reconciling the same needs while active neither duplicates nor drops b.
        queue.sync(listOf(a, b))
        assertEquals(listOf(b), queue.pendingTickets())

        queue.finish(a, ThumbnailOutcome.Written)
        assertEquals(b, queue.take())
        queue.finish(b, ThumbnailOutcome.Written)
        assertNull(queue.take())
        assertTrue(queue.pendingTickets().isEmpty())
    }

    @Test
    fun `a failed fingerprint is remembered until the documents change`() {
        val queue = ThumbnailRenderQueue()
        val first = ThumbnailTicket("a", "fp-1")
        queue.sync(listOf(first))
        assertEquals(first, queue.take())
        queue.finish(first, ThumbnailOutcome.Failed)
        assertEquals(mapOf("a" to "fp-1"), queue.failedTickets())

        // Same documents: no retry spin.
        queue.sync(listOf(first))
        assertTrue(queue.pendingTickets().isEmpty())
        assertNull(queue.take())

        // Changed documents: a fresh fingerprint retries.
        val changed = ThumbnailTicket("a", "fp-2")
        queue.sync(listOf(changed))
        assertEquals(listOf(changed), queue.pendingTickets())

        // If the entry vanishes, its failure memory is cleared.
        queue.sync(emptyList())
        assertTrue(queue.failedTickets().isEmpty())

        // A fresh library visit explicitly clears failures too.
        queue.sync(listOf(first))
        assertEquals(first, queue.take())
        queue.finish(first, ThumbnailOutcome.Failed)
        queue.clearFailures()
        queue.sync(listOf(first))
        assertEquals(listOf(first), queue.pendingTickets())
    }

    @Test
    fun `a result that raced a document change is requeued for the latest fingerprint`() {
        val queue = ThumbnailRenderQueue()
        val old = ThumbnailTicket("a", "fp-1")
        val newer = ThumbnailTicket("a", "fp-2")
        queue.sync(listOf(old))
        assertEquals(old, queue.take())

        queue.sync(listOf(newer))
        assertEquals(listOf(newer), queue.pendingTickets())

        // The in-flight old render finishes: its frame is stale, so the newer
        // ticket stays queued rather than being dropped.
        queue.finish(old, ThumbnailOutcome.Written)
        assertEquals(newer, queue.take())
        queue.finish(newer, ThumbnailOutcome.Written)
        assertNull(queue.take())
    }

    @Test
    fun `stale renders requeue and pending work for removed entries is dropped`() {
        val queue = ThumbnailRenderQueue()
        val a = ThumbnailTicket("a", "fp-a")
        val b = ThumbnailTicket("b", "fp-b")
        val c = ThumbnailTicket("c", "fp-c")
        queue.sync(listOf(a, b, c))
        assertEquals(a, queue.take())
        queue.sync(listOf(a, c))
        queue.finish(a, ThumbnailOutcome.Stale)
        assertEquals(setOf(a, c), queue.pendingTickets().toSet())
        queue.sync(listOf(c))
        assertEquals(listOf(c), queue.pendingTickets())
    }
}
