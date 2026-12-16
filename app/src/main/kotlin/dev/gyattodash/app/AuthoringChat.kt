package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeExtraction
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.HttpTransport
import dev.gyattodash.decoder.LlmAttachment
import dev.gyattodash.decoder.LlmError
import dev.gyattodash.decoder.LlmMessage
import dev.gyattodash.decoder.LlmProvider
import dev.gyattodash.decoder.LlmProviderConfig
import dev.gyattodash.decoder.LlmProviders
import dev.gyattodash.decoder.LlmRequest
import dev.gyattodash.decoder.LlmStreamEvent
import dev.gyattodash.decoder.PastedDashboards
import dev.gyattodash.decoder.StreamCancellation

/**
 * The pure conversation engine behind **in-app authoring** (issue #69
 * re-scope, extended by #77). It keeps multi-turn context, sends the
 * **authoring skill** as the system/lead prompt, streams provider replies
 * (thinking and visible text kept separate), extracts one document per reply
 * defensively, and runs gauges through [GaugeLibrary.validateText] and whole
 * dashboards through [PastedDashboards.validate] without writing anything.
 *
 * The Activity owns the preview window and the write-on-confirm step; this
 * class never writes to the library. Its dependencies — the config store, the
 * skill prompt and the HTTP transport — are injected, so app unit tests run it
 * against a fake store and a fake transport.
 *
 * ## Legacy vs streaming API
 * - [send] preserves the original synchronous Chat Completions path used by
 *   the current `AuthoringActivity`; valid dashboard bundles now return
 *   [SendResult.CandidateDashboard] instead of the retired [SendResult.BundleReply]
 *   (the old subtype/constant remain for source compatibility).
 * - [sendStreaming] is the API for the #76 chat UI: it streams
 *   [LlmStreamEvent.ThinkingDelta]/[LlmStreamEvent.TextDelta], accepts image
 *   attachments, an optional current-design context, and a
 *   [StreamCancellation] Stop handle. A user+assistant turn is committed to
 *   [history] only when the stream completes; failure or cancellation leaves
 *   the conversation unchanged so the caller can record a notice and retry.
 *   Partial JSON is never parsed or validated mid-stream.
 */
class AuthoringChat(
    private val configStore: AuthoringConfigStore,
    private val skillPrompt: String,
    private val transport: HttpTransport,
) {
    private val conversation = mutableListOf<LlmMessage>()

    /**
     * Deliberately non-sealed so the pre-#76 Activity's existing exhaustive-
     * looking `when` keeps compiling while #77 adds [CandidateDashboard] and
     * [Cancelled].
     */
    interface SendResult {
        /** No usable provider settings (missing model/key/base URL). */
        data class NotConfigured(val message: String) : SendResult

        /** Network/provider failure; the conversation is unchanged so retry is clean. */
        data class Failed(val message: String) : SendResult

        /** The user pressed Stop; the conversation is unchanged. */
        data class Cancelled(val message: String = "Stopped.") : SendResult

        /** The model replied, but no JSON object was found; conversation continues. */
        data class NoJson(
            val reply: String,
            val message: String,
            val thinking: String? = null,
            val reasoningMeta: String? = null,
        ) : SendResult

        /** The extracted document was refused by the paste/dashboard reader by name. */
        data class Refused(
            val reply: String,
            val message: String,
            val thinking: String? = null,
            val reasoningMeta: String? = null,
        ) : SendResult

        /**
         * Retired legacy notice (issue #73); kept only so old callers/tests
         * still compile. Valid dashboard bundles now return [CandidateDashboard].
         */
        data class BundleReply(val reply: String, val message: String) : SendResult

        /** A validated gauge document ready for the preview window. */
        data class Candidate(
            val reply: String,
            val gaugeJson: String,
            val gaugeName: String,
            val thinking: String? = null,
            val reasoningMeta: String? = null,
        ) : SendResult

        /** A structurally validated whole-dashboard bundle ready for staging/preview. */
        data class CandidateDashboard(
            val reply: String,
            val dashboardJson: String,
            val suggestedName: String,
            val thinking: String? = null,
            val reasoningMeta: String? = null,
        ) : SendResult
    }

    /** Options for one streaming user turn (all optional). */
    data class StreamOptions(
        /** Compressed image attachments for the user's turn. */
        val attachments: List<LlmAttachment> = emptyList(),
        /** Existing design JSON the user is revising (auto-attached to request). */
        val currentDesignJson: String? = null,
        /** "gauge" or "dashboard" for the current-design instruction wording. */
        val currentDesignKind: String = "",
        /** Fallback suggested name when the document carries none/blank. */
        val fallbackName: String? = null,
        val cancellation: StreamCancellation? = null,
        val maxTokens: Int? = null,
        val reasoningEnabled: Boolean? = null,
        val reasoningEffort: String? = null,
    )

    private sealed interface ProviderCheck {
        data class Ok(val provider: LlmProvider) : ProviderCheck
        data class Error(val result: SendResult) : ProviderCheck
    }

    /** The provider-agnostic messages of the next request: skill + history + turn. */
    fun requestMessages(userText: String): List<LlmMessage> =
        listOf(LlmMessage.system(skillPrompt)) + conversation + LlmMessage.user(userText)

    /** The conversation turns kept so far (excluding the system prompt). */
    fun history(): List<LlmMessage> = conversation.toList()

    /** Replaces the in-memory history, e.g. when reopening a stored conversation. */
    fun setHistory(messages: List<LlmMessage>) {
        conversation.clear()
        conversation.addAll(messages.filter { !it.role.equals("system", ignoreCase = true) })
    }

    /** Starts a fresh conversation in the same engine instance. */
    fun clearHistory() {
        conversation.clear()
    }

    /**
     * Legacy synchronous send. A provider reply (even a refused or non-JSON
     * one) becomes part of the history so the user can ask for a repair in the
     * same conversation; a transport/auth failure does not, so retrying sends
     * the same turn without duplicating context.
     */
    fun send(userText: String): SendResult {
        val config = configStore.load()
        val provider = when (val checked = providerFor(config)) {
            is ProviderCheck.Error -> return checked.result
            is ProviderCheck.Ok -> checked.provider
        }
        val userMessage = LlmMessage.user(userText)
        val response = try {
            provider.chat(LlmRequest(messages = requestMessages(userText)))
        } catch (e: LlmError.Cancelled) {
            return SendResult.Cancelled()
        } catch (e: LlmError) {
            return SendResult.Failed(e.message ?: "The provider request failed.")
        } catch (e: Exception) {
            return SendResult.Failed("The provider request failed: ${e.message}")
        }
        val reply = response.content
        conversation += userMessage
        conversation += LlmMessage.assistant(
            content = reply,
            thinking = response.thinking,
            reasoningMeta = response.reasoningMeta,
        )
        return analyzeReply(
            reply = reply,
            fallbackName = null,
            thinking = response.thinking,
            reasoningMeta = response.reasoningMeta,
        )
    }

    /**
     * Streaming send for the #76 chat UI.
     *
     * [onEvent] receives [LlmStreamEvent.ThinkingDelta] and
     * [LlmStreamEvent.TextDelta] as they arrive. The caller may cancel through
     * `options.cancellation`; a cancelled or failed turn leaves [history]
     * unchanged and returns [SendResult.Cancelled]/[SendResult.Failed], so the
     * caller records a notice without poisoning the transcript. The assistant
     * turn is committed only after the provider completes, then the complete
     * visible reply is extracted/validated exactly like paste.
     */
    fun sendStreaming(
        userText: String,
        options: StreamOptions = StreamOptions(),
        onEvent: (LlmStreamEvent) -> Unit = {},
    ): SendResult {
        val config = configStore.load()
        val provider = when (val checked = providerFor(config)) {
            is ProviderCheck.Error -> return checked.result
            is ProviderCheck.Ok -> checked.provider
        }
        val userMessage = LlmMessage.user(userText, attachments = options.attachments)
        val requestUser = userMessage.copy(
            content = composeUserContent(
                userText = userText,
                currentDesignJson = options.currentDesignJson,
                currentDesignKind = options.currentDesignKind,
            ),
        )
        val requestMessages = listOf(LlmMessage.system(skillPrompt)) + conversation + requestUser
        val request = LlmRequest(
            messages = requestMessages,
            maxTokens = options.maxTokens,
            reasoningEnabled = options.reasoningEnabled,
            reasoningEffort = options.reasoningEffort,
        )
        val response = try {
            provider.stream(
                request = request,
                onEvent = onEvent,
                cancellation = options.cancellation,
            )
        } catch (e: LlmError.Cancelled) {
            return SendResult.Cancelled()
        } catch (e: LlmError) {
            if (options.cancellation?.isCancelled == true) return SendResult.Cancelled()
            return SendResult.Failed(e.message ?: "The provider request failed.")
        } catch (e: Exception) {
            if (options.cancellation?.isCancelled == true) return SendResult.Cancelled()
            return SendResult.Failed("The provider request failed: ${e.message}")
        }
        if (options.cancellation?.isCancelled == true) return SendResult.Cancelled()
        val reply = response.content
        conversation += userMessage
        conversation += LlmMessage.assistant(
            content = reply,
            thinking = response.thinking,
            reasoningMeta = response.reasoningMeta,
        )
        return analyzeReply(
            reply = reply,
            fallbackName = options.fallbackName,
            thinking = response.thinking,
            reasoningMeta = response.reasoningMeta,
        )
    }

    /** Convenience overload for callers that don't need a [StreamOptions] value. */
    fun sendStreaming(
        userText: String,
        attachments: List<LlmAttachment>,
        currentDesignJson: String? = null,
        currentDesignKind: String = "",
        fallbackName: String? = null,
        cancellation: StreamCancellation? = null,
        onEvent: (LlmStreamEvent) -> Unit = {},
    ): SendResult = sendStreaming(
        userText = userText,
        options = StreamOptions(
            attachments = attachments,
            currentDesignJson = currentDesignJson,
            currentDesignKind = currentDesignKind,
            fallbackName = fallbackName,
            cancellation = cancellation,
        ),
        onEvent = onEvent,
    )

    private fun providerFor(config: LlmProviderConfig): ProviderCheck {
        val provider = try {
            LlmProviders.build(config, transport)
        } catch (e: LlmError.Config) {
            return ProviderCheck.Error(
                SendResult.NotConfigured(
                    "AI authoring is not configured: ${e.message}. " +
                        "Open Settings → AI authoring to set the provider, API key and model.",
                ),
            )
        }
        if (hostedProvider(config.provider) && config.apiKey.isBlank()) {
            return ProviderCheck.Error(
                SendResult.NotConfigured(
                    "AI authoring has no API key. Open Settings → AI authoring and enter one.",
                ),
            )
        }
        return ProviderCheck.Ok(provider)
    }

    private fun composeUserContent(
        userText: String,
        currentDesignJson: String?,
        currentDesignKind: String,
    ): String {
        val design = currentDesignJson?.trim()?.takeIf { it.isNotEmpty() } ?: return userText
        val kind = currentDesignKind.trim().lowercase().takeIf { it.isNotEmpty() } ?: "design"
        return buildString {
            append(userText)
            append("\n\n")
            append("Here is the current ").append(kind).append(" design JSON:\n```json\n")
            append(design)
            append("\n```\n")
            append(
                "The user is revising this existing design. Return the complete revised " +
                    "document JSON in your reply (a full replacement, not a diff or partial snippet).",
            )
        }
    }

    private fun analyzeReply(
        reply: String,
        fallbackName: String?,
        thinking: String?,
        reasoningMeta: String?,
    ): SendResult {
        val extracted = GaugeExtraction.extract(reply)
            ?: return SendResult.NoJson(
                reply = reply,
                message = GaugeExtraction.NO_JSON_MESSAGE,
                thinking = thinking,
                reasoningMeta = reasoningMeta,
            )
        if (PastedDashboards.isBundle(extracted.document)) {
            return when (val checked = PastedDashboards.validate(extracted.text)) {
                is PastedDashboards.Check.Refused -> SendResult.Refused(
                    reply = reply,
                    message = checked.message,
                    thinking = thinking,
                    reasoningMeta = reasoningMeta,
                )
                is PastedDashboards.Check.Ok -> SendResult.CandidateDashboard(
                    reply = reply,
                    dashboardJson = extracted.text,
                    suggestedName = AuthoringConversations.suggestedName(
                        candidateName = checked.dashboard.name,
                        fallback = fallbackName,
                        default = "Dashboard",
                    ),
                    thinking = thinking,
                    reasoningMeta = reasoningMeta,
                )
            }
        }
        return when (val checked = GaugeLibrary.validateText(extracted.text)) {
            is GaugeLibrary.TextCheck.Refused -> SendResult.Refused(
                reply = reply,
                message = checked.message,
                thinking = thinking,
                reasoningMeta = reasoningMeta,
            )
            is GaugeLibrary.TextCheck.Ok -> SendResult.Candidate(
                reply = reply,
                gaugeJson = extracted.text,
                gaugeName = GaugeFiles.name(checked.document) ?: "Gauge",
                thinking = thinking,
                reasoningMeta = reasoningMeta,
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

        /** Retired whole-dashboard reply notice (issue #73); kept for compatibility. */
        const val BUNDLE_REPLY_MESSAGE =
            "That's a whole dashboard - use Paste dashboard JSON in the library."
    }
}
