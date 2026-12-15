package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeExtraction
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.HttpTransport
import dev.gyattodash.decoder.LlmError
import dev.gyattodash.decoder.LlmMessage
import dev.gyattodash.decoder.LlmProviderConfig
import dev.gyattodash.decoder.LlmProviders
import dev.gyattodash.decoder.LlmRequest
import dev.gyattodash.decoder.PastedDashboards

/**
 * The pure conversation engine behind **in-app authoring** (issue #69
 * re-scope). It keeps multi-turn context, sends the **authoring skill** as the
 * system/lead prompt, extracts one `.ltgauge` per reply defensively, and runs
 * the extracted text through the exact sandbox-gated paste reader
 * ([GaugeLibrary.validateText]) without writing anything.
 *
 * The Activity owns the preview window and the write-on-confirm step; this
 * class never writes to the library. Its dependencies — the config store, the
 * skill prompt and the HTTP transport — are injected, so app unit tests run it
 * against a fake store and a fake transport.
 */
class AuthoringChat(
    private val configStore: AuthoringConfigStore,
    private val skillPrompt: String,
    private val transport: HttpTransport,
) {
    private val conversation = mutableListOf<LlmMessage>()

    sealed interface SendResult {
        /** No usable provider settings (missing model/key/base URL). */
        data class NotConfigured(val message: String) : SendResult

        /** Network/provider failure; the conversation is unchanged so retry is clean. */
        data class Failed(val message: String) : SendResult

        /** The model replied, but no JSON object was found; conversation continues. */
        data class NoJson(val reply: String, val message: String) : SendResult

        /** The extracted document was refused by the paste reader by name. */
        data class Refused(val reply: String, val message: String) : SendResult

        /**
         * The model replied with a whole-dashboard `.gdash` bundle instead of
         * one gauge: in-app authoring is gauge-only (issue #73) and points the
         * user at the library's Paste dashboard JSON flow.
         */
        data class BundleReply(val reply: String, val message: String) : SendResult

        /** A validated gauge document ready for the preview window. */
        data class Candidate(
            val reply: String,
            val gaugeJson: String,
            val gaugeName: String,
        ) : SendResult
    }

    /** The provider-agnostic messages of the next request: skill + history + turn. */
    fun requestMessages(userText: String): List<LlmMessage> =
        listOf(LlmMessage.system(skillPrompt)) + conversation + LlmMessage.user(userText)

    /** The conversation turns kept so far (excluding the system prompt). */
    fun history(): List<LlmMessage> = conversation.toList()

    /**
     * Send one user turn. A provider reply (even a refused or non-JSON one)
     * becomes part of the history so the user can ask for a repair in the same
     * conversation; a transport/auth failure does not, so retrying sends the
     * same turn without duplicating context.
     */
    fun send(userText: String): SendResult {
        val config = configStore.load()
        val provider = try {
            LlmProviders.build(config, transport)
        } catch (e: LlmError.Config) {
            return SendResult.NotConfigured(
                "AI authoring is not configured: ${e.message}. " +
                    "Open Settings → AI authoring to set the provider, API key and model.",
            )
        }
        if (hostedProvider(config.provider) && config.apiKey.isBlank()) {
            return SendResult.NotConfigured(
                "AI authoring has no API key. Open Settings → AI authoring and enter one.",
            )
        }

        val userMessage = LlmMessage.user(userText)
        val response = try {
            provider.chat(LlmRequest(messages = requestMessages(userText)))
        } catch (e: LlmError) {
            return SendResult.Failed(e.message ?: "The provider request failed.")
        } catch (e: Exception) {
            return SendResult.Failed("The provider request failed: ${e.message}")
        }
        val reply = response.content
        conversation += userMessage
        conversation += LlmMessage.assistant(reply)

        val extracted = GaugeExtraction.extract(reply)
            ?: return SendResult.NoJson(reply, GaugeExtraction.NO_JSON_MESSAGE)
        if (PastedDashboards.isBundle(extracted.document)) {
            return SendResult.BundleReply(reply, BUNDLE_REPLY_MESSAGE)
        }
        return when (val checked = GaugeLibrary.validateText(extracted.text)) {
            is GaugeLibrary.TextCheck.Refused ->
                SendResult.Refused(reply, checked.message)
            is GaugeLibrary.TextCheck.Ok -> SendResult.Candidate(
                reply = reply,
                gaugeJson = extracted.text,
                gaugeName = GaugeFiles.name(checked.document) ?: "Gauge",
            )
        }
    }

    private fun hostedProvider(provider: String): Boolean =
        when (provider.trim().lowercase()) {
            "", "openai", "anthropic", "claude", "google", "gemini" -> true
            else -> false
        }

    companion object {
        /** The preview window's confirm action for in-app authoring (its own id). */
        const val PREVIEW_ACTION_ADD_TO_LIBRARY = "add_to_library"

        /** The preview window's confirm label for in-app authoring. */
        const val PREVIEW_CONFIRM_LABEL = "Add to library"

        /** The whole-dashboard reply notice (issue #73); in-app authoring stays gauge-only. */
        const val BUNDLE_REPLY_MESSAGE =
            "That's a whole dashboard - use Paste dashboard JSON in the library."
    }
}
