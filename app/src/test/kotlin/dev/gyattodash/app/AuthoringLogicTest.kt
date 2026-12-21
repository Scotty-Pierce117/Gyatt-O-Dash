package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.LlmModels
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `settings model options merge curated and fetched ids and map reasoning effort`() {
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
        assertEquals(
            listOf("", "low", "medium", "high"),
            AuthoringSettingsLogic.reasoningOptions.map { it.value },
        )
        assertEquals("", AuthoringSettingsLogic.normalizeEffort(null))
        assertEquals("", AuthoringSettingsLogic.normalizeEffort("minimal"))
        assertEquals("low", AuthoringSettingsLogic.normalizeEffort(" LOW "))
    }

    @Test
    fun `settings provider summary normalizes aliases and shows provider and model or not configured`() {
        assertEquals(
            "OpenAI · gpt-5-mini",
            AuthoringSettingsLogic.providerSummary(
                dev.gyattodash.decoder.LlmProviderConfig(provider = "", model = " gpt-5-mini "),
            ),
        )
        assertEquals(
            "OpenAI · gpt-5",
            AuthoringSettingsLogic.providerSummary(
                dev.gyattodash.decoder.LlmProviderConfig(provider = "openai", model = "gpt-5"),
            ),
        )
        assertEquals(
            "Anthropic · claude-sonnet-4-8",
            AuthoringSettingsLogic.providerSummary(
                dev.gyattodash.decoder.LlmProviderConfig(provider = "claude", model = "claude-sonnet-4-8"),
            ),
        )
        assertEquals(
            "Google · gemini-3-pro-preview",
            AuthoringSettingsLogic.providerSummary(
                dev.gyattodash.decoder.LlmProviderConfig(provider = "gemini", model = "gemini-3-pro-preview"),
            ),
        )
        assertEquals(
            "OpenAI-compatible · deepseek-chat",
            AuthoringSettingsLogic.providerSummary(
                dev.gyattodash.decoder.LlmProviderConfig(provider = "openai-compatible", model = "deepseek-chat"),
            ),
        )
        assertEquals(
            "OpenAI-compatible · llama3.1",
            AuthoringSettingsLogic.providerSummary(
                dev.gyattodash.decoder.LlmProviderConfig(provider = "compatible", model = "llama3.1"),
            ),
        )
        assertEquals(
            "Not configured",
            AuthoringSettingsLogic.providerSummary(
                dev.gyattodash.decoder.LlmProviderConfig(provider = "openai", model = "   "),
            ),
        )
        assertEquals(
            "Not configured",
            AuthoringSettingsLogic.providerSummary(
                dev.gyattodash.decoder.LlmProviderConfig(provider = "compatible", baseUrl = "http://localhost:11434"),
            ),
        )
    }

    @Test
    fun `manual provider switch clears base url and catalogue pick sets provider and url atomically`() {
        val configured = dev.gyattodash.decoder.LlmProviderConfig(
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

        val entry = dev.gyattodash.decoder.LlmBaseUrlEntry(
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
            dev.gyattodash.decoder.LlmProviderConfig(provider = "openai", baseUrl = "https://api.openai.com/v1"),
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
