package dev.gyattodash.decoder

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** A hosted definition manifest that cannot be read or does not match the schema. */
class DefinitionManifestException(message: String) : Exception(message)

/**
 * One definition published by the hosted update manifest: the ECU family, the
 * exact signature it serves, the newest revision, where its `.ini` lives and
 * the licence it carries.
 */
@Serializable
data class DefinitionManifestEntry(
    val family: EcuFamily,
    val signature: String,
    val revision: Int,
    val url: String,
    val licence: String,
    /** Optional lower-case hex SHA-256 of the `.ini` at [url]. */
    val sha256: String? = null,
)

/**
 * One hosted entry that is newer than — or absent from — what the phone stores.
 * It carries the manifest [entry] itself so the hosted fields are not copied
 * into a second shape that could drift.
 */
data class DefinitionUpdate(
    val entry: DefinitionManifestEntry,
    /** The newest installed revision of this signature, or null when none is installed. */
    val installedRevision: Int?,
    /** The id of that installed definition, or null when none is installed. */
    val installedDefinitionId: String?,
) {
    val family: EcuFamily get() = entry.family
    val signature: String get() = entry.signature
    val revision: Int get() = entry.revision
    val url: String get() = entry.url
    val licence: String get() = entry.licence
    /** Optional lower-case hex SHA-256 of the `.ini` at [url]. */
    val sha256: String? get() = entry.sha256
}

/**
 * The hosted update manifest (Spec #98, Ticket A item 6):
 *
 * ```json
 * {
 *   "schema_version": 1,
 *   "definitions": [
 *     {
 *       "family": "rusEFI",
 *       "signature": "rusEFI master.2026.06.07.proteus_f4.753206531",
 *       "revision": 3,
 *       "url": "https://.../753206531.ini",
 *       "licence": "GPL-3.0-or-later"
 *     }
 *   ]
 * }
 * ```
 *
 * Parsing and comparison are pure; fetching the manifest and the `.ini` files
 * is Ticket B. A manifest entry counts as an update when no stored definition
 * has the same signature (trimmed, case-insensitive) at that revision or newer.
 */
@Serializable
data class DefinitionManifest(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    val definitions: List<DefinitionManifestEntry> = emptyList(),
) {

    fun updatesAvailable(stored: List<EcuDefinition>): List<DefinitionUpdate> =
        definitions.mapNotNull { hosted ->
            val matching = stored.filter {
                DefinitionMatching.sameSignature(it.signature, hosted.signature)
            }
            val newest = matching.maxByOrNull { it.revision }
            if (newest != null && newest.revision >= hosted.revision) {
                null
            } else {
                DefinitionUpdate(
                    entry = hosted,
                    installedRevision = newest?.revision,
                    installedDefinitionId = newest?.id,
                )
            }
        }

    fun updateCount(stored: List<EcuDefinition>): Int = updatesAvailable(stored).size

    /** The update badge text: `N updates available` (singularly aware). */
    fun updateLabel(stored: List<EcuDefinition>): String {
        val count = updateCount(stored)
        return when (count) {
            0 -> "No updates available"
            1 -> "1 update available"
            else -> "$count updates available"
        }
    }

    /** The canonical JSON this model parses back. */
    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

        fun parse(text: String): DefinitionManifest {
            val element = try {
                json.parseToJsonElement(text)
            } catch (e: Exception) {
                throw DefinitionManifestException(
                    "The definition manifest is not valid JSON: ${e.message}",
                )
            }
            val root = element as? JsonObject
                ?: throw DefinitionManifestException("The definition manifest is not a JSON object.")
            val schema = root["schema_version"]?.let { value ->
                (value as? JsonPrimitive)?.intOrNull
                    ?: throw DefinitionManifestException("`schema_version` must be an integer.")
            } ?: 1
            if (schema != 1) {
                throw DefinitionManifestException(
                    "Definition manifest schema_version $schema is not supported; this build reads 1.",
                )
            }
            val array = root["definitions"] as? JsonArray
                ?: throw DefinitionManifestException("The definition manifest has no `definitions` array.")
            val entries = array.mapIndexed { index, value ->
                parseEntry(value, index)
            }
            return DefinitionManifest(schemaVersion = schema, definitions = entries)
        }

        private fun parseEntry(value: kotlinx.serialization.json.JsonElement, index: Int): DefinitionManifestEntry {
            val entry = value as? JsonObject
                ?: throw DefinitionManifestException("Definition ${index + 1} is not a JSON object.")
            val subject = "Definition ${index + 1}"

            fun requiredString(key: String): String {
                val primitive = entry[key] as? JsonPrimitive
                val text = primitive?.takeIf { it.isString }?.contentOrNull?.trim()
                if (text.isNullOrEmpty()) {
                    throw DefinitionManifestException("$subject has no `$key`.")
                }
                return text
            }

            val familyLabel = requiredString("family")
            val family = EcuFamily.fromLabel(familyLabel)
                ?: throw DefinitionManifestException(
                    "$subject has unknown family \"$familyLabel\".",
                )
            val signature = requiredString("signature")
            val revision = (entry["revision"] as? JsonPrimitive)?.intOrNull
                ?.takeIf { it > 0 }
                ?: throw DefinitionManifestException("$subject has no positive `revision`.")
            val url = requiredString("url")
            val licence = requiredString("licence")
            val sha256 = when (val raw = entry["sha256"]) {
                null -> null
                is kotlinx.serialization.json.JsonNull -> null
                else -> {
                    val primitive = raw as? JsonPrimitive
                    val text = primitive?.takeIf { it.isString }?.contentOrNull?.trim()
                    if (text.isNullOrEmpty()) {
                        throw DefinitionManifestException("$subject has an invalid `sha256`.")
                    }
                    text.lowercase()
                }
            }
            return DefinitionManifestEntry(
                family = family,
                signature = signature,
                revision = revision,
                url = url,
                licence = licence,
                sha256 = sha256,
            )
        }
    }
}
