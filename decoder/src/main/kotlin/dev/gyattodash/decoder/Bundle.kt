/**
 * The `.gdash` bundle as far as the decoder cares about it.
 *
 * The dashboard and gauges are carried verbatim and are *not* modelled here:
 * the renderer runs in the WebView and reads them itself. The decoder only needs
 * the channel manifest, plus the envelope-level facts that decide whether the
 * file is one this reader understands.
 */
package dev.gyattodash.decoder

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Reader version this build implements (`format_version` it accepts). */
const val CURRENT_READER: Int = 2

/**
 * A v1 bundle has no compatibility path: the identity rename is a clean break
 * (spec: import rule 2). The wording is pinned by `docs/spec/bundle-v2.md`.
 */
internal const val V1_REFUSAL =
    "This is a v1 `.gydash` bundle. Re-export it from LibreTune as a `.gdash` v2 bundle."

@Serializable
enum class ByteOrder { big, little }

@Serializable
enum class EntrySource { raw, expression }

@Serializable
data class RawSpec(
    val offset: Int,
    val type: String,
)

@Serializable
data class BitsSpec(
    val position: Int,
    val count: Int = 1,
)

@Serializable
data class ChannelEntry(
    val name: String,
    val source: EntrySource,
    val raw: RawSpec? = null,
    val bits: BitsSpec? = null,
    val scale: Double = 1.0,
    val translate: Double = 0.0,
    val units: String? = null,
    val expression: Expr? = null,
)

@Serializable
data class ChannelManifest(
    val envelope: String = "msEnvelope_1.0",
    @SerialName("byte_order") val byteOrder: ByteOrder = ByteOrder.big,
    @SerialName("block_size") val blockSize: Int,
    @SerialName("has_status_byte") val hasStatusByte: Boolean = true,
    val crc: String = "crc32-ieee",
    val entries: List<ChannelEntry>,
    /** The v2 dump of every INI output channel; absent in a hand-trimmed bundle. */
    val catalogue: List<ChannelEntry> = emptyList(),
)

/**
 * A value that becomes a path segment (a dashboard id, a gauge id): constrained
 * rather than sanitised, so two different ids can never land on one file.
 */
internal val FILE_ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")

/**
 * A parsed bundle. `dash` and `gauges` stay as raw JSON so that a newer
 * desktop's fields survive untouched — the phone ignores what it does not know
 * (spec: "unknown fields are ignored").
 */
class Bundle(
    val formatVersion: Int,
    val minReader: Int,
    val dashboardId: String,
    val orientation: String,
    val channels: ChannelManifest,
    val dashJson: String?,
    val gaugesJson: List<String>,
    val iniSignature: String?,
) {
    companion object {
        /** Strict enough to refuse the wrong file, permissive inside the documents. */
        private val json = Json {
            ignoreUnknownKeys = true
            classDiscriminator = "k"
        }

        private val ID_PATTERN = FILE_ID_PATTERN

        fun parse(text: String, readerVersion: Int = CURRENT_READER): Bundle {
            val probe = try {
                json.parseToJsonElement(text)
            } catch (e: Exception) {
                throw BundleException("not valid JSON: ${e.message}")
            }
            val obj = probe as? kotlinx.serialization.json.JsonObject
                ?: throw BundleException("not a JSON object")

            val kind = obj["kind"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                ?: throw BundleException("missing `kind`")
            if (kind == "gydash") throw BundleException(V1_REFUSAL)
            if (kind != "gdash") {
                throw BundleException("not a Gyatt-O-Dash bundle (kind = \"$kind\")")
            }

            val formatVersion = (obj["format_version"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.content?.toIntOrNull()
                ?: throw BundleException("missing `format_version`")
            if (formatVersion == 1) throw BundleException(V1_REFUSAL)
            if (formatVersion != CURRENT_READER) {
                throw BundleException(
                    "bundle format_version $formatVersion, this build reads $CURRENT_READER",
                )
            }

            val minReader = (obj["min_reader"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.content?.toIntOrNull() ?: CURRENT_READER
            if (minReader > readerVersion) {
                throw BundleException(
                    "bundle needs a reader of format $minReader or newer; this build is $readerVersion",
                )
            }

            // Identity lives in the envelope: `dash` has no id of its own, and
            // the desktop's library filename is what "the same dashboard" means.
            val dashboardId = (obj["dashboard_id"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.content?.takeIf { it.isNotBlank() }
                ?: throw BundleException("missing `dashboard_id`")
            // The id becomes a file name, so it is constrained rather than
            // sanitised: two different ids must never collide on disk.
            if (!ID_PATTERN.matches(dashboardId)) {
                throw BundleException(
                    "dashboard_id '$dashboardId' must be 1-64 characters of [A-Za-z0-9._-] and start alphanumeric",
                )
            }

            val channels = try {
                json.decodeFromString<ChannelManifest>(obj["channels"].toString())
            } catch (e: Exception) {
                throw BundleException("channel manifest is unusable: ${e.message}")
            }

            val signature = obj["source"]
                ?.let { it as? kotlinx.serialization.json.JsonObject }
                ?.get("ini_signature")
                ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }

            val orientation = (obj["orientation"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.content?.takeIf { it in setOf("landscape", "portrait", "sensor") }
                ?: "sensor"

            val gauges = (obj["gauges"] as? kotlinx.serialization.json.JsonArray)
                ?.map { it.toString() } ?: emptyList()
            // A gauge's id is the file name its document lands under. It is
            // constrained exactly like the dashboard id: a hand-edited bundle
            // with "id": "../../x/dash" must be refused by name, not allowed
            // to overwrite a document outside its own directory at thaw.
            for (gaugeJson in gauges) {
                val gauge = json.parseToJsonElement(gaugeJson) as? kotlinx.serialization.json.JsonObject
                    ?: throw BundleException("a gauge in `gauges` is not a JSON object")
                val gaugeId = (gauge["id"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.content?.takeIf { it.isNotBlank() }
                    ?: throw BundleException("a gauge has no `id`, so it has no document name")
                if (!FILE_ID_PATTERN.matches(gaugeId)) {
                    throw BundleException(
                        "gauge id '$gaugeId' must be 1-64 characters of [A-Za-z0-9._-] " +
                            "and start alphanumeric",
                    )
                }
            }

            return Bundle(
                formatVersion = formatVersion,
                minReader = minReader,
                dashboardId = dashboardId,
                orientation = orientation,
                channels = channels,
                dashJson = obj["dash"]?.toString(),
                gaugesJson = gauges,
                iniSignature = signature,
            )
        }
    }
}

class BundleException(message: String) : Exception(message)
