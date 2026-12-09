package dev.gyattodash.app

import dev.gyattodash.app.transport.LinkState
import dev.gyattodash.app.transport.lossBannerVisible
import dev.gyattodash.app.transport.lossDialogVisible
import dev.gyattodash.app.transport.nextBackoffMs
import org.junit.Assert.assertEquals
import org.junit.Test

/** The supervisor's decisions: retry backoff, and the loss surfaces per state. */
class LinkSupervisorTest {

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
    fun `backoff starts at 250ms and doubles to a 3s cap`() {
        assertEquals(250L, nextBackoffMs(0))
        assertEquals(500L, nextBackoffMs(1))
        assertEquals(1_000L, nextBackoffMs(2))
        assertEquals(2_000L, nextBackoffMs(3))
        assertEquals(3_000L, nextBackoffMs(4))
        assertEquals(3_000L, nextBackoffMs(5))
        assertEquals(3_000L, nextBackoffMs(100))
    }

    @Test
    fun `backoff never goes below the first step`() {
        assertEquals(250L, nextBackoffMs(-1))
    }

    @Test
    fun `no surface is visible without a loss`() {
        assertSurface(LinkState.Idle, banner = false, dialog = false)
        assertSurface(LinkState.Connecting, banner = false, dialog = false)
    }

    @Test
    fun `reconnecting shows the banner but never the dialog`() {
        assertSurface(LinkState.Reconnecting(1), banner = true, dialog = false)
        assertSurface(LinkState.Reconnecting(7), banner = true, dialog = false)
    }

    @Test
    fun `failed shows the dialog but not the banner`() {
        assertSurface(LinkState.Failed("no reply"), banner = false, dialog = true)
    }

    @Test
    fun `reconnecting to live clears the banner`() {
        assertSurface(LinkState.Reconnecting(3), banner = true, dialog = false)
        assertSurface(live, banner = false, dialog = false)
    }

    @Test
    fun `failed to live clears both surfaces`() {
        assertSurface(LinkState.Failed("no reply"), banner = false, dialog = true)
        assertSurface(live, banner = false, dialog = false)
    }

    @Test
    fun `detach after a failure returns to idle with every surface gone`() {
        assertSurface(LinkState.Failed("no reply"), banner = false, dialog = true)
        assertSurface(LinkState.Idle, banner = false, dialog = false)
    }

    private fun assertSurface(state: LinkState, banner: Boolean, dialog: Boolean) {
        assertEquals("banner for $state", banner, lossBannerVisible(state))
        assertEquals("dialog for $state", dialog, lossDialogVisible(state))
    }
}
