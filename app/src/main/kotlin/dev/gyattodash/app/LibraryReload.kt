package dev.gyattodash.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel

/** Outcome of one coalesced library index reload (issue #107). */
sealed interface LibraryReloadOutcome {
    data class Loaded(val entries: List<LibraryEntry>) : LibraryReloadOutcome

    data class Failed(val message: String) : LibraryReloadOutcome
}

/**
 * Single-worker library index reloader (issue #107): at most one store read
 * runs at a time, requests arriving while a read is in flight coalesce into one
 * trailing read, and every waiter shares that read's outcome. Out-of-order
 * results therefore cannot overwrite newer state, and a failed read still
 * publishes a [LibraryReloadOutcome.Failed] so the shell can finish loading
 * while keeping its current entries.
 *
 * The worker runs on the composition's main dispatcher; [read] is expected to
 * switch to IO itself. [publish] runs on the worker before waiters resume, so
 * published order is also read order.
 */
internal class LibraryEntryReloader(
    private val read: suspend () -> List<LibraryEntry>,
    private val publish: (LibraryReloadOutcome) -> Unit,
) {
    private val requests = Channel<CompletableDeferred<LibraryReloadOutcome>>(Channel.UNLIMITED)

    /** Owns the single read worker; cancel to stop it with the composition. */
    suspend fun run() {
        for (first in requests) {
            val pending = ArrayList<CompletableDeferred<LibraryReloadOutcome>>()
            pending += first
            while (true) {
                val more = requests.tryReceive().getOrNull() ?: break
                pending += more
            }
            val outcome = try {
                LibraryReloadOutcome.Loaded(read())
            } catch (e: CancellationException) {
                pending.forEach { it.cancel(e) }
                throw e
            } catch (e: Exception) {
                LibraryReloadOutcome.Failed(
                    e.message?.takeIf { it.isNotBlank() } ?: "The library could not be read.",
                )
            }
            publish(outcome)
            pending.forEach { it.complete(outcome) }
        }
    }

    /** Requests a fresh read and suspends until the read covering it completes. */
    suspend fun reload(): LibraryReloadOutcome {
        val waiter = CompletableDeferred<LibraryReloadOutcome>()
        requests.send(waiter)
        return waiter.await()
    }
}
