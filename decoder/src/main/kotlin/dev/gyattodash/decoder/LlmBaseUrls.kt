package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Outcome of fetching the public base-URL catalogue (ADR 0011). */
sealed interface LlmBaseUrlsResult {
    data class Ok(val entries: List<LlmBaseUrlEntry>) : LlmBaseUrlsResult
    data class Failed(val message: String) : LlmBaseUrlsResult
}

/**
 * One catalogue row: a provider name, its base URL and the authoring provider
 * its protocol maps to. [protocol] is the visible tag (`Anthropic` or
 * `OpenAI-compatible`).
 */
data class LlmBaseUrlEntry(
    val id: String,
    val name: String,
    val baseUrl: String,
    val provider: String,
    val protocol: String,
)

/**
 * Pure-JVM helper for the AI authoring page's **Fetch base URLs** action
 * (ADR 0011, issue #168).
 *
 * Source: `GET https://models.dev/api.json`, a JSON object keyed by provider
 * id. Entries with no usable `api` string are hidden; malformed entries are
 * skipped rather than crashing. Protocol mapping:
 *  - `@ai-sdk/anthropic` → the Anthropic provider, with a trailing `/v1`
 *    stripped because Gyatt's Anthropic adapter appends `/v1/messages` and
 *    `/v1/models` itself.
 *  - every other entry (`@ai-sdk/openai-compatible`, `@ai-sdk/openai`,
 *    `@openrouter/ai-sdk-provider`, `merge-gateway-ai-sdk-provider`, unknown
 *    or missing `npm`) → the OpenAI-compatible provider with its URL as
 *    listed (trimmed).
 *
 * Errors are scrubbed of the catalogue URL and query keys; nothing is cached
 * across fetches.
 */
object LlmBaseUrls {

    const val CATALOGUE_URL: String = "https://models.dev/api.json"

    const val ANTHROPIC_NPM: String = "@ai-sdk/anthropic"
    const val PROTOCOL_ANTHROPIC: String = "Anthropic"
    const val PROTOCOL_OPENAI_COMPATIBLE: String = "OpenAI-compatible"

    private val parser = Json { ignoreUnknownKeys = true }

    /** Fetches the catalogue and maps it to usable picker entries. */
    fun fetch(transport: HttpTransport): LlmBaseUrlsResult {
        val url = CATALOGUE_URL
        val response = try {
            transport.execute(
                HttpRequest(
                    method = "GET",
                    url = url,
                    headers = linkedMapOf("Accept" to "application/json"),
                    body = "",
                ),
            )
        } catch (e: LlmError) {
            return LlmBaseUrlsResult.Failed(scrub(e.message ?: "request failed", url))
        } catch (e: Exception) {
            return LlmBaseUrlsResult.Failed(
                "network error: ${scrub(e.message ?: e.javaClass.simpleName, url)}",
            )
        }
        if (response.status !in 200..299) {
            val detail = scrub(response.body, url)
            val message = when (response.status) {
                401, 403 -> "catalogue refused the request: HTTP ${response.status}: $detail"
                429 -> "rate limited by catalogue: HTTP ${response.status}: $detail"
                else -> "catalogue returned an error: HTTP ${response.status}: $detail"
            }
            return LlmBaseUrlsResult.Failed(message)
        }
        val root = try {
            parser.parseToJsonElement(response.body)
        } catch (e: Exception) {
            return LlmBaseUrlsResult.Failed(
                "could not parse base URL catalogue: ${scrub(e.message ?: "response is not JSON", url)}",
            )
        }
        val obj = root as? JsonObject
            ?: return LlmBaseUrlsResult.Failed(
                "could not parse base URL catalogue: response is not a JSON object",
            )
        return LlmBaseUrlsResult.Ok(parseEntries(obj))
    }

    /**
     * Case-insensitive filter over the catalogue rows: matches the provider id,
     * name or base URL. A blank query returns every entry.
     */
    fun search(entries: List<LlmBaseUrlEntry>, query: String): List<LlmBaseUrlEntry> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return entries
        return entries.filter { entry ->
            entry.id.lowercase().contains(needle) ||
                entry.name.lowercase().contains(needle) ||
                entry.baseUrl.lowercase().contains(needle)
        }
    }

    /** Strips a trailing `/v1` (and trailing slashes) from an Anthropic URL. */
    internal fun stripAnthropicV1(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        return if (trimmed.endsWith("/v1")) trimmed.removeSuffix("/v1").trimEnd('/') else trimmed
    }

    private fun parseEntries(root: JsonObject): List<LlmBaseUrlEntry> {
        val entries = ArrayList<LlmBaseUrlEntry>()
        val seenIds = HashSet<String>()
        for ((rawId, value) in root) {
            val id = rawId.trim()
            if (id.isEmpty()) continue
            val obj = value as? JsonObject ?: continue
            val api = stringField(obj["api"])?.trim()
            if (api.isNullOrEmpty()) continue
            // Keys that differ only in surrounding whitespace map to the same
            // picker id: among emitted entries keep the first valid one so
            // LazyColumn keys stay unique. Hidden/malformed entries never
            // consume an id and cannot suppress a later valid entry.
            if (!seenIds.add(id)) continue
            val name = stringField(obj["name"])?.trim()?.takeIf { it.isNotEmpty() } ?: id
            val npm = stringField(obj["npm"])?.trim().orEmpty()
            if (npm == ANTHROPIC_NPM) {
                entries += LlmBaseUrlEntry(
                    id = id,
                    name = name,
                    baseUrl = stripAnthropicV1(api),
                    provider = LlmProviders.PROVIDER_ANTHROPIC,
                    protocol = PROTOCOL_ANTHROPIC,
                )
            } else {
                entries += LlmBaseUrlEntry(
                    id = id,
                    name = name,
                    baseUrl = api,
                    provider = LlmProviders.PROVIDER_COMPATIBLE,
                    protocol = PROTOCOL_OPENAI_COMPATIBLE,
                )
            }
        }
        return entries
    }

    private fun stringField(element: JsonElement?): String? {
        val primitive = element as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        return primitive.contentOrNull
    }

    private fun scrub(message: String, url: String): String =
        message.replace(url, "[endpoint]")
            .replace(Regex("key=[^&\\s]+"), "key=[redacted]")
}
