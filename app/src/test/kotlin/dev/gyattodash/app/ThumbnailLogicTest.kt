package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure thumbnail sizing, stamp freshness, render-queue and image-cache
 * decode rules (issues #104, #107).
 */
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
    fun `image cache token changes when the png is replaced`() {
        val original = ThumbnailImageRules.cacheToken("/thumbs/a.png", 1_000L, 500L)
        assertEquals(original, ThumbnailImageRules.cacheToken("/thumbs/a.png", 1_000L, 500L))
        assertTrue(original != ThumbnailImageRules.cacheToken("/thumbs/a.png", 1_001L, 500L))
        assertTrue(original != ThumbnailImageRules.cacheToken("/thumbs/a.png", 1_000L, 501L))
        assertTrue(original != ThumbnailImageRules.cacheToken("/thumbs/b.png", 1_000L, 500L))
    }

    @Test
    fun `decode sample size keeps the decoded longest edge at or above the row box`() {
        // 480px row PNGs: a 100px target decodes at 120px (sample 4), not 60.
        assertEquals(4, ThumbnailImageRules.sampleSize(480, 222, 100))
        assertEquals(8, ThumbnailImageRules.sampleSize(222, 480, 50))
        // Already near/under the target box: full resolution.
        assertEquals(1, ThumbnailImageRules.sampleSize(480, 222, 300))
        assertEquals(1, ThumbnailImageRules.sampleSize(120, 80, 300))
        // Exact power-of-two ratios keep that power of two; non-power-of-two
        // ratios round down to the next lower power of two.
        assertEquals(2, ThumbnailImageRules.sampleSize(480, 222, 200))
        assertEquals(2, ThumbnailImageRules.sampleSize(600, 200, 200))
        // Unusable dimensions or targets never crash the decoder.
        assertEquals(1, ThumbnailImageRules.sampleSize(0, 222, 100))
        assertEquals(1, ThumbnailImageRules.sampleSize(480, -1, 100))
        assertEquals(1, ThumbnailImageRules.sampleSize(480, 222, 0))
        assertEquals(1, ThumbnailImageRules.sampleSize(480, 222, -100))
    }

    @Test
    fun `image cache key separates entry ids and display boxes`() {
        val base = ThumbnailImageRules.cacheKey("dash-a", 176, 100)
        assertEquals(base, ThumbnailImageRules.cacheKey("dash-a", 176, 100))
        assertTrue(base != ThumbnailImageRules.cacheKey("dash-a", 264, 150))
        assertTrue(base != ThumbnailImageRules.cacheKey("dash-a", 176, 150))
        assertTrue(base != ThumbnailImageRules.cacheKey("dash-b", 176, 100))
        // Unusable boxes normalize rather than colliding with an empty key.
        assertEquals(
            ThumbnailImageRules.cacheKey("dash-a", 1, 1),
            ThumbnailImageRules.cacheKey("dash-a", 0, -20),
        )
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
