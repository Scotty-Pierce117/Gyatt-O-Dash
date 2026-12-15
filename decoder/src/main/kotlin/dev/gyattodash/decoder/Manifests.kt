package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The pieces a **from-scratch** dashboard needs from a donor bundle
 * (ADR 0004: "From-scratch dashes clone a manifest").
 *
 * A phone-authored dash never saw a desktop export, so it has no Baseline to
 * re-bundle against. It borrows another entry's decode contract instead — the
 * `channels` block cloned **verbatim**, plus the `source`/`viewport` hints the
 * export copies — and owns everything else: its documents are the dashboard.
 *
 * Pure string/JSON work, so the JVM tests cover the clone byte for byte.
 */
internal object Manifests {

    private val json = Json { ignoreUnknownKeys = true }

    /** The identity pattern [Bundle.parse] enforces, as a slug's target. */
    private const val MAX_ID_LENGTH = 64

    /**
     * A name as a document id: lowercase ASCII alphanumerics, runs of anything
     * else collapsed to one `-`, no leading/trailing separator, at most 64
     * characters. A name with nothing usable left becomes [fallback].
     *
     * This is the same shape LibreTune slugs a dashboard's library filename to
     * (spec: `dashboard_id`), so a phone-authored id is indistinguishable from
     * an imported one. The gauge palette uses the same rule with `gauge` as its
     * fallback, so a saved gauge's file name is the same kind of id.
     */
    fun slug(name: String, fallback: String = "dashboard"): String {
        val out = StringBuilder(name.length)
        for (char in name.lowercase()) {
            val safe = char in 'a'..'z' || char in '0'..'9'
            if (!safe && (out.isEmpty() || out.last() == '-')) continue
            out.append(if (safe) char else '-')
        }
        val trimmed = out.toString().trim('-').take(MAX_ID_LENGTH).trimEnd('-')
        return trimmed.ifEmpty { fallback }
    }

    /**
     * The smallest `DashFile` the v2 model accepts: a schema version, a name
     * and one empty page. No instances and no gauges — zero gauges reach
     * nothing, which is a valid (empty) closure.
     */
    fun minimalDash(name: String): JsonObject = JsonObject(
        linkedMapOf(
            "schema_version" to JsonPrimitive(2),
            "name" to JsonPrimitive(name),
            "pages" to JsonArray(
                listOf(
                    JsonObject(
                        linkedMapOf(
                            "id" to JsonPrimitive("page-main"),
                            "name" to JsonPrimitive("Main"),
                            "items" to JsonArray(emptyList()),
                        ),
                    ),
                ),
            ),
        ),
    )

    /**
     * The **exact text** of a bundle's top-level `channels` value.
     *
     * A JSON round trip would re-order keys and re-format numbers; cloning the
     * slice keeps the donor's decode contract byte for byte. The slice is
     * checked by parsing it before it is returned, and a bundle whose key is
     * written in an unreadable way (`"\u0063hannels"`) falls through to the
     * caller's re-serialization.
     */
    fun channelsBlock(bundleText: String): String? {
        var i = 0
        fun skipWs() {
            while (i < bundleText.length && bundleText[i].isWhitespace()) i++
        }

        skipWs()
        if (i >= bundleText.length || bundleText[i] != '{') return null
        i++
        while (i < bundleText.length) {
            skipWs()
            if (i >= bundleText.length) return null
            if (bundleText[i] == '}') return null
            if (bundleText[i] != '"') return null
            val keyEnd = skipString(bundleText, i) ?: return null
            val key = bundleText.substring(i + 1, keyEnd - 1)
            i = keyEnd
            skipWs()
            if (i >= bundleText.length || bundleText[i] != ':') return null
            i++
            skipWs()
            if (i >= bundleText.length) return null
            val valueStart = i
            val valueEnd = when (bundleText[i]) {
                '{', '[' -> skipComposite(bundleText, i) ?: return null
                '"' -> skipString(bundleText, i) ?: return null
                else -> skipScalar(bundleText, i)
            }
            if (key == "channels") {
                val slice = bundleText.substring(valueStart, valueEnd)
                val parsed = runCatching { json.parseToJsonElement(slice) as? JsonObject }
                    .getOrNull()
                return if (parsed != null) slice else null
            }
            i = valueEnd
            skipWs()
            if (i < bundleText.length && bundleText[i] == ',') i++
        }
        return null
    }

    /** Returns the index just past the closing quote, or null when unterminated. */
    private fun skipString(text: String, start: Int): Int? {
        var i = start
        if (i >= text.length || text[i] != '"') return null
        i++
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i += 2
                '"' -> return i + 1
                else -> i++
            }
        }
        return null
    }

    /** Returns the index just past a balanced object/array, or null. */
    private fun skipComposite(text: String, start: Int): Int? {
        var i = start
        var depth = 0
        while (i < text.length) {
            when (text[i]) {
                '"' -> i = skipString(text, i) ?: return null
                '{', '[' -> {
                    depth++
                    i++
                }
                '}', ']' -> {
                    depth--
                    i++
                    if (depth == 0) return i
                }
                else -> i++
            }
        }
        return null
    }

    /** A number, true/false or null: everything up to the next structural comma. */
    private fun skipScalar(text: String, start: Int): Int {
        var i = start
        while (i < text.length &&
            text[i] != ',' &&
            text[i] != '}' &&
            text[i] != ']' &&
            !text[i].isWhitespace()
        ) {
            i++
        }
        return i
    }
}
