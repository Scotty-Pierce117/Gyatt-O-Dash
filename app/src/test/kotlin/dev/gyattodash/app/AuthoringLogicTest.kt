package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.LlmBaseUrlEntry
import dev.gyattodash.decoder.LlmModels
import dev.gyattodash.decoder.LlmModelsResult
import dev.gyattodash.decoder.LlmProviderConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure logic of the #76 authoring UI: launch intents, lineage, names, settings, image policy. */
class AuthoringLogicTest {

    @Test
    fun `launch extras parse to home, reopened conversation, new chat or revise target`() {
        val home = parseAuthoringLaunch(
            conversationId = null,
            targetKindWire = null,
            entryId = null,
            entryName = null,
            currentDesignJson = null,
            startNewChat = false,
        )
        assertFalse(home.openChat)
        assertFalse(home.target.kind != ConversationTargetKind.UNSET)

        val reopened = parseAuthoringLaunch(
            conversationId = "  conv-1  ",
            targetKindWire = "gauge",
            entryId = "ignored",
            entryName = "Ignored",
            currentDesignJson = "{}",
            startNewChat = false,
        )
        assertTrue(reopened.openChat)
        assertEquals("conv-1", reopened.conversationId)
        assertEquals(ConversationTargetKind.UNSET, reopened.target.kind)

        val newChat = parseAuthoringLaunch(
            conversationId = "conv-1",
            targetKindWire = null,
            entryId = null,
            entryName = null,
            currentDesignJson = null,
            startNewChat = true,
        )
        assertTrue(newChat.openChat)
        assertEquals(null, newChat.conversationId)
        assertEquals(ConversationTargetKind.UNSET, newChat.target.kind)

        val revise = parseAuthoringLaunch(
            conversationId = null,
            targetKindWire = "dashboard",
            entryId = "dash-1",
            entryName = " Track ",
            currentDesignJson = "{\"kind\":\"gdash\"}",
            startNewChat = false,
        )
        assertTrue(revise.openChat)
        assertEquals(null, revise.conversationId)
        assertEquals(ConversationTargetKind.DASHBOARD, revise.target.kind)
        assertEquals("dash-1", revise.target.linkedEntryId)
        assertEquals("Track", revise.target.linkedName)
        assertEquals("{\"kind\":\"gdash\"}", revise.target.currentDesignJson)

        val gauge = parseAuthoringLaunch(
            conversationId = null,
            targetKindWire = "GAUGE",
            entryId = null,
            entryName = null,
            currentDesignJson = "{\"id\":\"g\"}",
            startNewChat = false,
        )
        assertEquals(ConversationTargetKind.GAUGE, gauge.target.kind)
        assertEquals(null, gauge.target.linkedEntryId)
    }

    @Test
    fun `accepting a design binds the conversation lineage to the new entry`() {
        val initial = ConversationTarget()
        val afterGauge = AuthoringLineage.bindAccepted(
            existing = initial,
            kind = ConversationTargetKind.GAUGE,
            entryId = "g-1",
            entryName = " Oil Dial ",
            designJson = "{\"name\":\"Oil Dial\"}",
        )
        assertEquals(ConversationTargetKind.GAUGE, afterGauge.kind)
        assertEquals("g-1", afterGauge.linkedEntryId)
        assertEquals("Oil Dial", afterGauge.linkedName)
        assertEquals("{\"name\":\"Oil Dial\"}", afterGauge.currentDesignJson)

        val afterDashboard = AuthoringLineage.bindAccepted(
            existing = afterGauge,
            kind = ConversationTargetKind.DASHBOARD,
            entryId = "d-2",
            entryName = "Track Dash",
            designJson = "{\"kind\":\"gdash\"}",
        )
        assertEquals(ConversationTargetKind.DASHBOARD, afterDashboard.kind)
        assertEquals("d-2", afterDashboard.linkedEntryId)
        assertEquals("Track Dash", afterDashboard.linkedName)
        assertEquals("{\"kind\":\"gdash\"}", afterDashboard.currentDesignJson)
    }

    @Test
    fun `accepted names fall back when blank and gauge rename keeps the document valid`() {
        assertEquals("Typed", AuthoringAccept.effectiveName("  Typed  ", "Suggested", "Gauge"))
        assertEquals("Suggested", AuthoringAccept.effectiveName("   ", "Suggested", "Gauge"))
        assertEquals("Gauge", AuthoringAccept.effectiveName(null, "   ", "Gauge"))
        assertEquals(64, AuthoringAccept.effectiveName("x".repeat(80), null, "Gauge").length)

        val gauge = """
            {
              "schema_version": 2,
              "id": "g1",
              "name": "Oil",
              "data": {"channel": "oilPressure", "range": {"min": 0, "max": 120}},
              "renderer": {"id": "analog-dial"}
            }
        """.trimIndent()
        val renamed = AuthoringAccept.renameGaugeJson(gauge, "  Track Oil  ")
        val obj = Json.parseToJsonElement(renamed) as JsonObject
        assertEquals("Track Oil", obj["name"]!!.jsonPrimitive.content)
        assertTrue(GaugeLibrary.validateText(renamed) is GaugeLibrary.TextCheck.Ok)
        assertEquals(gauge, AuthoringAccept.renameGaugeJson(gauge, "   "))
        assertEquals("not json", AuthoringAccept.renameGaugeJson("not json", "Name"))
    }

    @Test
    fun `settings model options merge curated and fetched ids`() {
        val curated = LlmModels.curatedDefaults(LlmProvidersIds.OPENAI)
        val options = AuthoringSettingsLogic.modelOptions(
            LlmProvidersIds.OPENAI,
            listOf("fetched-a", curated.first(), " fetched-a ", ""),
        )
        assertEquals(curated + "fetched-a", options)
        assertEquals(
            listOf("local-model"),
            AuthoringSettingsLogic.modelOptions(LlmProvidersIds.COMPATIBLE, listOf("local-model")),
        )
    }

    @Test
    fun `reasoning effort options are provider aware with aliases and normalization`() {
        val all = listOf("", "minimal", "low", "medium", "high", "xhigh", "max")
        val google = listOf("", "minimal", "low", "medium", "high", "xhigh")
        for (alias in listOf("", "openai", " OpenAI ")) {
            assertEquals(all, AuthoringSettingsLogic.reasoningOptionsFor(alias).map { it.value })
        }
        for (alias in listOf("compatible", "openai-compatible", "OpenAI-Compatible")) {
            assertEquals(all, AuthoringSettingsLogic.reasoningOptionsFor(alias).map { it.value })
        }
        for (alias in listOf("google", "gemini", " Gemini ")) {
            assertEquals(google, AuthoringSettingsLogic.reasoningOptionsFor(alias).map { it.value })
        }
        for (alias in listOf("anthropic", "claude", " Claude ")) {
            assertEquals(listOf(""), AuthoringSettingsLogic.reasoningOptionsFor(alias).map { it.value })
        }
        assertEquals(
            listOf("Auto", "Minimal", "Low", "Medium", "High", "XHigh", "Max"),
            AuthoringSettingsLogic.reasoningOptionsFor("openai").map { it.label },
        )

        assertEquals("low", AuthoringSettingsLogic.normalizeEffortFor("openai", " LOW "))
        assertEquals("minimal", AuthoringSettingsLogic.normalizeEffortFor("openai", "minimal"))
        assertEquals("xhigh", AuthoringSettingsLogic.normalizeEffortFor("compatible", "XHigh"))
        assertEquals("max", AuthoringSettingsLogic.normalizeEffortFor("compatible", "max"))
        assertEquals("max", AuthoringSettingsLogic.normalizeEffortFor("openai", "max"))
        assertEquals("", AuthoringSettingsLogic.normalizeEffortFor("google", "max"))
        assertEquals("xhigh", AuthoringSettingsLogic.normalizeEffortFor("google", "xhigh"))
        assertEquals("", AuthoringSettingsLogic.normalizeEffortFor("anthropic", "high"))
        assertEquals("", AuthoringSettingsLogic.normalizeEffortFor("openai", "ultra"))
        assertEquals("", AuthoringSettingsLogic.normalizeEffortFor(null, null))

        // The existing stored four values keep working per provider.
        assertEquals("low", AuthoringSettingsLogic.normalizeEffortFor("openai", "low"))
        assertEquals("medium", AuthoringSettingsLogic.normalizeEffortFor("google", "medium"))
        assertEquals("high", AuthoringSettingsLogic.normalizeEffortFor("compatible", "high"))
        assertEquals("", AuthoringSettingsLogic.normalizeEffortFor("openai", ""))
        assertEquals("", AuthoringSettingsLogic.normalizeEffortFor("openai", "bogus"))
    }

    @Test
    fun `unsupported stored effort displays and sends Auto then restores on provider switch back`() {
        val stored = LlmProviderConfig(
            provider = "compatible",
            model = "m",
            reasoningEffort = "max",
        )
        val onCompatible = AuthoringSettingsLogic.reasoningChipState(stored)
        assertEquals("Reasoning: Max", onCompatible.label)
        assertEquals("max", onCompatible.effectiveEffort)

        val onGoogle = AuthoringSettingsLogic.reasoningChipState(stored.copy(provider = "google"))
        assertEquals("Reasoning: Auto", onGoogle.label)
        assertEquals("", onGoogle.effectiveEffort)
        assertTrue(onGoogle.enabled)
        assertEquals("", AuthoringSettingsLogic.normalizeEffortFor("google", stored.reasoningEffort))

        val onAnthropic = AuthoringSettingsLogic.reasoningChipState(
            stored.copy(provider = "anthropic"),
        )
        assertEquals("Reasoning: Auto", onAnthropic.label)
        assertEquals("", onAnthropic.effectiveEffort)
        assertFalse(onAnthropic.enabled)

        // Returning to a provider that accepts max restores the stored choice.
        val backOnCompatible = AuthoringSettingsLogic.reasoningChipState(stored)
        assertEquals("Reasoning: Max", backOnCompatible.label)
        assertEquals("max", backOnCompatible.effectiveEffort)
        assertEquals("max", stored.reasoningEffort)
    }

    @Test
    fun `reasoning chip state reflects provider capability and stored effort`() {
        fun config(
            provider: String,
            effort: String = "",
            thinking: Boolean = true,
        ) = LlmProviderConfig(
            provider = provider,
            model = "m",
            supportsThinking = thinking,
            reasoningEffort = effort,
        )

        val openaiHigh = AuthoringSettingsLogic.reasoningChipState(config("openai", "high"))
        assertEquals("Reasoning: High", openaiHigh.label)
        assertEquals("high", openaiHigh.effectiveEffort)
        assertTrue(openaiHigh.enabled)
        assertNull(openaiHigh.disabledReason)
        assertEquals(
            listOf("", "minimal", "low", "medium", "high", "xhigh", "max"),
            openaiHigh.availableOptions.map { it.value },
        )

        val googleMax = AuthoringSettingsLogic.reasoningChipState(config("google", "max"))
        assertEquals("Reasoning: Auto", googleMax.label)
        assertEquals("", googleMax.effectiveEffort)
        assertTrue(googleMax.enabled)
        assertNull(googleMax.disabledReason)
        assertEquals(
            listOf("", "minimal", "low", "medium", "high", "xhigh"),
            googleMax.availableOptions.map { it.value },
        )

        val thinkingOff = AuthoringSettingsLogic.reasoningChipState(
            config("compatible", "max", thinking = false),
        )
        assertEquals("Reasoning: Max", thinkingOff.label)
        assertEquals("max", thinkingOff.effectiveEffort)
        assertFalse(thinkingOff.enabled)
        assertTrue(thinkingOff.disabledReason!!.contains("Show thinking"))

        val anthropic = AuthoringSettingsLogic.reasoningChipState(config("anthropic", "high"))
        assertEquals("Reasoning: Auto", anthropic.label)
        assertEquals("", anthropic.effectiveEffort)
        assertFalse(anthropic.enabled)
        assertEquals(listOf(""), anthropic.availableOptions.map { it.value })
        assertTrue(anthropic.disabledReason!!.contains("Anthropic"))

        val loading = AuthoringSettingsLogic.reasoningChipState(null)
        assertEquals("Reasoning: Auto", loading.label)
        assertEquals("", loading.effectiveEffort)
        assertFalse(loading.enabled)
        assertNull(loading.disabledReason)
    }

    @Test
    fun `settings provider summary normalizes aliases and shows provider and model or not configured`() {
        assertEquals(
            "OpenAI · gpt-5-mini",
            AuthoringSettingsLogic.providerSummary(
                LlmProviderConfig(provider = "", model = " gpt-5-mini "),
            ),
        )
        assertEquals(
            "OpenAI · gpt-5",
            AuthoringSettingsLogic.providerSummary(
                LlmProviderConfig(provider = "openai", model = "gpt-5"),
            ),
        )
        assertEquals(
            "Anthropic · claude-sonnet-4-8",
            AuthoringSettingsLogic.providerSummary(
                LlmProviderConfig(provider = "claude", model = "claude-sonnet-4-8"),
            ),
        )
        assertEquals(
            "Google · gemini-3-pro-preview",
            AuthoringSettingsLogic.providerSummary(
                LlmProviderConfig(provider = "gemini", model = "gemini-3-pro-preview"),
            ),
        )
        assertEquals(
            "OpenAI-compatible · deepseek-chat",
            AuthoringSettingsLogic.providerSummary(
                LlmProviderConfig(provider = "openai-compatible", model = "deepseek-chat"),
            ),
        )
        assertEquals(
            "OpenAI-compatible · llama3.1",
            AuthoringSettingsLogic.providerSummary(
                LlmProviderConfig(provider = "compatible", model = "llama3.1"),
            ),
        )
        assertEquals(
            "Not configured",
            AuthoringSettingsLogic.providerSummary(
                LlmProviderConfig(provider = "openai", model = "   "),
            ),
        )
        assertEquals(
            "Not configured",
            AuthoringSettingsLogic.providerSummary(
                LlmProviderConfig(provider = "compatible", baseUrl = "http://localhost:11434"),
            ),
        )
        // Unknown provider ids keep their name in the label and fall back to
        // the OpenAI reasoning options.
        assertEquals("acme", AuthoringSettingsLogic.normalizeProvider(" ACME "))
        assertEquals("ACME · custom-model", AuthoringSettingsLogic.providerSummary(
            LlmProviderConfig(provider = "ACME", model = "custom-model"),
        ))
        assertEquals(
            listOf("", "minimal", "low", "medium", "high", "xhigh", "max"),
            AuthoringSettingsLogic.reasoningOptionsFor("acme").map { it.value },
        )
    }

    @Test
    fun `model fetch invalidation resets fetching and ignores late results even on a no-op endpoint`() {
        val endpointA = AuthoringSettingsLogic.fetchEndpoint(
            LlmProviderConfig(provider = "openai", baseUrl = ""),
        )
        val endpointB = AuthoringSettingsLogic.fetchEndpoint(
            LlmProviderConfig(provider = "compatible", baseUrl = "http://localhost:11434/v1"),
        )
        // Alias and whitespace normalization: blank/`openai` providers and
        // trimmed Base URLs produce the same endpoint key.
        assertEquals(
            endpointA,
            AuthoringSettingsLogic.fetchEndpoint(LlmProviderConfig(provider = "", baseUrl = "  ")),
        )
        assertEquals(
            endpointA,
            AuthoringSettingsLogic.fetchEndpoint(LlmProviderConfig(provider = " OpenAI ", baseUrl = "")),
        )
        assertEquals(
            AuthoringSettingsLogic.fetchEndpoint(
                LlmProviderConfig(provider = "openai", baseUrl = "https://api.openai.com/v1"),
            ),
            AuthoringSettingsLogic.fetchEndpoint(
                LlmProviderConfig(provider = "openai", baseUrl = "  https://api.openai.com/v1  "),
            ),
        )
        assertTrue(endpointA != endpointB)

        // A fetch in flight: started() bumps the token and shows Fetching….
        val started = ModelFetchState(endpoint = endpointA).started()
        assertTrue(started.fetching)
        assertNull(started.message)
        assertEquals(1, started.token)

        // A no-op invalidation (same endpoint — tapping the already-selected
        // chip with a blank Base URL) clears the in-flight flag and bumps token.
        val invalidated = started.invalidate()
        assertFalse("button must not stay stuck on Fetching…", invalidated.fetching)
        assertEquals(started.token + 1, invalidated.token)
        assertTrue(invalidated.fetchedModels.isEmpty())
        assertNull(invalidated.message)
        assertFalse(invalidated.isError)

        // The late result from the invalidated request is dropped entirely.
        val stale = invalidated.finished(
            token = started.token,
            result = LlmModelsResult.Ok(listOf("gpt-5")),
        )
        assertEquals(invalidated, stale)

        // A new endpoint invalidates with the new key and drops the old one.
        val switched = invalidated.invalidate(endpointB)
        assertEquals(endpointB, switched.endpoint)
        assertEquals(invalidated.token + 1, switched.token)
        assertEquals(switched, switched.finished(started.token, LlmModelsResult.Failed("late error")))

        // A fresh fetch for the new endpoint succeeds and populates suggestions.
        val second = switched.started()
        assertTrue(second.fetching)
        val ok = second.finished(second.token, LlmModelsResult.Ok(listOf("llama3.1")))
        assertFalse(ok.fetching)
        assertEquals(listOf("llama3.1"), ok.fetchedModels)
        assertEquals("Fetched 1 models.", ok.message)
        assertFalse(ok.isError)

        val empty = second.started().finished(second.token + 1, LlmModelsResult.Ok(emptyList()))
        assertFalse(empty.fetching)
        assertTrue(empty.fetchedModels.isEmpty())
        assertEquals("The provider returned no models.", empty.message)
        assertFalse(empty.isError)

        val failed = second.started().finished(second.token + 1, LlmModelsResult.Failed("boom"))
        assertFalse(failed.fetching)
        assertEquals("boom", failed.message)
        assertTrue(failed.isError)
        assertTrue(failed.fetchedModels.isEmpty())
    }

    @Test
    fun `manual provider switch clears base url and catalogue pick sets provider and url atomically`() {
        val configured = LlmProviderConfig(
            provider = "compatible",
            baseUrl = "https://api.deepseek.com/v1",
            model = "deepseek-chat",
        )
        for (id in listOf("openai", "anthropic", "google")) {
            val switched = AuthoringSettingsLogic.switchProvider(configured, id)
            assertEquals(id, switched.provider)
            assertEquals("", switched.baseUrl)
            assertEquals(configured.model, switched.model)
        }
        val toCompatible = AuthoringSettingsLogic.switchProvider(configured.copy(baseUrl = "https://api.openai.com/v1"), "compatible")
        assertEquals("compatible", toCompatible.provider)
        assertEquals("", toCompatible.baseUrl)

        val entry = LlmBaseUrlEntry(
            id = "minimax",
            name = "MiniMax",
            baseUrl = "https://api.minimax.io/anthropic",
            provider = "anthropic",
            protocol = "Anthropic",
        )
        val picked = AuthoringSettingsLogic.applyBaseUrlEntry(configured, entry)
        assertEquals("anthropic", picked.provider)
        assertEquals("https://api.minimax.io/anthropic", picked.baseUrl)
        assertEquals("deepseek-chat", picked.model)

        val compatibleEntry = entry.copy(
            id = "deepseek",
            baseUrl = "https://api.deepseek.com/v1",
            provider = "compatible",
            protocol = "OpenAI-compatible",
        )
        val pickedCompatible = AuthoringSettingsLogic.applyBaseUrlEntry(
            LlmProviderConfig(provider = "openai", baseUrl = "https://api.openai.com/v1"),
            compatibleEntry,
        )
        assertEquals("compatible", pickedCompatible.provider)
        assertEquals("https://api.deepseek.com/v1", pickedCompatible.baseUrl)
    }

    private object LlmProvidersIds {
        const val OPENAI = "openai"
        const val COMPATIBLE = "compatible"
    }

    @Test
    fun `image policy downsamples long edges caps photo count and names limits`() {
        assertEquals(1, AuthoringImagePolicy.sampleSizeFor(800, 600))
        assertEquals(2, AuthoringImagePolicy.sampleSizeFor(4000, 3000))
        assertEquals(4, AuthoringImagePolicy.sampleSizeFor(8000, 2000))
        assertEquals(1, AuthoringImagePolicy.sampleSizeFor(0, 100))

        assertEquals(1568 to 784, AuthoringImagePolicy.scaledDimensions(4000, 2000))
        assertEquals(1000 to 500, AuthoringImagePolicy.scaledDimensions(1000, 500))
        assertEquals(1 to 1, AuthoringImagePolicy.scaledDimensions(0, 0))

        assertEquals(4, AuthoringImagePolicy.remainingSlots(0))
        assertEquals(1, AuthoringImagePolicy.remainingSlots(3))
        assertEquals(0, AuthoringImagePolicy.remainingSlots(4))
        assertEquals(0, AuthoringImagePolicy.remainingSlots(6))
        assertTrue(AuthoringImagePolicy.capNotice().contains("4 photos"))
        assertTrue(AuthoringImagePolicy.tooLargeMessage("big.jpg").contains("big.jpg"))
        assertTrue(AuthoringImagePolicy.unreadableMessage("bad.png").contains("bad.png"))
    }
}
