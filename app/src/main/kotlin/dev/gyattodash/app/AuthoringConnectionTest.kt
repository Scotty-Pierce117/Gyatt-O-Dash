package dev.gyattodash.app

import dev.gyattodash.decoder.HttpTransport
import dev.gyattodash.decoder.LlmError
import dev.gyattodash.decoder.LlmMessage
import dev.gyattodash.decoder.LlmProviderConfig
import dev.gyattodash.decoder.LlmProviders
import dev.gyattodash.decoder.LlmRequest
import java.security.MessageDigest

/**
 * Result of the **connection test** probe (issue #170): a non-blank reply
 * completed through the streaming provider path, measured with an injectable
 * clock, or a scrubbed failure message.
 */
sealed interface ConnectionTestResult {
    data class Success(val latencyMs: Long, val reply: String) : ConnectionTestResult

    data class Failed(val message: String) : ConnectionTestResult
}

/**
 * Pure-JVM **connection test** probe (issue #170). A minimal `Reply with OK.`
 * request goes through the same streaming provider path authoring uses, with
 * reasoning off and a tiny max-token budget, using the supplied config (the
 * on-screen active profile captured at click). It never reads or writes
 * conversations/history, never touches a config store and never logs a key.
 */
object AuthoringConnectionTest {
    const val PROBE_PROMPT = "Reply with OK."
    const val PROBE_MAX_TOKENS = 64
    const val TESTING_MESSAGE = "Testing…"

    /**
     * Runs the probe. Readiness is checked first (same rules as the authoring
     * chat); invalid configs fail without calling [transport]. Success requires
     * the stream to complete with a non-blank reply.
     */
    fun probe(
        config: LlmProviderConfig,
        transport: HttpTransport,
        nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    ): ConnectionTestResult {
        AuthoringReadiness.error(config)?.let { return ConnectionTestResult.Failed(it) }
        val started = nowMs()
        // Capture the on-screen values with reasoning off; never send the
        // profile's or chat's reasoning effort through the probe.
        val probeConfig = config.copy(reasoningEffort = "")
        val provider = try {
            LlmProviders.build(probeConfig, transport)
        } catch (e: LlmError) {
            return ConnectionTestResult.Failed(
                scrub(e.message ?: "The provider request failed.", config),
            )
        } catch (e: Exception) {
            return ConnectionTestResult.Failed(
                scrub(e.message ?: e.javaClass.simpleName, config),
            )
        }
        val request = LlmRequest(
            messages = listOf(LlmMessage.user(PROBE_PROMPT)),
            maxTokens = PROBE_MAX_TOKENS,
            reasoningEnabled = false,
            reasoningEffort = "",
        )
        return try {
            val response = provider.stream(request, onEvent = {})
            val reply = response.content.trim()
            if (reply.isEmpty()) {
                ConnectionTestResult.Failed("The provider returned an empty reply.")
            } else {
                val latencyMs = (nowMs() - started).coerceAtLeast(0L)
                ConnectionTestResult.Success(latencyMs = latencyMs, reply = reply)
            }
        } catch (e: LlmError.Cancelled) {
            ConnectionTestResult.Failed("The connection test was cancelled.")
        } catch (e: LlmError) {
            ConnectionTestResult.Failed(
                scrub(e.message ?: "The provider request failed.", config),
            )
        } catch (e: Exception) {
            ConnectionTestResult.Failed(
                scrub(e.message ?: e.javaClass.simpleName, config),
            )
        }
    }

    /** Scrubs the API key, configured base URL, any URL and `key=` query values from an error. */
    fun scrub(message: String, config: LlmProviderConfig): String {
        var out = message
        val baseUrl = config.baseUrl.trim()
        if (baseUrl.isNotEmpty()) {
            out = out.replace(baseUrl, "[endpoint]")
            val trimmed = baseUrl.trimEnd('/')
            if (trimmed.isNotEmpty() && trimmed != baseUrl) {
                out = out.replace(trimmed, "[endpoint]")
            }
        }
        val key = config.apiKey.trim()
        if (key.isNotEmpty()) out = out.replace(key, "[redacted]")
        out = out.replace(Regex("https?://[^\\s\"']+"), "[endpoint]")
        out = out.replace(Regex("key=[^&\\s]+"), "key=[redacted]")
        out = out.replace(Regex("(?i)Bearer\\s+\\S+"), "Bearer [redacted]")
        return out
    }

    /** Success status card copy: `Connected — Provider · model replied in N ms.` */
    fun connectedMessage(provider: String, model: String, latencyMs: Long): String =
        "Connected — ${AuthoringSettingsLogic.providerLabel(provider)} · ${model.trim()} " +
            "replied in $latencyMs ms."

    fun failedMessage(error: String): String = "Connection failed: $error"

    /**
     * Stable identity of everything the probe sends. The UI invalidates its
     * probe state (and drops late results) whenever this changes: profile
     * switch, rename or any tested field edit. The API key is represented by
     * its SHA-256 digest so the UI cursor never retains a second raw-key copy.
     */
    fun profileFingerprint(profile: AiProfile): String = listOf(
        profile.id,
        profile.name,
        profile.provider,
        profile.baseUrl,
        apiKeyDigest(profile.apiKey),
        profile.model,
        profile.supportsImages.toString(),
        profile.supportsThinking.toString(),
    ).joinToString("\u0000")

    private fun apiKeyDigest(key: String): String {
        if (key.isEmpty()) return ""
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
        val hex = CharArray(digest.size * 2)
        val alphabet = "0123456789abcdef"
        for (i in digest.indices) {
            val value = digest[i].toInt() and 0xff
            hex[i * 2] = alphabet[value ushr 4]
            hex[i * 2 + 1] = alphabet[value and 0x0f]
        }
        return "sha256:" + String(hex)
    }
}

enum class ConnectionTestPhase { Idle, Testing, Success, Failure }

/**
 * Pure UI cursor for the AI authoring page's connection test (issue #170),
 * mirroring [ModelFetchState]: one token-guarded test at a time, the Test
 * button is disabled while [testing], and [invalidate] clears any result and
 * bumps [token] so a late result from an old profile/field snapshot is dropped.
 */
data class ConnectionTestState(
    val fingerprint: String = "",
    val testing: Boolean = false,
    val result: ConnectionTestResult? = null,
    val token: Int = 0,
) {
    val phase: ConnectionTestPhase
        get() = when {
            testing -> ConnectionTestPhase.Testing
            result is ConnectionTestResult.Success -> ConnectionTestPhase.Success
            result is ConnectionTestResult.Failed -> ConnectionTestPhase.Failure
            else -> ConnectionTestPhase.Idle
        }

    val canTest: Boolean get() = !testing

    /**
     * Returns a state valid for [currentFingerprint]: when the stored
     * fingerprint differs (profile switch, rename or edited tested field), the
     * prior result/testing flag is cleared synchronously before rendering and
     * [token] is bumped so a late result from the old snapshot is ignored.
     */
    fun forFingerprint(currentFingerprint: String): ConnectionTestState =
        if (fingerprint == currentFingerprint) this else invalidate(currentFingerprint)

    fun invalidate(nextFingerprint: String = fingerprint): ConnectionTestState = copy(
        fingerprint = nextFingerprint,
        testing = false,
        result = null,
        token = token + 1,
    )

    fun started(fingerprint: String = this.fingerprint): ConnectionTestState = copy(
        fingerprint = fingerprint,
        testing = true,
        result = null,
        token = token + 1,
    )

    /** Applies a result only when it belongs to the current [token]. */
    fun finished(token: Int, result: ConnectionTestResult): ConnectionTestState {
        if (token != this.token) return this
        return copy(testing = false, result = result)
    }
}
