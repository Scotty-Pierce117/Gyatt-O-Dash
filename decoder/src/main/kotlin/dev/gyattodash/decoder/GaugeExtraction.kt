package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Defensive extraction of the `.ltgauge` document from a model reply (issue
 * #69 re-scope). Models wrap JSON in markdown fences and surround it with
 * prose; this strips all of that and finds the complete JSON object.
 *
 * It does not decide whether the object is a *valid* gauge — that is
 * [GaugeLibrary.validateText]'s job, the exact reader the paste field uses.
 * When no JSON object is found at all, the reply gets an honest message and
 * the conversation continues.
 */
object GaugeExtraction {

    data class Extracted(val text: String, val document: JsonObject)

    const val NO_JSON_MESSAGE =
        "The model's reply did not contain a valid JSON object. " +
            "Ask it to reply with the complete .ltgauge JSON and nothing else."

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Find the best JSON object in [reply]: prefer an object shaped like a
     * gauge document (`schema_version: 2`, or having `data`/`renderer`), else
     * the first parseable JSON object. Code fences and surrounding prose are
     * ignored; null means no valid JSON object was present.
     */
    fun extract(reply: String): Extracted? {
        var best: Extracted? = null
        var bestScore = -1
        var index = 0
        while (index < reply.length) {
            if (reply[index] != '{') {
                index++
                continue
            }
            val end = findBalancedEnd(reply, index)
            if (end == null) {
                index++
                continue
            }
            val candidate = reply.substring(index, end + 1)
            val parsed = runCatching {
                json.parseToJsonElement(candidate) as? JsonObject
            }.getOrNull()
            if (parsed != null) {
                val score = score(parsed)
                if (score > bestScore) {
                    best = Extracted(candidate, parsed)
                    bestScore = score
                }
                // Skip the whole object so its nested objects are not
                // mistaken for separate candidates.
                index = end + 1
            } else {
                // Not valid JSON at this brace (prose punctuation, for
                // example): a real object may start inside it.
                index++
            }
        }
        return best
    }

    private fun score(document: JsonObject): Int {
        // A whole-dashboard bundle (issue #73) outranks stray prose objects;
        // in-app authoring recognises it and points at Paste dashboard JSON.
        if (document["kind"] == JsonPrimitive("gdash") || document["pages"] is JsonArray) return 3
        val schema = (document["schema_version"] as? JsonPrimitive)?.intOrNull
        if (schema == 2) return 2
        if (document["data"] is JsonObject && document["renderer"] is JsonObject) return 1
        if (schema != null) return 1
        return 0
    }

    /**
     * The index of the `}` matching the `{` at [start], or null when the
     * braces never balance. String literals and escapes are respected so a
     * brace inside a name or painter source does not close the object early.
     */
    private fun findBalancedEnd(text: String, start: Int): Int? {
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until text.length) {
            val char = text[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
                continue
            }
            when (char) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
        }
        return null
    }
}
