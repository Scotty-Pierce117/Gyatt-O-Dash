package dev.gyattodash.decoder

import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Outcome of fetching a provider's model list for the Settings picker. */
sealed interface LlmModelsResult {
    data class Ok(val models: List<String>) : LlmModelsResult
    data class Failed(val message: String) : LlmModelsResult
}

/**
 * Pure-JVM model-list helper for Settings' "Fetch models" button plus the
 * curated fallback list the settings UI shows before/without a fetch.
 *
 * Endpoints:
 *  - OpenAI: `GET {base}/models` (`Authorization: Bearer` when a key is set)
 *  - OpenAI-compatible: `GET {base}/models` (Bearer when set)
 *  - Anthropic: `GET {base}/v1/models` (`x-api-key`, current API version)
 *  - Google: `GET {base}/v1beta/models?key=...` (`models/` prefix stripped)
 *
 * Parsing is defensive (missing fields are skipped, ids are de-duplicated in
 * provider order) and errors are scrubbed of the endpoint URL/key.
 */
object LlmModels {

    private val parser = Json { ignoreUnknownKeys = true }

    private const val ANTHROPIC_MODELS_VERSION = "2026-10-21"

    /**
     * Editable curated fallback model ids (snapshot 2026-12), one list per
     * provider id. These are suggestions for the Settings picker only; the
     * text field stays editable and a fetched provider list replaces them.
     * The `compatible` list is intentionally empty because model ids are
     * endpoint-specific.
     */
    val DEFAULT_MODELS: Map<String, List<String>> = mapOf(
        LlmProviders.PROVIDER_OPENAI to listOf(
            "gpt-5.2",
            "gpt-5.2-chat-latest",
            "gpt-5.1",
            "gpt-5",
            "gpt-5-mini",
            "gpt-5-nano",
            "gpt-4.1",
            "gpt-4.1-mini",
            "gpt-4o",
            "o3",
            "o4-mini",
        ),
        LlmProviders.PROVIDER_ANTHROPIC to listOf(
            "claude-opus-4-8",
            "claude-sonnet-4-8",
            "claude-opus-4-7",
            "claude-sonnet-4-7",
            "claude-opus-4-6",
            "claude-sonnet-4-6",
            "claude-haiku-4-5",
            "claude-sonnet-4-5",
        ),
        LlmProviders.PROVIDER_GOOGLE to listOf(
            "gemini-3-pro-preview",
            "gemini-3-flash-preview",
            "gemini-2.5-pro",
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-2.0-flash",
        ),
        LlmProviders.PROVIDER_COMPATIBLE to emptyList(),
    )

    /** Curated editable suggestions for [provider], accepting aliases. */
    fun curatedDefaults(provider: String): List<String> =
        DEFAULT_MODELS[normalizeProvider(provider)] ?: emptyList()

    /** Fetches available model ids for [config] using [transport]. */
    fun fetch(config: LlmProviderConfig, transport: HttpTransport): LlmModelsResult {
        val provider = normalizeProvider(config.provider)
        val url: String
        val headers = linkedMapOf("Accept" to "application/json")
        when (provider) {
            LlmProviders.PROVIDER_OPENAI -> {
                url = "${normalizeBase(config.baseUrl, LlmProviders.DEFAULT_OPENAI_BASE)}/models"
                if (config.apiKey.isNotEmpty()) headers["Authorization"] = "Bearer ${config.apiKey}"
            }
            LlmProviders.PROVIDER_COMPATIBLE -> {
                if (config.baseUrl.isBlank()) {
                    return LlmModelsResult.Failed("an OpenAI-compatible provider needs a base URL")
                }
                url = "${normalizeBase(config.baseUrl, "")}/models"
                if (config.apiKey.isNotEmpty()) headers["Authorization"] = "Bearer ${config.apiKey}"
            }
            LlmProviders.PROVIDER_ANTHROPIC -> {
                url = "${normalizeAnthropicBase(config.baseUrl, LlmProviders.DEFAULT_ANTHROPIC_BASE)}/v1/models"
                headers["x-api-key"] = config.apiKey
                headers["anthropic-version"] = ANTHROPIC_MODELS_VERSION
            }
            LlmProviders.PROVIDER_GOOGLE -> {
                val base = normalizeGoogleBase(config.baseUrl, LlmProviders.DEFAULT_GOOGLE_BASE)
                val key = URLEncoder.encode(config.apiKey, "UTF-8")
                url = "$base/v1beta/models?key=$key"
            }
            else -> return LlmModelsResult.Failed(
                "unknown provider '${config.provider}' (expected: openai, anthropic, google, compatible)",
            )
        }
        val response = try {
            transport.execute(HttpRequest("GET", url, headers, ""))
        } catch (e: LlmError) {
            return LlmModelsResult.Failed(scrub(e.message ?: "request failed", url, config.apiKey))
        } catch (e: Exception) {
            return LlmModelsResult.Failed(
                "network error: ${scrub(e.message ?: e.javaClass.simpleName, url, config.apiKey)}",
            )
        }
        if (response.status !in 200..299) {
            val detail = scrub(response.body, url, config.apiKey)
            val message = when (response.status) {
                401, 403 -> "authentication failed (check API key): HTTP ${response.status}: $detail"
                429 -> "rate limited by provider: HTTP ${response.status}: $detail"
                else -> "provider returned an error: HTTP ${response.status}: $detail"
            }
            return LlmModelsResult.Failed(message)
        }
        val root = try {
            parser.parseToJsonElement(response.body)
        } catch (e: Exception) {
            return LlmModelsResult.Failed(
                "could not parse model list: ${scrub(e.message ?: "response is not JSON", url, config.apiKey)}",
            )
        }
        val ids = parseModelIds(root, stripModelsPrefix = provider == LlmProviders.PROVIDER_GOOGLE)
        return LlmModelsResult.Ok(ids)
    }

    private fun normalizeProvider(provider: String): String =
        when (provider.trim().lowercase()) {
            "", LlmProviders.PROVIDER_OPENAI -> LlmProviders.PROVIDER_OPENAI
            LlmProviders.PROVIDER_ANTHROPIC, "claude" -> LlmProviders.PROVIDER_ANTHROPIC
            LlmProviders.PROVIDER_GOOGLE, "gemini" -> LlmProviders.PROVIDER_GOOGLE
            LlmProviders.PROVIDER_COMPATIBLE, "openai-compatible" -> LlmProviders.PROVIDER_COMPATIBLE
            else -> provider.trim().lowercase()
        }

    private fun normalizeBase(configured: String, default: String): String =
        configured.trim().ifEmpty { default }.trimEnd('/')

    private fun scrub(message: String, url: String, apiKey: String): String {
        var out = message.replace(url, "[endpoint]")
            .replace(Regex("key=[^&\\s]+"), "key=[redacted]")
        if (apiKey.length >= 8) out = out.replace(apiKey, "[redacted]")
        return out
    }

    private fun parseModelIds(root: JsonElement, stripModelsPrefix: Boolean): List<String> {
        val ids = LinkedHashSet<String>()
        fun addId(raw: String?) {
            var id = raw?.trim() ?: return
            if (id.isEmpty()) return
            if (stripModelsPrefix && id.startsWith("models/")) {
                id = id.removePrefix("models/")
            }
            if (id.isNotEmpty()) ids.add(id)
        }

        fun parseEntry(entry: JsonElement) {
            when (entry) {
                is JsonPrimitive -> if (entry.isString) addId(entry.contentOrNull)
                is JsonObject -> {
                    val methods = entry["supportedGenerationMethods"] as? JsonArray
                    if (stripModelsPrefix && methods != null) {
                        val supportsGenerate = methods.any { element ->
                            (element as? JsonPrimitive)?.contentOrNull == "generateContent"
                        }
                        if (!supportsGenerate) return
                    }
                    addId(
                        (entry["id"] as? JsonPrimitive)?.contentOrNull
                            ?: (entry["name"] as? JsonPrimitive)?.contentOrNull,
                    )
                }
                else -> Unit
            }
        }

        when (root) {
            is JsonArray -> root.forEach(::parseEntry)
            is JsonObject -> {
                for (key in listOf("data", "models")) {
                    val array = root[key] as? JsonArray ?: continue
                    array.forEach(::parseEntry)
                }
            }
            else -> Unit
        }
        return ids.toList()
    }
}
