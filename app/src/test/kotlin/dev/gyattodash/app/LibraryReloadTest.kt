package dev.gyattodash.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** Coalescing, ordering and failure rules for off-main library index reloads (issue #107). */
class LibraryReloadTest {

    private fun entry(id: String, name: String) = LibraryEntry(
        id = id,
        name = name,
        importedAt = "2026-12-18T00:00:00Z",
        pages = 1,
        gauges = 1,
    )

    @Test
    fun `reloader serializes reads and coalesces requests arriving during a read`() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val outcomes = mutableListOf<LibraryReloadOutcome>()
        var reads = 0
        var active = 0
        var maxActive = 0
        val reloader = LibraryEntryReloader(
            read = {
                reads += 1
                active += 1
                maxActive = maxOf(maxActive, active)
                try {
                    if (reads == 1) {
                        firstStarted.complete(Unit)
                        releaseFirst.await()
                    }
                    listOf(entry("e$reads", "E$reads"))
                } finally {
                    active -= 1
                }
            },
            publish = { outcomes += it },
        )
        val worker = launch { reloader.run() }
        val first = async { reloader.reload() }
        firstStarted.await()
        // These two arrive while the first read is suspended: they share one
        // trailing read rather than racing or publishing out of order.
        val second = async(start = CoroutineStart.UNDISPATCHED) { reloader.reload() }
        val third = async(start = CoroutineStart.UNDISPATCHED) { reloader.reload() }
        releaseFirst.complete(Unit)
        val firstOutcome = first.await()
        val secondOutcome = second.await()
        val thirdOutcome = third.await()

        assertEquals(2, reads)
        assertEquals(1, maxActive)
        assertEquals(LibraryReloadOutcome.Loaded(listOf(entry("e1", "E1"))), firstOutcome)
        assertEquals(LibraryReloadOutcome.Loaded(listOf(entry("e2", "E2"))), secondOutcome)
        assertEquals(secondOutcome, thirdOutcome)
        assertEquals(listOf(firstOutcome, secondOutcome), outcomes)
        worker.cancelAndJoin()
    }

    @Test
    fun `failed reload publishes failure and a later read recovers`() = runBlocking {
        var fail = true
        val outcomes = mutableListOf<LibraryReloadOutcome>()
        val reloader = LibraryEntryReloader(
            read = {
                if (fail) error("disk unreadable")
                listOf(entry("ok", "Recovered"))
            },
            publish = { outcomes += it },
        )
        val worker = launch { reloader.run() }
        val first = reloader.reload()
        assertEquals(LibraryReloadOutcome.Failed("disk unreadable"), first)

        fail = false
        val second = reloader.reload()
        assertEquals(
            LibraryReloadOutcome.Loaded(listOf(entry("ok", "Recovered"))),
            second,
        )
        assertEquals(listOf(first, second), outcomes)
        worker.cancelAndJoin()
    }
}
