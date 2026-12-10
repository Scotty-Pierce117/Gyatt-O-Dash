package dev.gyattodash.app.transport

/** A dash below this looks frozen; above the ceiling the wire cannot keep up. */
const val POLL_HZ_MIN = 1
const val POLL_HZ_MAX = 20

/**
 * The live poll target, written by the settings screen on the UI thread and
 * read by the poll loop each cycle. A carrier rather than a constructor value,
 * so changing the setting applies without tearing the link down.
 */
class PollRate(@Volatile var hz: Int? = null)

/** The stored target, bounded to what the MS3 wire can sustain; null stays null. */
fun pollRateHz(value: Int?): Int? = value?.coerceIn(POLL_HZ_MIN, POLL_HZ_MAX)

/**
 * The pause after one poll cycle, in ms.
 *
 * A null target is today's behaviour: no pause at all. A set target subtracts
 * the cycle's own wire time, so a slow link is never slowed further than the
 * setting asks, and never asked for a negative sleep. Pure, so the pacing rule
 * is tested without a wire.
 */
fun pollPacingDelayMs(pollHz: Int?, cycleElapsedMs: Long): Long {
    val hz = pollRateHz(pollHz) ?: return 0L
    val period = 1_000L / hz
    return (period - cycleElapsedMs).coerceAtLeast(0L)
}
