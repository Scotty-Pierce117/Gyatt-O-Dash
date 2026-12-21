package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #171: external Open AI authoring redirects go through the dashboard's
 * normal leave guard (Save / Discard / Stay) and never force-close dirty work
 * or duplicate a pending request.
 */
class DashboardExternalLeaveTest {

    @Test
    fun `viewer and clean edit leave immediately through the guard`() {
        val viewerGuard = DashboardExternalLeaveGuard()
        assertEquals(
            DashboardExternalLeaveDirective.CloseNow,
            viewerGuard.request(editMode = false, dirty = false, warningOpen = false),
        )
        assertFalse(viewerGuard.awaitingAnswer)
        assertFalse(viewerGuard.completeLeave())

        val cleanEditGuard = DashboardExternalLeaveGuard()
        assertEquals(
            DashboardExternalLeaveDirective.CloseNow,
            cleanEditGuard.request(editMode = true, dirty = false, warningOpen = false),
        )
        assertFalse(cleanEditGuard.awaitingAnswer)
    }

    @Test
    fun `dirty edit raises the existing save discard stay warning`() {
        val guard = DashboardExternalLeaveGuard()
        assertEquals(
            DashboardExternalLeaveDirective.PromptUnsaved,
            guard.request(editMode = true, dirty = true, warningOpen = false),
        )
        assertTrue(guard.awaitingAnswer)

        // Save or Discard completes the leave exactly once.
        assertTrue(guard.completeLeave())
        assertFalse(guard.awaitingAnswer)
        assertFalse(guard.completeLeave())
    }

    @Test
    fun `stay cancels the pending external leave without closing`() {
        val guard = DashboardExternalLeaveGuard()
        assertEquals(
            DashboardExternalLeaveDirective.PromptUnsaved,
            guard.request(editMode = true, dirty = true, warningOpen = false),
        )
        assertTrue(guard.cancel())
        assertFalse(guard.awaitingAnswer)
        assertFalse(guard.completeLeave())
        assertFalse(guard.cancel())
    }

    @Test
    fun `repeated request while warning is open does not bypass or stack`() {
        val guard = DashboardExternalLeaveGuard()
        assertEquals(
            DashboardExternalLeaveDirective.PromptUnsaved,
            guard.request(editMode = true, dirty = true, warningOpen = false),
        )
        for (attempt in 1..3) {
            assertEquals(
                "repeat $attempt must be ignored while pending",
                DashboardExternalLeaveDirective.Ignore,
                guard.request(editMode = true, dirty = true, warningOpen = true),
            )
            assertTrue(guard.awaitingAnswer)
        }
        // Still only the original warning; one resolution leaves or cancels.
        assertTrue(guard.completeLeave())
        assertFalse(guard.awaitingAnswer)
    }

    @Test
    fun `an already-open warning is awaited rather than replaced`() {
        val guard = DashboardExternalLeaveGuard()
        assertEquals(
            DashboardExternalLeaveDirective.WaitForWarning,
            guard.request(editMode = true, dirty = true, warningOpen = true),
        )
        assertTrue(guard.awaitingAnswer)
        assertEquals(
            DashboardExternalLeaveDirective.Ignore,
            guard.request(editMode = true, dirty = true, warningOpen = true),
        )
        assertTrue(guard.cancel())
        assertFalse(guard.awaitingAnswer)
    }

    @Test
    fun `sensor cancel prompt withdraws the pending external leave and a future request works`() {
        val guard = DashboardExternalLeaveGuard()
        assertEquals(
            DashboardExternalLeaveDirective.WaitForWarning,
            guard.request(editMode = true, dirty = true, warningOpen = true),
        )
        assertTrue(guard.awaitingAnswer)

        // Rotating back to the current target cancels the sensor target-switch
        // prompt, which must also cancel the pending external leave.
        assertTrue(guard.cancel())
        assertFalse(guard.awaitingAnswer)
        assertFalse(guard.completeLeave())

        // A fresh external request is not wedged behind the old dedupe guard.
        assertEquals(
            DashboardExternalLeaveDirective.PromptUnsaved,
            guard.request(editMode = true, dirty = true, warningOpen = false),
        )
        assertTrue(guard.awaitingAnswer)
        assertTrue(guard.completeLeave())
    }

    @Test
    fun `redirect plan routes an open dashboard through its leave guard`() {
        assertEquals(
            AiAuthoringRedirectPlan.RequestDashboardLeave,
            planAiAuthoringRedirect(
                dashboardRendered = true,
                dashboardClosing = false,
                stagedPreviewOpen = false,
                requestPending = false,
            ),
        )
        assertEquals(
            AiAuthoringRedirectPlan.AfterDashboardClose,
            planAiAuthoringRedirect(
                dashboardRendered = true,
                dashboardClosing = true,
                stagedPreviewOpen = false,
                requestPending = false,
            ),
        )
        assertEquals(
            AiAuthoringRedirectPlan.OpenSettingsNow,
            planAiAuthoringRedirect(
                dashboardRendered = false,
                dashboardClosing = false,
                stagedPreviewOpen = false,
                requestPending = false,
            ),
        )
        assertEquals(
            AiAuthoringRedirectPlan.DeferStagedPreview,
            planAiAuthoringRedirect(
                dashboardRendered = false,
                dashboardClosing = false,
                stagedPreviewOpen = true,
                requestPending = false,
            ),
        )
        // A repeated request while routing/awaiting a warning is never duplicated.
        assertEquals(
            AiAuthoringRedirectPlan.AlreadyPending,
            planAiAuthoringRedirect(
                dashboardRendered = true,
                dashboardClosing = false,
                stagedPreviewOpen = false,
                requestPending = true,
            ),
        )
    }
}
