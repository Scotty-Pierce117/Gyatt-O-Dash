package dev.gyattodash.decoder

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** One channel a pasted dashboard binds that its channels source does not publish. */
data class UnresolvedBinding(
    /** The gauge or group that asked for it (e.g. `Oil pressure` or `Group "coolant"`). */
    val subject: String,
    val channel: String,
)

/** A structurally valid pasted whole-dashboard bundle, ready to stage. */
data class PastedDashboard(
    val dash: JsonObject,
    val gauges: List<JsonObject>,
    /** `viewport` from the pasted bundle when it carried one. */
    val viewport: JsonElement?,
    /** `orientation` when it was one of the three v2 hints. */
    val orientation: String?,
    val name: String,
)

/**
 * Whole-dashboard authoring's pure reader (issue #73): paste a `.gdash` v2
 * bundle authored by an LLM, validate the set structurally and all-or-nothing,
 * then (against the chosen channels source) report unresolved channel bindings
 * as non-blocking warnings.
 *
 * The pasted bundle's `channels` block is a placeholder and is ignored here:
 * the entry clones the chosen source's channels block at stage time. Structural
 * validation is therefore **source-independent** — a bundle that passes can be
 * previewed against any Baseline-bearing source, and a fault refuses before a
 * single file is written.
 */
object PastedDashboards {

    /** The same 4 MB cap as the gauge paste field (`GaugeLibrary.MAX_DOCUMENT_BYTES`). */
    const val MAX_BYTES: Long = GaugeLibrary.MAX_DOCUMENT_BYTES

    /** The all-or-nothing guards (#73): refused by name before deep validation. */
    const val MAX_PAGES: Int = 20
    const val MAX_GAUGES: Int = 200
    const val MAX_INSTANCES: Int = 500

    /** The ADR 0004 refusal when there is no imported source to clone a contract from. */
    const val NO_SOURCE_MESSAGE: String =
        "Import a .gdash first - a phone-authored dashboard needs a decode contract."

    const val TOO_LARGE: String =
        "That dashboard is larger than 4 MB — not a dashboard bundle."

    private val json = Json { ignoreUnknownKeys = true }

    private val IMAGE_KINDS = setOf("png", "gif", "svg")

    private val ORIENTATIONS = setOf("landscape", "portrait", "sensor")

    sealed interface Check {
        data class Ok(val dashboard: PastedDashboard) : Check
        data class Refused(val message: String) : Check
    }

    /**
     * Structurally validates [text] as a whole-dashboard `.gdash` v2 bundle.
     * All-or-nothing: the first fault is returned, naming its document; nothing
     * is written and the caller keeps the pasted text intact.
     */
    fun validate(text: String, readerVersion: Int = CURRENT_READER): Check {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
            return Check.Refused(TOO_LARGE)
        }
        val probe = try {
            json.parseToJsonElement(text)
        } catch (e: Exception) {
            return Check.Refused("not valid JSON: ${e.message}")
        }
        val obj = probe as? JsonObject
            ?: return Check.Refused("That dashboard is not a JSON object.")

        val kind = obj.string("kind")
            ?: return Check.Refused("missing `kind`")
        if (kind == "gydash") return Check.Refused(V1_REFUSAL)
        if (kind != "gdash") {
            return Check.Refused("not a Gyatt-O-Dash bundle (kind = \"$kind\")")
        }

        val formatVersion = (obj["format_version"] as? JsonPrimitive)?.content?.toIntOrNull()
            ?: return Check.Refused("missing `format_version`")
        if (formatVersion == 1) return Check.Refused(V1_REFUSAL)
        if (formatVersion != CURRENT_READER) {
            return Check.Refused(
                "bundle format_version $formatVersion, this build reads $CURRENT_READER",
            )
        }

        val minReader = (obj["min_reader"] as? JsonPrimitive)?.content?.toIntOrNull()
            ?: CURRENT_READER
        if (minReader > readerVersion) {
            return Check.Refused(
                "bundle needs a reader of format $minReader or newer; this build is $readerVersion",
            )
        }

        if (!obj.containsKey("channels")) {
            return Check.Refused(
                "missing `channels` block — it is ignored, but a placeholder must be present.",
            )
        }
        if (obj["channels"] !is JsonObject) {
            return Check.Refused("`channels` must be a JSON object (its contents are ignored).")
        }

        val dash = obj["dash"] as? JsonObject
            ?: return Check.Refused("`dash` must be a JSON object.")
        val gaugesArray = obj["gauges"] as? JsonArray
            ?: return Check.Refused("`gauges` must be an array.")

        if (gaugesArray.size > MAX_GAUGES) {
            return Check.Refused("Too many gauges: ${gaugesArray.size}; the limit is $MAX_GAUGES.")
        }

        val pagesArray = dash["pages"] as? JsonArray
            ?: return Check.Refused("`dash.pages` must be an array.")
        if (pagesArray.size > MAX_PAGES) {
            return Check.Refused("Too many pages: ${pagesArray.size}; the limit is $MAX_PAGES.")
        }
        val instanceCount = pagesArray.sumOf { element ->
            (element as? JsonObject)?.let { page -> (page["items"] as? JsonArray)?.size ?: 0 } ?: 0
        }
        if (instanceCount > MAX_INSTANCES) {
            return Check.Refused(
                "Too many instances: $instanceCount; the limit is $MAX_INSTANCES.",
            )
        }

        // -- gauges -------------------------------------------------------------
        val gaugeIds = HashSet<String>()
        val gauges = ArrayList<JsonObject>(gaugesArray.size)
        for ((index, element) in gaugesArray.withIndex()) {
            val gauge = element as? JsonObject
                ?: return Check.Refused("Gauge ${index + 1} is not a JSON object.")
            val gaugeName = gauge.string("name")?.takeIf { it.isNotBlank() }
            val subject = if (gaugeName != null) {
                "Gauge ${index + 1} \"$gaugeName\""
            } else {
                "Gauge ${index + 1}"
            }
            GaugeFiles.problem(gauge, subject)?.let { return Check.Refused(it) }
            val id = GaugeFiles.id(gauge)!!
            if (!gaugeIds.add(id)) {
                return Check.Refused(
                    "$subject repeats gauge id \"$id\"; every gauge in the set needs a unique id.",
                )
            }
            assetsProblem(gauge["assets"], subject)?.let { return Check.Refused(it) }
            gauges.add(gauge)
        }

        // -- dash ---------------------------------------------------------------
        val schema = (dash["schema_version"] as? JsonPrimitive)?.intOrNull
        if (schema != 2) {
            return Check.Refused("Dashboard is not a schema 2 document: `schema_version` is not 2.")
        }
        val rawName = dash.string("name")
        if (rawName.isNullOrBlank()) {
            return Check.Refused("Dashboard has no `name`.")
        }
        if (pagesArray.isEmpty()) {
            return Check.Refused("Dashboard has no pages; a dashboard needs at least one page.")
        }

        val pageIds = LinkedHashSet<String>()
        val pageRefs = HashMap<String, List<String>>()

        for ((pageIndex, element) in pagesArray.withIndex()) {
            val page = element as? JsonObject
                ?: return Check.Refused("Page ${pageIndex + 1} is not a JSON object.")
            val pageId = page.string("id")?.takeIf { it.isNotBlank() }
                ?: return Check.Refused("Page ${pageIndex + 1} has no `id`.")
            if (!pageIds.add(pageId)) {
                return Check.Refused("Duplicate page id \"$pageId\".")
            }
            val itemsElement = page["items"]
            val items: JsonArray = when {
                itemsElement == null || itemsElement is JsonNull -> JsonArray(emptyList())
                itemsElement is JsonArray -> itemsElement
                else -> return Check.Refused("Page \"$pageId\" has an `items` value that is not an array.")
            }
            val refs = ArrayList<String>(items.size)
            // Instance identity is the (page_id, gauge_ref) pair: the same
            // gauge document may be placed once on each page, but not twice on
            // one page (the model's GroupMember rule; libretune/src/dash/v2/model.rs).
            val pageInstanceRefs = HashSet<String>()
            for ((itemIndex, itemElement) in items.withIndex()) {
                val item = itemElement as? JsonObject
                    ?: return Check.Refused(
                        "Page \"$pageId\" instance ${itemIndex + 1} is not a JSON object.",
                    )
                val ref = item.string("gauge_ref")?.takeIf { it.isNotBlank() }
                    ?: return Check.Refused("Page \"$pageId\" has an instance with no `gauge_ref`.")
                if (!pageInstanceRefs.add(ref)) {
                    return Check.Refused(
                        "Page \"$pageId\" places gauge \"$ref\" twice; a gauge may appear once " +
                            "per page (it can appear on other pages).",
                    )
                }
                if (ref !in gaugeIds) {
                    return Check.Refused(
                        "Page \"$pageId\" references gauge \"$ref\", which the dashboard does not carry.",
                    )
                }
                val layout = item["layout"] as? JsonObject
                    ?: return Check.Refused("Page \"$pageId\" instance \"$ref\" has no `layout`.")
                for (field in listOf("x", "y", "w", "h")) {
                    if (finiteNumber(layout[field]) == null) {
                        return Check.Refused(
                            "Page \"$pageId\" instance \"$ref\" layout `$field` must be a finite number.",
                        )
                    }
                }
                refs.add(ref)
            }
            pageRefs[pageId] = refs
        }

        // -- groups -------------------------------------------------------------
        val groupsElement = dash["groups"]
        if (groupsElement != null && groupsElement !is JsonNull) {
            val groups = groupsElement as? JsonArray
                ?: return Check.Refused("Dashboard `groups` must be an array.")
            val groupIds = HashSet<String>()
            for ((groupIndex, element) in groups.withIndex()) {
                val group = element as? JsonObject
                    ?: return Check.Refused("Group ${groupIndex + 1} is not a JSON object.")
                val groupId = group.string("id")?.takeIf { it.isNotBlank() }
                    ?: return Check.Refused("Group ${groupIndex + 1} has no `id`.")
                if (!groupIds.add(groupId)) {
                    return Check.Refused("Duplicate group id \"$groupId\".")
                }
                val subject = "Group \"$groupId\""
                if (group.string("channel").isNullOrBlank()) {
                    return Check.Refused("$subject has no `channel`.")
                }
                for (boundary in Thresholds.BOUNDARIES) {
                    if (group.containsKey(boundary) && finiteNumber(group[boundary]) == null) {
                        return Check.Refused(
                            "$subject threshold `$boundary` must be a finite number.",
                        )
                    }
                }
                Thresholds.problem(Thresholds.of(group))?.let {
                    return Check.Refused("$subject: ${it.trimEnd('.')}.")
                }
                val jitterElement = group["jitter"]
                if (jitterElement != null && jitterElement !is JsonNull) {
                    val jitter = jitterElement as? JsonObject
                        ?: return Check.Refused("$subject `jitter` must be an object.")
                    for (boundary in Thresholds.BOUNDARIES) {
                        if (!jitter.containsKey(boundary)) continue
                        val value = finiteNumber(jitter[boundary])
                            ?: return Check.Refused(
                                "$subject jitter `$boundary` must be a finite number.",
                            )
                        if (value < 0.0) {
                            return Check.Refused(
                                "$subject jitter `$boundary` must be a non-negative margin.",
                            )
                        }
                    }
                }
                val membersElement = group["members"]
                if (membersElement != null && membersElement !is JsonNull) {
                    val members = membersElement as? JsonArray
                        ?: return Check.Refused("$subject `members` must be an array.")
                    for ((memberIndex, memberElement) in members.withIndex()) {
                        val member = memberElement as? JsonObject
                            ?: return Check.Refused(
                                "$subject member ${memberIndex + 1} is not a JSON object.",
                            )
                        val pageId = member.string("page_id")?.takeIf { it.isNotBlank() }
                            ?: return Check.Refused(
                                "$subject member ${memberIndex + 1} has no `page_id`.",
                            )
                        val refs = pageRefs[pageId]
                            ?: return Check.Refused(
                                "$subject member references page \"$pageId\", which does not exist.",
                            )
                        val ref = member.string("gauge_ref")?.takeIf { it.isNotBlank() }
                            ?: return Check.Refused(
                                "$subject member ${memberIndex + 1} has no `gauge_ref`.",
                            )
                        if (ref !in refs) {
                            return Check.Refused(
                                "$subject member references gauge \"$ref\", which is not placed " +
                                    "on page \"$pageId\".",
                            )
                        }
                    }
                }
            }
        }

        // -- dashboard-owned page images/SVGs -----------------------------------
        assetsProblem(dash["assets"], "Dashboard")?.let { return Check.Refused(it) }

        // A viewport or orientation that is absent (or carries no usable
        // aspect) falls back to the donor's hints when the set is staged.
        val viewport = (obj["viewport"] as? JsonObject)?.takeIf {
            Frames.aspectOf(it) != null
        }
        return Check.Ok(
            PastedDashboard(
                dash = dash,
                gauges = gauges,
                viewport = viewport,
                orientation = obj.string("orientation")?.takeIf { it in ORIENTATIONS },
                name = rawName,
            ),
        )
    }

    /**
     * The non-blocking binding check (#73, decision 7): each gauge bind
     * (primary channel plus its fallbacks, or a named input's channel plus its
     * fallbacks) and each group bind (channel plus its fallbacks) is one bind.
     * A bind resolves when its primary **or any fallback** is published by
     * `entries` + `catalogue` (case-insensitive, exactly as the decoder
     * resolves them); only when the primary and every fallback are absent is
     * one warning emitted, naming the bind's primary channel.
     */
    fun bindingWarnings(
        manifest: ChannelManifest,
        dashboard: PastedDashboard,
    ): List<UnresolvedBinding> {
        val known = HashSet<String>()
        for (entry in manifest.entries) known.add(entry.name.lowercase())
        for (entry in manifest.catalogue) known.add(entry.name.lowercase())

        val warnings = LinkedHashMap<String, UnresolvedBinding>()
        fun fallbackNames(element: JsonElement?): List<String> =
            (element as? JsonArray)?.mapNotNull { fallback ->
                (fallback as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            }.orEmpty()

        fun bind(subject: String, primaryRaw: String?, fallbacks: List<String>) {
            val primary = primaryRaw?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val candidates = listOf(primary) + fallbacks
            if (candidates.any { it.lowercase() in known }) return
            warnings.putIfAbsent(
                "${subject.lowercase()}\u0000${primary.lowercase()}",
                UnresolvedBinding(subject, primary),
            )
        }

        for ((index, gauge) in dashboard.gauges.withIndex()) {
            val gaugeName = gauge.string("name")?.takeIf { it.isNotBlank() }
                ?: GaugeFiles.id(gauge)
                ?: "Gauge ${index + 1}"
            val data = gauge["data"] as? JsonObject ?: continue
            bind(gaugeName, data.string("channel"), fallbackNames(data["fallbacks"]))
            (data["inputs"] as? JsonObject)?.forEach { (inputName, inputElement) ->
                val input = inputElement as? JsonObject ?: return@forEach
                val subject = "$gaugeName input \"$inputName\""
                bind(
                    subject,
                    input.string("channel"),
                    fallbackNames(input["fallbacks"]),
                )
            }
        }

        val groups = dashboard.dash["groups"] as? JsonArray
        for (element in groups.orEmpty()) {
            val group = element as? JsonObject ?: continue
            val groupId = group.string("id")?.takeIf { it.isNotBlank() } ?: continue
            bind(
                "Group \"$groupId\"",
                group.string("channel"),
                fallbackNames(group["fallbacks"]),
            )
        }

        return warnings.values.toList()
    }

    /** Whether an extracted model JSON object is a whole-dashboard bundle. */
    fun isBundle(document: JsonObject): Boolean =
        document.string("kind") == "gdash" || document["pages"] is JsonArray

    // -- internals ---------------------------------------------------------------

    private fun assetsProblem(assetsElement: JsonElement?, subject: String): String? {
        if (assetsElement == null || assetsElement is JsonNull) return null
        val assets = assetsElement as? JsonObject
            ?: return "$subject: `assets` must be an object."
        val imagesElement = assets["images"]
        if (imagesElement == null || imagesElement is JsonNull) return null
        val images = imagesElement as? JsonArray
            ?: return "$subject: `assets.images` must be an array."
        val ids = HashSet<String>()
        for ((index, element) in images.withIndex()) {
            val image = element as? JsonObject
                ?: return "$subject asset ${index + 1} is not a JSON object."
            val id = image.string("id")?.takeIf { it.isNotBlank() }
                ?: return "$subject asset ${index + 1} has no `id`."
            if (!ids.add(id)) {
                return "$subject asset id \"$id\" is repeated."
            }
            val kind = image.string("kind")?.takeIf { it.isNotBlank() }
                ?: return "$subject asset \"$id\" has no `kind`."
            if (kind !in IMAGE_KINDS) {
                return "$subject asset \"$id\" has unknown kind \"$kind\" (png, gif or svg)."
            }
            val data = image.string("data")
                ?: return "$subject asset \"$id\" has no base64 `data`."
            val bytes = try {
                Base64.getDecoder().decode(data)
            } catch (e: IllegalArgumentException) {
                return "$subject asset \"$id\" is not valid base64."
            }
            if (bytes.size > Backgrounds.MAX_IMAGE_BYTES) {
                return "$subject asset \"$id\" is ${bytes.size} bytes; the image budget is " +
                    "${Backgrounds.MAX_IMAGE_BYTES} bytes (2 MiB)."
            }
            if (kind == "svg") {
                val svg = String(bytes, Charsets.UTF_8)
                Backgrounds.validateSvg(svg)?.let { return "$subject asset \"$id\": $it" }
            }
        }
        return null
    }

    private fun finiteNumber(element: JsonElement?): Double? {
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive is JsonNull || primitive.isString) return null
        return primitive.content.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun JsonObject.string(key: String): String? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        if (primitive is JsonNull || !primitive.isString) return null
        return primitive.contentOrNull
    }
}
