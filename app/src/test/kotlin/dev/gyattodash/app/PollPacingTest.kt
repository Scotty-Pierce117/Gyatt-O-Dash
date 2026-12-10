package dev.gyattodash.app

import dev.gyattodash.app.transport.POLL_HZ_MAX
import dev.gyattodash.app.transport.POLL_HZ_MIN
import dev.gyattodash.app.transport.pollPacingDelayMs
import dev.gyattodash.app.transport.pollRateHz
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The poll-rate pacing rule: the pause between cycles, as a pure decision. */
class PollPacingTest {

    @Test
    fun `an unpaced link is today's behaviour`() {
        assertNull(pollRateHz(null))
        assertEquals(0L, pollPacingDelayMs(null, 0))
        assertEquals(0L, pollPacingDelayMs(null, 500))
    }

    @Test
    fun `a target pauses for the period the wire has not used`() {
        // 10 Hz is 100 ms a cycle.
        assertEquals(100L, pollPacingDelayMs(10, 0))
        assertEquals(97L, pollPacingDelayMs(10, 3))
        assertEquals(50L, pollPacingDelayMs(20, 0))
    }

    @Test
    fun `a slow cycle is never asked to sleep`() {
        assertEquals(0L, pollPacingDelayMs(10, 250))
        assertEquals(0L, pollPacingDelayMs(1, 5_000))
    }

    @Test
    fun `the target is bounded to the wire's practical range`() {
        assertEquals(POLL_HZ_MIN, pollRateHz(0))
        assertEquals(POLL_HZ_MIN, pollRateHz(-5))
        assertEquals(POLL_HZ_MAX, pollRateHz(100))
        assertEquals(10, pollRateHz(10))

        // The bounds are the floor and ceiling the settings screen offers.
        assertEquals(1_000L, pollPacingDelayMs(0, 0))
        assertEquals(50L, pollPacingDelayMs(1_000, 0))
    }
}
