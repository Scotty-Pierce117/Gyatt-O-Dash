package dev.gyattodash.app

import dev.gyattodash.app.transport.LinkState
import org.junit.Assert.assertEquals
import org.junit.Test

/** The test-signal decision: live wins, otherwise the user's toggle decides. */
class TestSignalModeTest {

    private val live = LinkState.Live(
        device = "usb",
        frames = 1,
        hz = 10.0,
        mode = "framed",
        decodes = 1,
        signature = "speeduino",
        frameBytes = 44,
        maxGapMs = 100,
    )

    @Test
    fun `a cold start parks the gauges`() {
        // The test signal is session state and starts off: a launch with no
        // ECU attached must not look like a live link.
        assertEquals(TestSignalMode.Parked, testSignalMode(LinkState.Idle, TEST_SIGNAL_DEFAULT))
    }

    @Test
    fun `no link with the toggle on sweeps`() {
        assertEquals(TestSignalMode.Sweep, testSignalMode(LinkState.Idle, true))
        assertEquals(TestSignalMode.Sweep, testSignalMode(LinkState.Failed("down"), true))
    }

    @Test
    fun `no link with the toggle off parks`() {
        assertEquals(TestSignalMode.Parked, testSignalMode(LinkState.Idle, false))
        assertEquals(TestSignalMode.Parked, testSignalMode(LinkState.Failed("down"), false))
    }

    @Test
    fun `live data wins whatever the toggle`() {
        assertEquals(TestSignalMode.Live, testSignalMode(live, true))
        assertEquals(TestSignalMode.Live, testSignalMode(live, false))
    }
}
