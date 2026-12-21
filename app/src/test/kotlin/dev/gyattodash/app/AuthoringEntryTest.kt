package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #171: the pure AI entry decision and setup prompt contract shared by
 * the shell AI icon and the standalone AuthoringActivity.
 */
class AuthoringEntryTest {

    private fun profile(
        id: String,
        name: String = id,
        provider: String = "openai",
        baseUrl: String = "",
        apiKey: String = "key",
        model: String = "gpt-5-mini",
        supportsImages: Boolean = true,
        supportsThinking: Boolean = true,
    ) = AiProfile(
        id = id,
        name = name,
        provider = provider,
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = model,
        supportsImages = supportsImages,
        supportsThinking = supportsThinking,
    )

    @Test
    fun `entry opens normally when the active profile is usable`() {
        val state = AuthoringProfilesState(
            profiles = listOf(
                profile("p1", provider = "openai", apiKey = "", model = "gpt-5-mini"),
                profile("p2", provider = "compatible", baseUrl = "http://localhost:11434/v1", apiKey = "", model = "llama3"),
            ),
            activeId = "p2",
        )
        assertEquals(AuthoringEntryDecision.Open, AuthoringEntryDecision.forState(state))
    }

    @Test
    fun `entry selects the earliest usable profile when the active one is unusable`() {
        val state = AuthoringProfilesState(
            profiles = listOf(
                profile("p1", model = ""),
                profile("p2", apiKey = "  "),
                profile("p3", provider = "google", apiKey = "g", model = "gemini-2.5-pro"),
                profile("p4", provider = "anthropic", apiKey = "a", model = "claude-sonnet"),
            ),
            activeId = "p2",
        )
        assertEquals(
            AuthoringEntryDecision.SelectFirstUsable("p3"),
            AuthoringEntryDecision.forState(state),
        )
    }

    @Test
    fun `entry ignores capability toggles during the decision`() {
        val state = AuthoringProfilesState(
            profiles = listOf(
                profile(
                    "p1",
                    provider = "compatible",
                    baseUrl = "http://localhost:11434/v1",
                    apiKey = "",
                    model = "llama3",
                    supportsImages = false,
                    supportsThinking = false,
                ),
            ),
            activeId = "p1",
        )
        assertEquals(AuthoringEntryDecision.Open, AuthoringEntryDecision.forState(state))
    }

    @Test
    fun `entry shows the setup prompt when no saved profile is usable`() {
        val noneUsable = AuthoringProfilesState(
            profiles = listOf(
                profile("p1", provider = "openai", apiKey = "", model = "gpt-5-mini"),
                profile("p2", provider = "compatible", baseUrl = "  ", apiKey = "", model = "llama3"),
                profile("p3", provider = "claude", apiKey = "k", model = " "),
            ),
            activeId = "p1",
        )
        assertEquals(AuthoringEntryDecision.ShowSetupPrompt, AuthoringEntryDecision.forState(noneUsable))
        assertEquals(
            AuthoringEntryDecision.ShowSetupPrompt,
            AuthoringEntryDecision.forState(AuthoringProfilesState()),
        )
    }

    @Test
    fun `entry defers while loading and treats unavailable storage as no usable profile`() {
        assertNull(AuthoringEntryDecision.whenLoaded(profiles = null, unavailable = false))
        assertEquals(
            AuthoringEntryDecision.ShowSetupPrompt,
            AuthoringEntryDecision.whenLoaded(profiles = null, unavailable = true),
        )
        val usable = AuthoringProfilesState(profiles = listOf(profile("p1")), activeId = "p1")
        assertEquals(
            AuthoringEntryDecision.Open,
            AuthoringEntryDecision.whenLoaded(profiles = usable, unavailable = false),
        )
    }

    @Test
    fun `setup prompt copy matches the settled Material 3 dialog contract`() {
        assertEquals("AI authoring isn't set up", AuthoringSetupPrompt.TITLE)
        assertTrue(AuthoringSetupPrompt.BODY.contains("Settings → AI authoring"))
        assertEquals("Open AI authoring", AuthoringSetupPrompt.OPEN)
        assertEquals("Not now", AuthoringSetupPrompt.NOT_NOW)
    }

    @Test
    fun `config load gate drops stale reads and keeps newer local edits`() {
        val gate = AuthoringConfigLoadGate()
        val (firstToken, firstEdits) = gate.beginLoad()
        val (secondToken, secondEdits) = gate.beginLoad()
        assertEquals(false, gate.shouldPublish(firstToken, firstEdits))
        assertEquals(true, gate.shouldPublish(secondToken, secondEdits))

        gate.recordEdit()
        assertEquals(false, gate.shouldPublish(secondToken, secondEdits))
        val (thirdToken, thirdEdits) = gate.beginLoad()
        assertEquals(true, gate.shouldPublish(thirdToken, thirdEdits))

        gate.invalidateLoads()
        assertEquals(false, gate.shouldPublish(thirdToken, thirdEdits))
    }
}
