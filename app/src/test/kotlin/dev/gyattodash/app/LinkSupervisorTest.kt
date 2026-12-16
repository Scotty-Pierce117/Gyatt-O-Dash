package dev.gyattodash.app

import dev.gyattodash.app.transport.LinkState
import dev.gyattodash.app.transport.LinkSupervisor
import dev.gyattodash.app.transport.lossDialogVisible
import dev.gyattodash.app.transport.nextBackoffMs
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The supervisor's decisions: retry backoff, and the failure surface per state. */
class LinkSupervisorTest {

    @get:Rule
    val tmp = TemporaryFolder()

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
    fun `no failure dialog is visible without a hard failure`() {
        assertSurface(LinkState.Idle, dialog = false)
        assertSurface(LinkState.Connecting, dialog = false)
    }

    @Test
    fun `reconnecting shows the chrome line not the failure dialog`() {
        assertSurface(LinkState.Reconnecting(1), dialog = false)
        assertSurface(LinkState.Reconnecting(7), dialog = false)
    }

    @Test
    fun `failed shows the dialog`() {
        assertSurface(LinkState.Failed("no reply"), dialog = true)
    }

    @Test
    fun `reconnecting to live clears the failure surface`() {
        assertSurface(LinkState.Reconnecting(3), dialog = false)
        assertSurface(live, dialog = false)
    }

    @Test
    fun `failed to live clears the failure surface`() {
        assertSurface(LinkState.Failed("no reply"), dialog = true)
        assertSurface(live, dialog = false)
    }

    @Test
    fun `detach after a failure returns to idle with the surface gone`() {
        assertSurface(LinkState.Failed("no reply"), dialog = true)
        assertSurface(LinkState.Idle, dialog = false)
    }

    @Test
    fun `retry before a transport is attached does nothing`() = runBlocking {
        val library = tmp.newFolder("library")
        val store = LibraryStore(library)
        val fixture = File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()
        val entry = (store.importText(fixture) as ImportResult.Ok).entry
        val bundle = store.load(entry)!!
        var factoryCalls = 0
        val supervisor = LinkSupervisor(
            linkFactory = {
                factoryCalls += 1
                error("no link should be opened without an attached transport")
            },
            bundle = bundle,
            onValues = { },
        )
        assertFalse(supervisor.isAttached)
        supervisor.retry()
        delay(300)
        assertEquals("detached retry must not build a link", 0, factoryCalls)
        assertTrue(supervisor.state.value is LinkState.Idle)
        supervisor.close()
    }

    @Test
    fun `chrome Connect is disabled without an attached transport`() {
        assertFalse(connectionButtonEnabled(running = false, connectReady = false))
        assertTrue(connectionButtonEnabled(running = false, connectReady = true))
        assertTrue(connectionButtonEnabled(running = true, connectReady = false))
    }

    @Test
    fun `transport toggle labels USB cable from the stored transport, not a name`() {
        assertEquals("USB cable", transportToggleLabel(bluetoothActive = true))
        assertEquals("Bluetooth", transportToggleLabel(bluetoothActive = false))
    }

    private fun assertSurface(state: LinkState, dialog: Boolean) {
        assertEquals("dialog for $state", dialog, lossDialogVisible(state))
    }
}
