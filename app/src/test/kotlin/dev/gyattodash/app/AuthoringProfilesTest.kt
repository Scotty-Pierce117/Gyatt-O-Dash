package dev.gyattodash.app

import dev.gyattodash.decoder.LlmProviderConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure AI profile naming, validation, state operations, summary and readiness helpers (#170). */
class AuthoringProfilesTest {

    private fun profile(
        id: String,
        name: String,
        provider: String = "openai",
        baseUrl: String = "",
        apiKey: String = "key-$id",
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

    private fun config(
        provider: String = "openai",
        baseUrl: String = "",
        apiKey: String = "sk-legacy-key-12345",
        model: String = "gpt-5-mini",
        supportsImages: Boolean = true,
        supportsThinking: Boolean = true,
        reasoningEffort: String = "low",
    ) = LlmProviderConfig(
        provider = provider,
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = model,
        supportsImages = supportsImages,
        supportsThinking = supportsThinking,
        reasoningEffort = reasoningEffort,
    )

    // -- Auto-suggested names and validation ---------------------------------

    @Test
    fun `auto suggested name uses provider label and model when a model is set`() {
        assertEquals(
            "OpenAI · gpt-5-mini",
            AuthoringProfiles.suggestName("openai", " gpt-5-mini ", emptyList()),
        )
        assertEquals(
            "Anthropic · claude-sonnet-4-8",
            AuthoringProfiles.suggestName("claude", "claude-sonnet-4-8", emptyList()),
        )
        assertEquals(
            "OpenAI-compatible · deepseek-chat",
            AuthoringProfiles.suggestName("openai-compatible", "deepseek-chat", emptyList()),
        )
        assertEquals(
            "ACME · custom-model",
            AuthoringProfiles.suggestName("ACME", "custom-model", emptyList()),
        )
    }

    @Test
    fun `auto suggested name falls back to the next unused Profile N when no model is set`() {
        assertEquals("Profile 1", AuthoringProfiles.suggestName("openai", "", emptyList()))
        assertEquals("Profile 1", AuthoringProfiles.suggestName("openai", "   ", emptyList()))
        assertEquals("Profile 2", AuthoringProfiles.suggestName("openai", "", listOf("Profile 1")))
        assertEquals(
            "Profile 2",
            AuthoringProfiles.suggestName("openai", "", listOf("profile 1", " Profile 3 ")),
        )
        assertEquals(
            "Profile 4",
            AuthoringProfiles.suggestName("openai", "", listOf("Profile 1", "Profile 2", "Profile 3")),
        )
    }

    @Test
    fun `auto suggested name collisions append increasing suffixes case-insensitively`() {
        assertEquals(
            "OpenAI · gpt-5 2",
            AuthoringProfiles.suggestName("openai", "gpt-5", listOf("openai · GPT-5")),
        )
        assertEquals(
            "OpenAI · gpt-5 3",
            AuthoringProfiles.suggestName(
                "openai",
                "gpt-5",
                listOf("OpenAI · gpt-5", "openai · gpt-5 2"),
            ),
        )
        // Suffix search skips through a gap in the existing suffixes too.
        assertEquals(
            "OpenAI · gpt-5 4",
            AuthoringProfiles.suggestName(
                "openai",
                "gpt-5",
                listOf("OpenAI · gpt-5", "OpenAI · gpt-5 2", "OpenAI · gpt-5 3"),
            ),
        )
    }

    @Test
    fun `auto suggested names are trimmed and capped at 64 characters`() {
        val longModel = "m".repeat(80)
        val base = "OpenAI · $longModel"
        val first = AuthoringProfiles.suggestName("openai", longModel, emptyList())
        assertEquals(64, first.length)
        assertEquals(base.take(64), first)

        val second = AuthoringProfiles.suggestName("openai", longModel, listOf(first))
        assertEquals(64, second.length)
        assertTrue(second.endsWith(" 2"))
        assertEquals(base.take(62) + " 2", second)

        // Truncating before the suffix never leaves trailing whitespace.
        val spaced = "OpenAI · " + "m".repeat(55) + " " + "n".repeat(10)
        val suggested = AuthoringProfiles.suggestName("openai", spaced, emptyList())
        assertEquals(64, suggested.length)
        assertFalse(suggested.endsWith(" "))
    }

    @Test
    fun `name validation rejects blank duplicate and over-long names and accepts trimmed unique ones`() {
        val profiles = listOf(profile("p1", "Work"), profile("p2", "Home"))

        assertNotNull(AuthoringProfiles.validateName("", profiles))
        assertNotNull(AuthoringProfiles.validateName("   ", profiles))
        assertNotNull(AuthoringProfiles.validateName(" work ", profiles))
        assertNotNull(AuthoringProfiles.validateName("HOME", profiles))
        assertNotNull(AuthoringProfiles.validateName("x".repeat(65), profiles))

        assertNull(AuthoringProfiles.validateName("Work", profiles, excludeId = "p1"))
        assertNull(AuthoringProfiles.validateName("  lab  ", profiles))
        assertNull(AuthoringProfiles.validateName("x".repeat(64), profiles))
        // Trimming happens before the length check.
        assertNull(AuthoringProfiles.validateName("  " + "x".repeat(64) + "  ", profiles))
    }

    @Test
    fun `validation errors explain blank duplicate and length problems`() {
        val profiles = listOf(profile("p1", "Work"))
        assertTrue(
            AuthoringProfiles.validateName("   ", profiles)!!.contains("name", ignoreCase = true),
        )
        assertTrue(
            AuthoringProfiles.validateName("work", profiles)!!.contains("exists", ignoreCase = true),
        )
        assertTrue(
            AuthoringProfiles.validateName("x".repeat(65), profiles)!!.contains("64"),
        )
    }

    // -- Migration and state operations --------------------------------------

    @Test
    fun `legacy single config migrates into the first active profile preserving every field`() {
        val legacy = config(
            provider = "anthropic",
            baseUrl = "",
            apiKey = "sk-ant-secret",
            model = "claude-sonnet-4-8",
            supportsImages = false,
            supportsThinking = false,
            reasoningEffort = "high",
        )
        val state = AuthoringProfiles.migrate(legacy)
        assertEquals(1, state.profiles.size)
        val migrated = state.profiles.single()
        assertEquals("Anthropic · claude-sonnet-4-8", migrated.name)
        assertEquals("anthropic", migrated.provider)
        assertEquals("", migrated.baseUrl)
        assertEquals("sk-ant-secret", migrated.apiKey)
        assertEquals("claude-sonnet-4-8", migrated.model)
        assertFalse(migrated.supportsImages)
        assertFalse(migrated.supportsThinking)
        assertEquals(migrated.id, state.activeId)
        assertEquals("high", state.reasoningEffort)
        assertEquals(legacy, state.activeConfig)
    }

    @Test
    fun `legacy config without a model migrates to Profile 1`() {
        val state = AuthoringProfiles.migrate(config(model = "  "))
        assertEquals("Profile 1", state.profiles.single().name)
        assertEquals("  ", state.profiles.single().model)
    }

    @Test
    fun `updateActiveConfig edits only the active profile and updates global reasoning effort`() {
        val state = AuthoringProfilesState(
            profiles = listOf(profile("p1", "Work"), profile("p2", "Home")),
            activeId = "p2",
            reasoningEffort = "low",
        )
        val updated = AuthoringProfiles.updateActiveConfig(
            state,
            config(
                provider = "google",
                baseUrl = "https://proxy.example",
                apiKey = "g-key",
                model = "gemini-3-pro-preview",
                supportsImages = false,
                supportsThinking = false,
                reasoningEffort = "high",
            ),
        )
        assertEquals("Work", updated.profiles[0].name)
        assertEquals("gpt-5-mini", updated.profiles[0].model)
        assertEquals("key-p1", updated.profiles[0].apiKey)
        val active = updated.profiles[1]
        assertEquals("Home", active.name)
        assertEquals("google", active.provider)
        assertEquals("https://proxy.example", active.baseUrl)
        assertEquals("g-key", active.apiKey)
        assertEquals("gemini-3-pro-preview", active.model)
        assertFalse(active.supportsImages)
        assertFalse(active.supportsThinking)
        assertEquals("high", updated.reasoningEffort)
        assertEquals("high", AuthoringProfiles.activeConfig(updated)!!.reasoningEffort)
        assertEquals(listOf("p1", "p2"), updated.profiles.map { it.id })
    }

    @Test
    fun `save as new profile copies active fields and key switches active and preserves effort`() {
        val state = AuthoringProfilesState(
            profiles = listOf(
                profile(
                    "p1",
                    "Work",
                    provider = "anthropic",
                    apiKey = "sk-ant-copy",
                    model = "claude-sonnet-4-8",
                    supportsImages = false,
                    supportsThinking = false,
                ),
            ),
            activeId = "p1",
            reasoningEffort = "max",
        )
        val saved = AuthoringProfiles.saveAsNewProfile(state, "  Work copy  ")
        assertEquals(2, saved.profiles.size)
        assertEquals(listOf("p1"), listOf(state.profiles.single().id))
        val original = saved.profiles[0]
        val copy = saved.profiles[1]
        assertEquals("Work copy", copy.name)
        assertNotEquals(original.id, copy.id)
        assertEquals("anthropic", copy.provider)
        assertEquals(original.baseUrl, copy.baseUrl)
        assertEquals("sk-ant-copy", copy.apiKey)
        assertEquals("claude-sonnet-4-8", copy.model)
        assertFalse(copy.supportsImages)
        assertFalse(copy.supportsThinking)
        assertEquals(copy.id, saved.activeId)
        assertEquals("max", saved.reasoningEffort)
        assertEquals(original, state.profiles.single())
    }

    @Test
    fun `save as new profile generates unique stable ids across additions and deletes`() {
        val state = AuthoringProfilesState(
            profiles = listOf(profile("p1", "Profile 1")),
            activeId = "p1",
        )
        val second = AuthoringProfiles.saveAsNewProfile(state, "Profile 2")
        assertEquals("p2", second.profiles[1].id)
        val third = AuthoringProfiles.saveAsNewProfile(second, "Profile 3")
        assertEquals("p3", third.profiles[2].id)
        // Delete p2 (active) selects p3; the next new id fills the p2 gap.
        val deleted = AuthoringProfiles.deleteActiveProfile(third.copy(activeId = "p2"))
        assertEquals("p3", deleted.activeId)
        val fourth = AuthoringProfiles.saveAsNewProfile(deleted, "Profile 4")
        assertEquals("p2", fourth.profiles.last().id)
        assertEquals(3, fourth.profiles.size)
    }

    @Test
    fun `save as new profile rejects invalid names exactly like rename`() {
        val state = AuthoringProfilesState(
            profiles = listOf(profile("p1", "Work")),
            activeId = "p1",
            reasoningEffort = "low",
        )
        for (bad in listOf("", "   ", " work ", "WORK", "x".repeat(65))) {
            assertEquals(
                "invalid name \"$bad\" must be refused",
                state,
                AuthoringProfiles.saveAsNewProfile(state, bad),
            )
        }
        assertEquals(
            listOf("Work"),
            state.profiles.map { it.name },
        )
        val ok = AuthoringProfiles.saveAsNewProfile(state, "  Work 2  ")
        assertEquals(listOf("Work", "Work 2"), ok.profiles.map { it.name })
        assertEquals(listOf("p1", "p2"), ok.profiles.map { it.id })
        assertEquals("p2", ok.activeId)
        assertEquals("low", ok.reasoningEffort)
        assertEquals("key-p1", ok.profiles.last().apiKey)
    }

    @Test
    fun `select profile switches active and preserves global reasoning effort`() {
        val state = AuthoringProfilesState(
            profiles = listOf(profile("p1", "Work"), profile("p2", "Home")),
            activeId = "p1",
            reasoningEffort = "xhigh",
        )
        val selected = AuthoringProfiles.selectProfile(state, "p2")
        assertEquals("p2", selected.activeId)
        assertEquals("xhigh", selected.reasoningEffort)
        assertEquals("key-p2", AuthoringProfiles.activeConfig(selected)!!.apiKey)
        assertEquals(state, AuthoringProfiles.selectProfile(state, "missing"))
    }

    @Test
    fun `rename profile trims and rejects invalid new names`() {
        val state = AuthoringProfilesState(
            profiles = listOf(profile("p1", "Work"), profile("p2", "Home")),
            activeId = "p1",
            reasoningEffort = "low",
        )
        val renamed = AuthoringProfiles.renameProfile(state, "p1", "  Lab  ")
        assertEquals("Lab", renamed.profiles[0].name)
        assertEquals("Home", renamed.profiles[1].name)
        assertEquals("low", renamed.reasoningEffort)
        // Case-only self rename is allowed; duplicate/blank/over-long are refused.
        val upper = AuthoringProfiles.renameProfile(renamed, "p1", "LAB")
        assertEquals("LAB", upper.profiles[0].name)
        assertEquals(renamed, AuthoringProfiles.renameProfile(renamed, "p1", "home"))
        assertEquals(renamed, AuthoringProfiles.renameProfile(renamed, "p1", "   "))
        assertEquals(renamed, AuthoringProfiles.renameProfile(renamed, "p1", "x".repeat(65)))
        assertEquals(renamed, AuthoringProfiles.renameProfile(renamed, "missing", "Lab 2"))
    }

    @Test
    fun `delete active profile refuses the last one and selects the next in creation order`() {
        val only = AuthoringProfilesState(
            profiles = listOf(profile("p1", "Work")),
            activeId = "p1",
            reasoningEffort = "high",
        )
        assertEquals(only, AuthoringProfiles.deleteActiveProfile(only))

        val three = AuthoringProfilesState(
            profiles = listOf(profile("p1", "One"), profile("p2", "Two"), profile("p3", "Three")),
            activeId = "p2",
            reasoningEffort = "medium",
        )
        val middleDeleted = AuthoringProfiles.deleteActiveProfile(three)
        assertEquals(listOf("p1", "p3"), middleDeleted.profiles.map { it.id })
        // Same index in the remaining list (p3 moved into index 1).
        assertEquals("p3", middleDeleted.activeId)
        assertEquals("medium", middleDeleted.reasoningEffort)

        val lastDeleted = AuthoringProfiles.deleteActiveProfile(
            three.copy(activeId = "p3"),
        )
        assertEquals(listOf("p1", "p2"), lastDeleted.profiles.map { it.id })
        assertEquals("p2", lastDeleted.activeId)

        val firstDeleted = AuthoringProfiles.deleteActiveProfile(
            three.copy(activeId = "p1"),
        )
        assertEquals(listOf("p2", "p3"), firstDeleted.profiles.map { it.id })
        assertEquals("p2", firstDeleted.activeId)
    }

    // -- Summary helpers ------------------------------------------------------

    @Test
    fun `profile summary shows profile provider and model or not configured`() {
        assertEquals(
            "Work · OpenAI · gpt-5-mini",
            AuthoringSettingsLogic.profileSummary(
                profile("p1", "Work", provider = "openai", model = "gpt-5-mini"),
            ),
        )
        assertEquals(
            "Work · OpenAI · gpt-5-mini",
            AuthoringSettingsLogic.profileSummary(
                profile("p1", " Work ", provider = " openai ", model = " gpt-5-mini "),
            ),
        )
        assertEquals(
            "Work · Anthropic · claude-sonnet-4-8",
            AuthoringSettingsLogic.profileSummary(
                profile("p1", "Work", provider = "claude", model = "claude-sonnet-4-8"),
            ),
        )
        assertEquals(
            "Home · OpenAI-compatible · llama3.1",
            AuthoringSettingsLogic.profileSummary(
                profile("p2", "Home", provider = "openai-compatible", model = "llama3.1"),
            ),
        )
        assertEquals(
            "Work · Not configured",
            AuthoringSettingsLogic.profileSummary(
                profile("p1", "Work", provider = "openai", model = "   "),
            ),
        )
        assertEquals(
            "OpenAI · gpt-5-mini",
            AuthoringSettingsLogic.profileSubtitle(
                profile("p1", "Work", provider = "openai", model = "gpt-5-mini"),
            ),
        )
        assertEquals(
            "OpenAI · Not configured",
            AuthoringSettingsLogic.profileSubtitle(
                profile("p1", "Work", provider = "openai", model = ""),
            ),
        )
        val state = AuthoringProfilesState(
            profiles = listOf(profile("p1", "Work"), profile("p2", "Home", model = "")),
            activeId = "p2",
        )
        assertEquals("Home · Not configured", AuthoringSettingsLogic.settingsSummary(state))
        assertEquals(
            "AI authoring will switch to \"Home\". Deleting \"Work\" also removes its saved API key.",
            AuthoringSettingsLogic.deleteProfileMessage("Work", "Home"),
        )
        assertEquals(
            "The last AI profile cannot be deleted.",
            AuthoringSettingsLogic.deleteProfileMessage("Work", null),
        )
    }

    // -- Readiness ------------------------------------------------------------

    @Test
    fun `readiness requires model key for hosted providers and base url for compatible`() {
        assertNull(AuthoringReadiness.error(config(provider = "openai", apiKey = "k", model = "m")))
        assertNull(AuthoringReadiness.error(config(provider = "", apiKey = "k", model = "m")))
        assertNull(AuthoringReadiness.error(config(provider = "claude", apiKey = "k", model = "m")))
        assertNull(AuthoringReadiness.error(config(provider = "anthropic", apiKey = "k", model = "m")))
        assertNull(AuthoringReadiness.error(config(provider = "gemini", apiKey = "k", model = "m")))
        assertNull(AuthoringReadiness.error(config(provider = "google", apiKey = "k", model = "m")))
        assertNull(
            AuthoringReadiness.error(
                config(
                    provider = "compatible",
                    baseUrl = "http://localhost:11434/v1",
                    apiKey = "",
                    model = "llama3.1",
                    supportsImages = false,
                    supportsThinking = false,
                ),
            ),
        )
        assertNull(
            AuthoringReadiness.error(
                config(
                    provider = "openai-compatible",
                    baseUrl = "https://api.deepseek.com/v1",
                    apiKey = "ds-key",
                    model = "deepseek-chat",
                ),
            ),
        )

        assertTrue(
            AuthoringReadiness.error(config(provider = "openai", apiKey = "k", model = "   "))!!
                .contains("model", ignoreCase = true),
        )
        for (hosted in listOf("", "openai", "anthropic", "claude", "google", "gemini")) {
            val error = AuthoringReadiness.error(config(provider = hosted, apiKey = "  ", model = "m"))
            assertNotNull("expected missing key error for $hosted", error)
            assertTrue(error!!.contains("API key", ignoreCase = true))
        }
        for (compatible in listOf("compatible", "openai-compatible", " OpenAI-Compatible ")) {
            val error = AuthoringReadiness.error(
                config(provider = compatible, baseUrl = "   ", apiKey = "", model = "llama3"),
            )
            assertNotNull(error)
            assertTrue(error!!.contains("base URL", ignoreCase = true))
        }
        val unknown = AuthoringReadiness.error(config(provider = "acme", apiKey = "k", model = "m"))
        assertNotNull(unknown)
        assertTrue(unknown!!.contains("acme"))
    }

    @Test
    fun `readiness treats capability toggles as irrelevant and picks the first usable profile`() {
        val off = profile("p1", "Work", apiKey = "k", supportsImages = false, supportsThinking = false)
        assertTrue(AuthoringReadiness.isUsable(off))

        val state = AuthoringProfilesState(
            profiles = listOf(
                profile("p1", "Empty key", apiKey = "", model = "gpt-5-mini"),
                profile("p2", "No model", apiKey = "k", model = ""),
                profile("p3", "Good", apiKey = "k", model = "gpt-5-mini"),
                profile("p4", "Also good", apiKey = "k", model = "gpt-5"),
            ),
            activeId = "p1",
        )
        assertFalse(AuthoringReadiness.isUsable(state.profiles[0]))
        assertFalse(AuthoringReadiness.isUsable(state.profiles[1]))
        assertEquals("p3", AuthoringReadiness.firstUsableProfile(state)?.id)
        assertNull(
            AuthoringReadiness.firstUsableProfile(
                state.copy(profiles = state.profiles.take(2)),
            ),
        )
    }
}
