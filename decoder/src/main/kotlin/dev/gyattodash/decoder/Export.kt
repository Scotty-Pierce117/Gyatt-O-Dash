package dev.gyattodash.decoder

import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * A dashboard the phone cannot re-bundle at all — no documents, no channel
 * contract, or a dash that places a gauge the documents lost. The message is
 * shown as-is, because "export failed" alone leaves the user no way to repair
 * it. A binding that merely resolves nowhere is not this: it is skipped from
 * the closure and reported (see [Exports.Result.unresolved]).
 */
class ExportException(message: String) : Exception(message)

/**
 * ADR 0004's export half: the phone re-bundles its documents.
 *
 * The **live documents** are the payload — an edit made on the phone must
 * travel back to LibreTune — while the Baseline supplies everything the phone
 * does not own: the envelope, the source signature, the viewport hint and the
 * `channels` block. Only `entries` is recomputed, because it is a property of
 * the dashboard: the closure of every channel the gauges can now reach, drawn
 * from the Baseline's `catalogue` in evaluation order (a plain channel before
 * the expressions that read it).
 *
 * This is the inverse of [DocumentStore.composeBundle], with the closure
 * recomputation the reader never needs. It is pure JSON in, JSON out, so the
 * JVM tests can hold an untouched entry to an exact structural round trip.
 *
 * A binding the Baseline cannot resolve is **skipped and reported**, never
 * fatal — the desktop exporter's rule. The gauge still travels and renders
 * unbound on the receiving device ("absence is not zero"); refusing the whole
 * export would make a dash with a fallback-only channel impossible to take off
 * the phone.
 */
object Exports {

    /**
     * A binding the Baseline could not resolve: the gauge that asked for it
     * and the channel name it asked for. Reported, never fatal — a typo is
     * discoverable without blocking the export.
     */
    data class Unresolved(val gauge: String, val channel: String)

    /**
     * The bundle text plus what it could not resolve. Device channels are
     * absent from `entries` by design (`docs/spec/bundle-v2.md`); the list is
     * returned rather than swallowed so a caller can say what the phone will
     * supply itself. Unresolved bindings are absent for the same reason, and
     * reported here so the caller can name them.
     */
    data class Result(
        val text: String,
        val deviceChannels: List<String>,
        val unresolved: List<Unresolved> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true }

    /** The expression AST uses `k` as its discriminator, exactly as [Bundle]. */
    private val expressionJson = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "k"
    }

    /**
     * Re-bundles `dash` and `gauges` against `baselineText`.
     *
     * A gauge binding that resolves to neither the Baseline's catalogue nor a
     * device channel is skipped from `entries` and named in
     * [Result.unresolved]; the gauge document and its instance still travel.
     *
     * @throws ExportException when the Baseline cannot be read, or when the
     *   dash references a gauge the documents do not carry.
     */
    fun bundle(
        baselineText: String,
        dash: JsonObject,
        gauges: List<JsonObject>,
        exporterVersion: String,
        exportedAt: Instant = Instant.now(),
    ): Result {
        val baseline = runCatching { json.parseToJsonElement(baselineText) as? JsonObject }.getOrNull()
            ?: throw ExportException("The Baseline is not a bundle this app can read.")
        val dashboardId = baseline.string("dashboard_id")
            ?: throw ExportException("The Baseline has no dashboard_id.")
        val channels = baseline["channels"] as? JsonObject
            ?: throw ExportException("The Baseline has no channels block.")

        val table = resolutionTable(channels)
        val byName = LinkedHashMap<String, JsonObject>(table.size)
        for (entry in table) {
            entry.string("name")?.let { byName.putIfAbsent(it.lowercase(), entry) }
        }

        val byId = LinkedHashMap<String, JsonObject>(gauges.size)
        for (gauge in gauges) {
            val id = gauge.string("id")
                ?: throw ExportException("A gauge document has no id, so it cannot travel in the bundle.")
            byId.putIfAbsent(id, gauge)
        }

        // Baseline gauge order first, so an untouched entry reproduces the
        // Baseline's `gauges` array and `entries` order; gauges the phone
        // added follow, in document order. Zero gauges is a valid authored
        // dashboard (an empty page), and its closure is empty.
        val orderedIds = LinkedHashSet<String>()
        for (gauge in (baseline["gauges"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()) {
            gauge.string("id")?.let(orderedIds::add)
        }
        for (gauge in gauges) gauge.string("id")?.let(orderedIds::add)
        val ordered = orderedIds.mapNotNull(byId::get)

        val overrides = instanceOverrides(dash, byId)

        val entries = ArrayList<JsonObject>()
        val emitted = HashSet<String>()
        val visiting = HashSet<String>()
        val device = LinkedHashSet<String>()
        val unresolved = LinkedHashMap<String, Unresolved>()

        /** A binding's entry, or the device channel it names, or null. */
        fun resolve(name: String, gauge: String?): JsonObject? {
            byName[name.lowercase()]?.let { return it }
            val deviceChannel = DeviceChannel.of(name)
            if (deviceChannel != null) {
                device.add(deviceChannel.primary)
                return null
            }
            // Expression inputs the catalogue does not carry evaluate as 0 in
            // the desktop (and are already silent). A gauge's own binding is
            // what the user can fix, so it is skipped and reported by name
            // rather than refusing the whole export.
            if (gauge == null) return null
            unresolved.putIfAbsent(
                "${gauge.lowercase()}\u0000${name.lowercase()}",
                Unresolved(gauge, name),
            )
            return null
        }

        fun include(name: String, gauge: String) {
            val key = name.lowercase()
            if (key in emitted || key in visiting) return
            visiting.add(key)
            val entry = resolve(name, gauge)
            if (entry != null) {
                // Evaluation order: an expression follows every channel it reads.
                expressionOf(entry)?.let { expression ->
                    for (variable in expressionVariables(expression)) {
                        val dependency = resolve(variable, null) ?: continue
                        include(dependency.string("name") ?: variable, gauge)
                    }
                }
                if (emitted.add(key)) entries.add(entry)
            }
            visiting.remove(key)
        }

        fun includeAll(names: List<String>, gauge: String) {
            for (name in names) if (name.isNotBlank()) include(name, gauge)
        }

        for (gauge in ordered) {
            val id = gauge.string("id") ?: continue
            val label = gauge.string("name")?.takeIf { it.isNotBlank() } ?: id
            val data = gauge["data"] as? JsonObject
            // A label binds nothing: its empty channel is not an unresolved
            // binding to report.
            val own = data?.string("channel")?.takeIf { it.isNotBlank() }
            val overridden = overrides[id].orEmpty()
            if (overridden.isNotEmpty()) {
                includeAll(overridden, label)
            } else if (own != null) {
                include(own, label)
            }
            includeFallbacks(data, label, ::includeAll)
        }

        // An **unedited** entry must reproduce the Baseline's `entries` exactly,
        // order included (issue #55's sanity clause). The Baseline's array is
        // already a valid evaluation order — every entry follows the channels it
        // reads — and no Baseline entry depends on one the edits added, so
        // keeping the surviving Baseline entries first and appending only what
        // the edits brought is both faithful and still evaluable front to back.
        val closureByName = entries.associateBy { it.string("name")?.lowercase() }
        val orderedEntries = ArrayList<JsonObject>(entries.size)
        val placed = HashSet<String>(entries.size)
        val baselineEntries =
            (channels["entries"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        for (baselineEntry in baselineEntries) {
            val key = baselineEntry.string("name")?.lowercase() ?: continue
            val live = closureByName[key] ?: continue
            if (placed.add(key)) orderedEntries.add(live)
        }
        for (entry in entries) {
            val key = entry.string("name")?.lowercase() ?: continue
            if (placed.add(key)) orderedEntries.add(entry)
        }

        val entriesArray = JsonArray(orderedEntries)
        val channelsOut = LinkedHashMap<String, JsonElement>(channels.size + 1)
        for ((key, value) in channels) {
            channelsOut[key] = if (key == "entries") entriesArray else value
        }
        channelsOut.putIfAbsent("entries", entriesArray)

        val root = LinkedHashMap<String, JsonElement>()
        root["kind"] = JsonPrimitive("gdash")
        root["format_version"] = JsonPrimitive(2)
        root["min_reader"] = JsonPrimitive(2)
        root["dashboard_id"] = JsonPrimitive(dashboardId)
        root["exported_at"] = JsonPrimitive(exportedAt.toString())
        root["exporter"] = JsonObject(
            mapOf(
                "app" to JsonPrimitive("Gyatt-O-Dash"),
                "version" to JsonPrimitive(exporterVersion),
            ),
        )
        baseline["source"]?.let { root["source"] = it }
        baseline["viewport"]?.let { root["viewport"] = it }
        root["orientation"] = baseline["orientation"] ?: JsonPrimitive("sensor")
        root["dash"] = dash
        root["gauges"] = JsonArray(ordered)
        root["channels"] = JsonObject(channelsOut)

        return Result(JsonObject(root).toString(), device.toList(), unresolved.values.toList())
    }

    /**
     * The table names resolve against: the catalogue, or — for a hand-trimmed
     * bundle that carries none — the Baseline's own closure.
     */
    private fun resolutionTable(channels: JsonObject): List<JsonObject> {
        val catalogue = (channels["catalogue"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        if (catalogue.isNotEmpty()) return catalogue
        return (channels["entries"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
    }

    /**
     * Each gauge's effective primary bindings, from the dash's instances.
     *
     * An instance's `channel_override` replaces the gauge document's own
     * binding, exactly as the decoder's [effectiveEntries] reads it; a gauge
     * with no instance contributes its document binding. A dash that places a
     * gauge the documents do not carry is refused here, before the file is
     * written: the import rules would refuse the resulting bundle anyway.
     */
    private fun instanceOverrides(
        dash: JsonObject,
        byId: Map<String, JsonObject>,
    ): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        val pages = (dash["pages"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        for (page in pages) {
            val pageName = page.string("name") ?: "?"
            val items = (page["items"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
            for (item in items) {
                val ref = item.string("gauge_ref")
                    ?: throw ExportException("Page \"$pageName\" has an instance with no gauge_ref.")
                val gauge = byId[ref]
                    ?: throw ExportException(
                        "Page \"$pageName\" places gauge \"$ref\", which this dashboard does not carry.",
                    )
                val binding = item.string("channel_override")?.takeIf { it.isNotBlank() }
                    ?: (gauge["data"] as? JsonObject)?.string("channel")?.takeIf { it.isNotBlank() }
                if (binding != null) out.getOrPut(ref) { ArrayList() }.add(binding)
            }
        }
        return out
    }

    /** A gauge's fallbacks and named inputs, all of which the closure carries. */
    private fun includeFallbacks(
        data: JsonObject?,
        gauge: String,
        include: (List<String>, String) -> Unit,
    ) {
        if (data == null) return
        include(
            (data["fallbacks"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                .orEmpty(),
            gauge,
        )
        val inputs = (data["inputs"] as? JsonObject)?.values?.filterIsInstance<JsonObject>().orEmpty()
        for (input in inputs) {
            include(listOfNotNull(input.string("channel")), gauge)
            include(
                (input["fallbacks"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    .orEmpty(),
                gauge,
            )
        }
    }

    private fun expressionOf(entry: JsonObject): Expr? {
        val element = entry["expression"] as? JsonObject ?: return null
        return runCatching { expressionJson.decodeFromJsonElement<Expr>(element) }.getOrNull()
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
