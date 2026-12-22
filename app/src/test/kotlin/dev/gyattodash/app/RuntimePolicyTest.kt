package dev.gyattodash.app

import dev.gyattodash.app.transport.LinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runtime policy pins for stale/cleared live values (Spec #190) and Reset telltales (#194). */
class RuntimePolicyTest {

    private val live = LinkState.Live(
        device = "usb",
        frames = 10,
        hz = 30.0,
        mode = "framed",
        decodes = 10,
        signature = "speeduino",
        frameBytes = 44,
        maxGapMs = 20,
    )

    @Test
    fun `a live link keeps values and clears stale`() {
        assertEquals(LiveValuePolicy(clearValues = false, stale = false), liveValuePolicy(live, false))
        assertEquals(LiveValuePolicy(clearValues = false, stale = false), liveValuePolicy(live, true))
    }

    @Test
    fun `reconnecting clears retained values and shows stale`() {
        assertEquals(
            LiveValuePolicy(clearValues = true, stale = true),
            liveValuePolicy(LinkState.Reconnecting(attempt = 1), false),
        )
    }

    @Test
    fun `the test sweep clears retained values without stale treatment`() {
        assertEquals(
            LiveValuePolicy(clearValues = true, stale = false),
            liveValuePolicy(LinkState.Reconnecting(attempt = 2), true),
        )
    }

    @Test
    fun `idle connecting failed and disconnect clear values without stale`() {
        for (state in listOf(
            LinkState.Idle,
            LinkState.Connecting,
            LinkState.Failed("down"),
        )) {
            assertEquals(
                "for $state",
                LiveValuePolicy(clearValues = true, stale = false),
                liveValuePolicy(state, false),
            )
            assertEquals(
                "for $state with test signal",
                LiveValuePolicy(clearValues = true, stale = false),
                liveValuePolicy(state, true),
            )
        }
    }

    @Test
    fun `reset telltales is a view mode action only`() {
        assertTrue(resetTelltalesAvailable(editMode = false, stagedPreview = false))
        assertFalse(resetTelltalesAvailable(editMode = true, stagedPreview = false))
        assertFalse(resetTelltalesAvailable(editMode = false, stagedPreview = true))
        assertFalse(resetTelltalesAvailable(editMode = true, stagedPreview = true))
    }

    @Test
    fun `reset telltales action copy is concise and stable`() {
        assertEquals("Reset telltales", RESET_TELLTALES_TITLE)
        assertEquals("Clear peak and min markers on every gauge.", RESET_TELLTALES_SUPPORT)
    }
}
