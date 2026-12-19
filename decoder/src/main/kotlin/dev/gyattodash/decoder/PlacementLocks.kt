package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The phone-side **placement lock** sidecar codec
 * (`<entryDir>/placement-locks.json`).
 *
 * Lock state is entry metadata, never part of the v2 documents or exports.
 * Placements are keyed `pageId::gaugeRef`; the file stores the set sorted so
 * the bytes are deterministic. An empty set encodes to null so the entry
 * removes the file.
 */
object PlacementLocks {

    const val KIND = "gyatt-placement-locks"
    const val VERSION = 1

    private val json = Json { ignoreUnknownKeys = true }

    fun key(pageId: String, gaugeRef: String): String = "$pageId::$gaugeRef"

    fun pageId(key: String): String? {
        val index = key.indexOf("::")
        if (index <= 0) return null
        return key.substring(0, index).takeIf { it.isNotBlank() }
    }

    fun gaugeRef(key: String): String? {
        val index = key.indexOf("::")
        if (index < 0) return null
        return key.substring(index + 2).takeIf { it.isNotBlank() }
    }

    /** The sidecar text, or null when there is nothing to store. */
    fun encode(locked: Set<String>): String? {
        if (locked.isEmpty()) return null
        val root = JsonObject(
            linkedMapOf(
                "kind" to JsonPrimitive(KIND),
                "version" to JsonPrimitive(VERSION),
                "locked" to JsonArray(locked.sorted().map { JsonPrimitive(it) }),
            ),
        )
        return root.toString()
    }

    /** Reads the sidecar; null when [text] is not a readable locks file. */
    fun decode(text: String): Set<String>? {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return null
        if ((root["kind"] as? JsonPrimitive)?.contentOrNull != KIND) return null
        val version = root["version"] as? JsonPrimitive ?: return null
        if (version.isString || version.intOrNull != VERSION) return null
        val locked = root["locked"] as? JsonArray ?: return null
        val keys = LinkedHashSet<String>()
        for (element in locked) {
            val primitive = element as? JsonPrimitive ?: return null
            if (!primitive.isString) return null
            val key = primitive.contentOrNull ?: return null
            if (pageId(key) == null || gaugeRef(key) == null) return null
            keys += key
        }
        return keys
    }
}
