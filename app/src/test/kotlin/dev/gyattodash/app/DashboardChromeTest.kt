package dev.gyattodash.app

import dev.gyattodash.app.transport.LinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure chrome state rules for the slim Google-style bar and its More sheet
 * (issue #87). The composables themselves need a device; these pin the
 * enabled/label decisions they share with the existing tests.
 */
class DashboardChromeTest {

    @Test
    fun `test signal is disabled exactly while the ECU link is live`() {
        assertTrue(testSignalToggleEnabled(LinkState.Idle))
        assertTrue(testSignalToggleEnabled(LinkState.Connecting))
        assertTrue(testSignalToggleEnabled(LinkState.Reconnecting(attempt = 2)))
        assertFalse(
            testSignalToggleEnabled(
                LinkState.Live(
                    device = "usb",
                    frames = 10,
                    hz = 30.0,
                    mode = "usb",
                    decodes = 10,
                    signature = null,
                    frameBytes = 8,
                    maxGapMs = 0,
                ),
            ),
        )
        assertTrue(testSignalToggleEnabled(LinkState.Failed("boom")))
    }

    @Test
    fun `connect stays gated on an attached transport or running link`() {
        assertFalse(connectionButtonEnabled(running = false, connectReady = false))
        assertTrue(connectionButtonEnabled(running = true, connectReady = false))
        assertTrue(connectionButtonEnabled(running = false, connectReady = true))
    }

    @Test
    fun `transport toggle names the route back from the stored transport`() {
        assertEquals("USB cable", transportToggleLabel(bluetoothActive = true))
        assertEquals("Bluetooth", transportToggleLabel(bluetoothActive = false))
    }

    @Test
    fun `orientation cycles sensor portrait landscape and back`() {
        assertEquals("Sensor", orientationLabel("sensor"))
        assertEquals("Portrait", orientationLabel("portrait"))
        assertEquals("Landscape", orientationLabel("landscape"))
        assertEquals("landscape", nextOrientation("sensor"))
        assertEquals("portrait", nextOrientation("landscape"))
        assertEquals("sensor", nextOrientation("portrait"))
    }
}
