package dev.gyattodash.decoder

import kotlin.math.abs
import kotlin.math.max
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Definition conversion (Spec #98, Ticket D; ADR 0008): turning a dashboard
 * authored against one ECU definition into a copy authored against the active
 * definition. Pure JSON-in/JSON-out rules, so the conversion wizard, the store
 * and the tests share one implementation.
 *
 * Mapping rules:
 * - exact channel names auto-map first;
 * - otherwise case-insensitive names auto-map;
 * - otherwise the desktop alias table maps canonical and ECU-specific names
 *   (`oilPressure`/`oil_pressure`, `afr`/`afr1`, `battery`/`batteryVoltage`,
 *   `speed`/`vss1`, `clt`/`coolant`, ...) onto the target's channel;
 * - a name match whose units/scale/offset differ is **flagged for manual
 *   confirmation** rather than auto-applied;
 * - everything else gets near-match suggestions ordered deterministically by
 *   edit distance, then case-insensitive name, then spelling.
 *
 * Every unmatched channel resolves to one of four choices: mapped to a target
 * channel, left unmapped (the binding stays exactly as written and renders
 * unbound), skipped (Delete binding: the binding reference is dropped from the
 * converted copy while the gauges stay), or deleted gauges (every gauge whose
 * primary data channel or named-input primary channel is the source is removed
 * with its page placements, and leftover fallback/override/group references
 * are stripped; group members arrays drop removed placements and groups whose
 * members become empty are dropped with their placement hints cleared).
 * Applied mappings rewrite every binding occurrence: gauge primary and
 * named-input channels, fallbacks, placement channel overrides and group
 * channels.
 */
object DefinitionConversion {

    const val MAX_NAME_LENGTH: Int = 64
    const val MAX_SUGGESTIONS: Int = 8
    const val CONVERTED_SUFFIX: String = " (converted)"

    private val NUMBER_EPSILON = 1e-9

    enum class MatchKind { EXACT, CASE_INSENSITIVE, ALIAS }

    data class AutoMatch(
        val source: String,
        val target: String,
        val kind: MatchKind,
    )

    /** How two same-named channels differ in their physical mapping. */
    data class UnitScaleDiff(
        val sourceUnits: String?,
        val targetUnits: String?,
        val sourceScale: Double,
        val targetScale: Double,
        val sourceTranslate: Double = 0.0,
        val targetTranslate: Double = 0.0,
    ) {
        val unitsDiffer: Boolean
            get() = normalizeUnits(sourceUnits) != normalizeUnits(targetUnits)

        val scaleDiffers: Boolean
            get() = !nearlyEqual(sourceScale, targetScale) ||
                !nearlyEqual(sourceTranslate, targetTranslate)

        /** The short line the mapping row shows beside a flagged channel. */
        val reason: String
            get() = buildList {
                if (unitsDiffer) {
                    add("Units differ (${sourceUnits ?: "none"} → ${targetUnits ?: "none"})")
                }
                if (scaleDiffers) {
                    val source = if (nearlyEqual(sourceScale, targetScale)) {
                        "offset ${sourceTranslate}"
                    } else {
                        "scale ${sourceScale}"
                    }
                    val target = if (nearlyEqual(sourceScale, targetScale)) {
                        "offset ${targetTranslate}"
                    } else {
                        "scale ${targetScale}"
                    }
                    add("$source → $target")
                }
            }.joinToString("; ")
    }

    /** One unmatched channel in the conversion wizard. */
    data class Unmatched(
        val source: String,
        /** Deterministic best-first target suggestions. */
        val suggestions: List<String>,
        /** The name-match suggestion when [requiresConfirmation] is true. */
        val flaggedTarget: String? = null,
        val diff: UnitScaleDiff? = null,
    ) {
        val requiresConfirmation: Boolean get() = flaggedTarget != null && diff != null
    }

    /** The pure matching result for one dashboard against one target definition. */
    data class ConversionPlan(
        val autoMatched: List<AutoMatch>,
        val unmatched: List<Unmatched>,
        /** Every target channel name, in manifest order (deduplicated case-insensitively). */
        val targetNames: List<String>,
    )

    /** What one unmatched row resolved to. */
    sealed interface ConversionChoice {
        data class Mapped(val target: String) : ConversionChoice

        /** Keep the binding as written; it renders unbound when absent from the target. */
        data object LeftUnmapped : ConversionChoice

        /**
         * Delete binding: drop primary/fallback references, overrides and group
         * links from the converted copy; gauges stay and render unbound.
         */
        data object Skipped : ConversionChoice

        /**
         * Delete gauges using it: remove every gauge document whose primary
         * `data.channel` or any named input's primary `channel` is the source,
         * remove page placements referencing those deleted gauge documents
         * (including surviving groups' `members` entries, dropping a group
         * whose members become empty and clearing its placement hints), and
         * strip leftover fallback/override/group references to the source. A
         * gauge mentioning the source only as a fallback stays with that
         * reference removed. When no gauge binds the source primarily, nothing
         * is deleted and bindings are stripped like [Skipped].
         */
        data object DeletedGauges : ConversionChoice
    }

    data class MappedChannel(
        val source: String,
        val target: String,
        val automatic: Boolean,
    )

    data class ConversionSummary(
        val mapped: List<MappedChannel>,
        val leftUnmapped: List<String>,
        /**
         * Source channels removed by [ConversionChoice.Skipped] (Delete
         * binding). [ConversionChoice.DeletedGauges] decisions are listed in
         * [deletedGauges] only, never here.
         */
        val dropped: List<String>,
        /**
         * Display labels of gauge documents removed by
         * [ConversionChoice.DeletedGauges], in gauge document order. A gauge's
         * display label is its trimmed non-blank `name`, else its trimmed
         * non-blank `id`, else `Unnamed gauge`.
         */
        val deletedGauges: List<String> = emptyList(),
    ) {
        fun isClean(): Boolean =
            leftUnmapped.isEmpty() && dropped.isEmpty() && deletedGauges.isEmpty()
    }

    /**
     * What one source channel is bound to across a dashboard, for the wizard's
     * affected-usage panel. Matching is trimmed and case-insensitive, the same
     * as [plan] and [apply].
     */
    data class ChannelUsage(
        /**
         * Distinct display labels (`name` trimmed if non-blank, else trimmed
         * `id`, else `Unnamed gauge`) of gauges whose primary data channel,
         * named-input channel or fallback references the source, in first-seen
         * gauge document order.
         */
        val gaugeLabels: List<String>,
        /**
         * Distinct ids of groups whose channel or fallbacks reference the
         * source, in group document order.
         */
        val groupIds: List<String>,
        /** Number of page placement items whose `channel_override` references the source. */
        val overrideCount: Int,
        /**
         * Distinct display labels of gauges [ConversionChoice.DeletedGauges]
         * removes (primary data channel or any named input's primary channel is
         * the source), in first-seen gauge document order. Duplicate labels
         * collapse here; use [primaryGaugeCount] for the number of documents.
         */
        val primaryGaugeNames: List<String>,
        /**
         * Number of gauge documents [ConversionChoice.DeletedGauges] removes.
         * Unlike [primaryGaugeNames] this counts duplicate-named documents
         * separately, matching [ConversionSummary.deletedGauges].
         */
        val primaryGaugeCount: Int = primaryGaugeNames.size,
        /**
         * One entry per binding occurrence on a gauge: data primary/fallback or
         * named input's primary/fallback, identifying the input and role.
         * Same source/gauge/input/role duplicates collapse.
         */
        val bindings: List<Binding> = emptyList(),
    ) {
        enum class BindingRole { PRIMARY, FALLBACK }

        data class Binding(
            val gauge: String,
            val input: String? = null,
            val role: BindingRole,
        )
    }

    data class ConversionOutcome(
        val dash: JsonObject,
        val gauges: List<JsonObject>,
        val summary: ConversionSummary,
    )

    /** The target definition's channels in manifest order, deduplicated by name. */
    fun channelsOf(manifest: ChannelManifest): List<ChannelEntry> =
        (manifest.catalogue + manifest.entries).distinctBy { it.name.lowercase() }

    /**
     * Computes the conversion plan: which bound channels auto-map and which need
     * a decision, with deterministic near-match suggestions for the rest.
     */
    fun plan(
        source: ChannelManifest,
        target: ChannelManifest,
        dash: JsonObject,
        gauges: List<JsonObject>,
    ): ConversionPlan {
        val targetChannels = channelsOf(target)
        val targetNames = targetChannels.map { it.name }
        val targetByLower = targetChannels.associateBy { it.name.lowercase() }
        val sourceByLower = channelsOf(source).associateBy { it.name.lowercase() }
        val auto = ArrayList<AutoMatch>()
        val unmatched = ArrayList<Unmatched>()
        for (name in boundChannels(dash, gauges)) {
            val exact = targetNames.firstOrNull { it == name }
            val caseInsensitive = if (exact == null) targetByLower[name.lowercase()]?.name else null
            val alias = if (exact == null && caseInsensitive == null) {
                ChannelAliases.targetFor(name, targetNames)
            } else {
                null
            }
            val matchName = exact ?: caseInsensitive ?: alias
            if (matchName == null) {
                unmatched.add(
                    Unmatched(
                        source = name,
                        suggestions = suggestions(name, targetNames),
                    ),
                )
                continue
            }
            val sourceEntry = sourceByLower[name.lowercase()]
            val targetEntry = targetByLower[matchName.lowercase()]
            val diff = if (sourceEntry != null && targetEntry != null) {
                diffOf(sourceEntry, targetEntry)
            } else {
                null
            }
            if (diff == null) {
                val kind = when {
                    exact != null -> MatchKind.EXACT
                    caseInsensitive != null -> MatchKind.CASE_INSENSITIVE
                    else -> MatchKind.ALIAS
                }
                auto.add(
                    AutoMatch(
                        source = name,
                        target = matchName,
                        kind = kind,
                    ),
                )
            } else {
                unmatched.add(
                    Unmatched(
                        source = name,
                        suggestions = suggestions(name, targetNames),
                        flaggedTarget = matchName,
                        diff = diff,
                    ),
                )
            }
        }
        return ConversionPlan(auto, unmatched, targetNames)
    }

    /**
     * Near-match suggestions: ordered by edit distance on case-insensitive names,
     * then case-insensitive name, then spelling; capped at [MAX_SUGGESTIONS].
     */
    fun suggestions(source: String, targetNames: List<String>): List<String> {
        val needle = source.trim().lowercase()
        return targetNames
            .distinctBy { it.lowercase() }
            .sortedWith(
                compareBy<String>(
                    { editDistance(needle, it.lowercase()) },
                    { it.lowercase() },
                    { it },
                ),
            )
            .take(MAX_SUGGESTIONS)
    }

    /**
     * Builds the conversion outcome from the plan and the user's per-channel
     * choices. A missing choice leaves the channel unmapped; a mapped target
     * that is not in the definition is also treated as left unmapped rather
     * than silently writing a name the target definition does not carry.
     */
    fun apply(
        plan: ConversionPlan,
        dash: JsonObject,
        gauges: List<JsonObject>,
        choices: Map<String, ConversionChoice>,
    ): ConversionOutcome {
        val choicesByLower = HashMap<String, ConversionChoice>()
        for ((source, choice) in choices) {
            choicesByLower[source.trim().lowercase()] = choice
        }
        val actions = HashMap<String, Action>()
        val mapped = ArrayList<MappedChannel>()
        val leftUnmapped = ArrayList<String>()
        val dropped = ArrayList<String>()
        val deleteSources = HashSet<String>()

        for (match in plan.autoMatched) {
            actions[match.source.trim().lowercase()] = Action.Replace(match.target)
            mapped.add(MappedChannel(match.source, match.target, automatic = true))
        }
        for (row in plan.unmatched) {
            val key = row.source.trim().lowercase()
            when (val choice = choicesByLower[key]) {
                is ConversionChoice.Mapped -> {
                    val canonical = plan.targetNames.firstOrNull {
                        it.equals(choice.target.trim(), ignoreCase = true)
                    }
                    if (canonical != null) {
                        actions[key] = Action.Replace(canonical)
                        mapped.add(MappedChannel(row.source, canonical, automatic = false))
                    } else {
                        leftUnmapped.add(row.source)
                    }
                }
                ConversionChoice.Skipped -> {
                    actions[key] = Action.Drop
                    dropped.add(row.source)
                }
                ConversionChoice.DeletedGauges -> {
                    actions[key] = Action.Drop
                    deleteSources.add(key)
                }
                ConversionChoice.LeftUnmapped, null -> leftUnmapped.add(row.source)
            }
        }

        val deletedGaugeIds = HashSet<String>()
        val deletedGauges = ArrayList<String>()
        val keptGauges = ArrayList<JsonObject>(gauges.size)
        for (gauge in gauges) {
            val deleted = deleteSources.isNotEmpty() &&
                gaugeUsesPrimaryChannel(gauge, deleteSources)
            if (!deleted) {
                keptGauges.add(gauge)
                continue
            }
            deletedGauges.add(gaugeLabel(gauge))
            gaugeId(gauge)?.let(deletedGaugeIds::add)
        }

        return ConversionOutcome(
            dash = rewriteDash(dash, actions, deletedGaugeIds),
            gauges = keptGauges.map { rewriteGauge(it, actions) },
            summary = ConversionSummary(mapped, leftUnmapped, dropped, deletedGauges),
        )
    }

    /**
     * Compares one manual mapping target against its source entry
     * case-insensitively. Returns null when either name is absent from its
     * manifest or the two entries map to the same physical channel/scale.
     */
    fun diffFor(
        source: ChannelManifest,
        target: ChannelManifest,
        sourceName: String,
        targetName: String,
    ): UnitScaleDiff? {
        val sourceNeedle = sourceName.trim()
        val targetNeedle = targetName.trim()
        if (sourceNeedle.isEmpty() || targetNeedle.isEmpty()) return null
        val sourceEntry = channelsOf(source).firstOrNull {
            it.name.equals(sourceNeedle, ignoreCase = true)
        } ?: return null
        val targetEntry = channelsOf(target).firstOrNull {
            it.name.equals(targetNeedle, ignoreCase = true)
        } ?: return null
        return diffFor(sourceEntry, targetEntry)
    }

    /**
     * Compares two already-resolved manifest entries case-insensitively, for
     * callers that cache [channelsOf] maps instead of rebuilding them per
     * comparison. Null when either entry is absent or the mappings match.
     */
    fun diffFor(source: ChannelEntry?, target: ChannelEntry?): UnitScaleDiff? =
        if (source == null || target == null) null else diffOf(source, target)

    /**
     * Reports every gauge binding (primary/fallback on the gauge data or a
     * named input), group and placement override bound to [source], using the
     * same trimmed, case-insensitive name matching as [plan] and [apply].
     * [ChannelUsage.primaryGaugeNames] names the gauges
     * [ConversionChoice.DeletedGauges] would remove and
     * [ChannelUsage.primaryGaugeCount] counts those gauge documents, including
     * duplicate-named ones.
     */
    fun usage(
        source: String,
        dash: JsonObject,
        gauges: List<JsonObject>,
    ): ChannelUsage {
        val needle = source.trim().lowercase()
        if (needle.isEmpty()) {
            return ChannelUsage(emptyList(), emptyList(), 0, emptyList())
        }
        fun matches(raw: String?): Boolean =
            raw != null && raw.trim().lowercase() == needle
        fun fallbacksMatch(element: JsonElement?): Boolean {
            val array = element as? JsonArray ?: return false
            for (fallback in array) {
                val text = (fallback as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                if (matches(text)) return true
            }
            return false
        }
        fun containerReferences(container: JsonObject): Boolean =
            matches(container.string("channel")) || fallbacksMatch(container["fallbacks"])

        val gaugeLabels = LinkedHashSet<String>()
        val primaryGaugeNames = LinkedHashSet<String>()
        val bindings = LinkedHashSet<ChannelUsage.Binding>()
        var primaryGaugeCount = 0
        for (gauge in gauges) {
            val data = gauge["data"] as? JsonObject ?: continue
            val label = gaugeLabel(gauge)
            var references = false
            var primary = false
            val dataChannelMatches = matches(data.string("channel"))
            if (dataChannelMatches) {
                references = true
                primary = true
                bindings.add(
                    ChannelUsage.Binding(label, input = null, role = ChannelUsage.BindingRole.PRIMARY),
                )
            }
            if (fallbacksMatch(data["fallbacks"])) {
                references = true
                bindings.add(
                    ChannelUsage.Binding(label, input = null, role = ChannelUsage.BindingRole.FALLBACK),
                )
            }
            val inputs = data["inputs"] as? JsonObject
            if (inputs != null) {
                for ((inputName, inputElement) in inputs) {
                    val input = inputElement as? JsonObject ?: continue
                    if (matches(input.string("channel"))) {
                        references = true
                        primary = true
                        bindings.add(
                            ChannelUsage.Binding(
                                label,
                                input = inputName,
                                role = ChannelUsage.BindingRole.PRIMARY,
                            ),
                        )
                    }
                    if (fallbacksMatch(input["fallbacks"])) {
                        references = true
                        bindings.add(
                            ChannelUsage.Binding(
                                label,
                                input = inputName,
                                role = ChannelUsage.BindingRole.FALLBACK,
                            ),
                        )
                    }
                }
            }
            if (references) gaugeLabels.add(label)
            if (primary) {
                primaryGaugeNames.add(label)
                primaryGaugeCount++
            }
        }

        val groupIds = LinkedHashSet<String>()
        val groups = dash["groups"] as? JsonArray
        if (groups != null) {
            for (element in groups) {
                val group = element as? JsonObject ?: continue
                if (!containerReferences(group)) continue
                val id = group.string("id")?.takeIf { it.isNotBlank() } ?: continue
                groupIds.add(id)
            }
        }

        var overrideCount = 0
        val pages = dash["pages"] as? JsonArray
        if (pages != null) {
            for (pageElement in pages) {
                val page = pageElement as? JsonObject ?: continue
                val items = page["items"] as? JsonArray ?: continue
                for (itemElement in items) {
                    val item = itemElement as? JsonObject ?: continue
                    if (matches(item.string("channel_override"))) overrideCount++
                }
            }
        }

        return ChannelUsage(
            gaugeLabels = gaugeLabels.toList(),
            groupIds = groupIds.toList(),
            overrideCount = overrideCount,
            primaryGaugeNames = primaryGaugeNames.toList(),
            primaryGaugeCount = primaryGaugeCount,
            bindings = bindings.toList(),
        )
    }

    /**
     * The suggested converted entry name: `<Name> (converted)`, then
     * `(converted 2)`, `(converted 3)` … when taken (case-insensitively),
     * within the dashboard-name cap.
     */
    fun convertedName(sourceName: String, takenNames: Collection<String>): String {
        val clean = sourceName.trim().ifEmpty { "Dashboard" }
        val taken = takenNames.mapTo(HashSet()) { it.trim().lowercase() }
        fun candidate(tail: String): String {
            val room = (MAX_NAME_LENGTH - tail.length).coerceAtLeast(1)
            val stem = clean.take(room).trimEnd().ifEmpty { "Dashboard" }
            return stem + tail
        }
        val first = candidate(CONVERTED_SUFFIX)
        if (first.lowercase() !in taken) return first
        var n = 2
        while (true) {
            val next = candidate(" (converted $n)")
            if (next.lowercase() !in taken) return next
            n++
        }
    }

    /**
     * The distinct channel bind names the dashboard binds that [manifest] does
     * not resolve, in first-seen order. Device channels are supplied by the
     * phone and are never reported as unmapped warnings.
     */
    fun unresolvedChannels(
        manifest: ChannelManifest,
        dash: JsonObject,
        gauges: List<JsonObject>,
    ): List<String> {
        val warnings = PastedDashboards.bindingWarnings(
            manifest,
            PastedDashboard(dash, gauges, null, null, "dashboard"),
        )
        return warnings
            .map { it.channel.trim() }
            .filter { it.isNotEmpty() && DeviceChannel.of(it) == null && !PreviewChannel.matches(it) }
            .distinctBy { it.lowercase() }
    }

    /** Whether [a] and [b] are the same physical channel mapping (within tolerance). */
    private fun diffOf(source: ChannelEntry, target: ChannelEntry): UnitScaleDiff? {
        val diff = UnitScaleDiff(
            sourceUnits = source.units,
            targetUnits = target.units,
            sourceScale = source.scale,
            targetScale = target.scale,
            sourceTranslate = source.translate,
            targetTranslate = target.translate,
        )
        return diff.takeIf { it.unitsDiffer || it.scaleDiffers }
    }

    private fun normalizeUnits(units: String?): String =
        units?.trim()?.lowercase().orEmpty()

    private fun nearlyEqual(a: Double, b: Double): Boolean =
        abs(a - b) <= NUMBER_EPSILON * max(1.0, max(abs(a), abs(b)))

    /** Optimal-string-alignment-free plain Levenshtein distance over characters. */
    internal fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                current[j] = minOf(
                    previous[j] + 1,
                    current[j - 1] + 1,
                    previous[j - 1] + cost,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    // -- bound channel scan ---------------------------------------------------

    private fun boundChannels(dash: JsonObject, gauges: List<JsonObject>): List<String> {
        val out = LinkedHashSet<String>()
        val seen = HashSet<String>()
        fun add(raw: String?) {
            val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return
            if (DeviceChannel.of(clean) != null) return
            if (PreviewChannel.matches(clean)) return
            if (seen.add(clean.lowercase())) out.add(clean)
        }
        fun addFallbacks(element: JsonElement?) {
            (element as? JsonArray)?.forEach { fallback ->
                add((fallback as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull)
            }
        }
        fun addBind(container: JsonObject) {
            add(container.string("channel"))
            addFallbacks(container["fallbacks"])
        }
        for (gauge in gauges) {
            val data = gauge["data"] as? JsonObject ?: continue
            addBind(data)
            (data["inputs"] as? JsonObject)?.values?.forEach { input ->
                (input as? JsonObject)?.let(::addBind)
            }
        }
        (dash["groups"] as? JsonArray)?.forEach { element ->
            (element as? JsonObject)?.let(::addBind)
        }
        (dash["pages"] as? JsonArray)?.forEach { pageElement ->
            val page = pageElement as? JsonObject ?: return@forEach
            (page["items"] as? JsonArray)?.forEach { itemElement ->
                add((itemElement as? JsonObject)?.string("channel_override"))
            }
        }
        return out.toList()
    }

    // -- rewriting ------------------------------------------------------------

    private sealed interface Action {
        data class Replace(val target: String) : Action
        data object Drop : Action
    }

    /**
     * A gauge's display label: trimmed non-blank `name`, else its trimmed
     * non-blank `id`, else `Unnamed gauge` — never blank.
     */
    private fun gaugeLabel(gauge: JsonObject): String {
        val name = gauge.string("name")?.trim()
        if (!name.isNullOrEmpty()) return name
        val id = gauge.string("id")?.trim()
        if (!id.isNullOrEmpty()) return id
        return "Unnamed gauge"
    }

    private fun gaugeId(gauge: JsonObject): String? =
        gauge.string("id")?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Whether [gauge] binds any [sources] (trimmed lowercase names) as its
     * primary `data.channel` or as any named input's primary `channel`.
     * Fallback-only references do not count.
     */
    private fun gaugeUsesPrimaryChannel(gauge: JsonObject, sources: Set<String>): Boolean {
        val data = gauge["data"] as? JsonObject ?: return false
        if (matchesSource(data.string("channel"), sources)) return true
        val inputs = data["inputs"] as? JsonObject ?: return false
        for (inputElement in inputs.values) {
            val input = inputElement as? JsonObject ?: continue
            if (matchesSource(input.string("channel"), sources)) return true
        }
        return false
    }

    private fun matchesSource(raw: String?, sources: Set<String>): Boolean {
        val clean = raw?.trim() ?: return false
        return clean.isNotEmpty() && clean.lowercase() in sources
    }

    private fun rewriteGauge(gauge: JsonObject, actions: Map<String, Action>): JsonObject {
        if (actions.isEmpty()) return gauge
        val data = gauge["data"] as? JsonObject ?: return gauge
        val nextData = rewriteBindings(data, actions)
        return if (nextData == data) gauge else JsonObject(gauge + ("data" to nextData))
    }

    private fun rewriteBindings(container: JsonObject, actions: Map<String, Action>): JsonObject {
        val out = LinkedHashMap<String, JsonElement>()
        for ((key, value) in container) {
            when (key) {
                "channel" -> {
                    val rewritten = rewritePrimary(value, actions)
                    if (rewritten != null) out[key] = rewritten
                }
                "fallbacks" -> {
                    val rewritten = rewriteFallbacks(value, actions)
                    if (rewritten.keep) out[key] = rewritten.element
                }
                "inputs" -> {
                    val inputs = value as? JsonObject
                    if (inputs == null) {
                        out[key] = value
                    } else {
                        val nextInputs = LinkedHashMap<String, JsonElement>()
                        for ((inputName, inputElement) in inputs) {
                            val input = inputElement as? JsonObject
                            nextInputs[inputName] = if (input == null) {
                                inputElement
                            } else {
                                val rewritten = rewriteBindings(input, actions)
                                if (rewritten == input) inputElement else rewritten
                            }
                        }
                        out[key] = JsonObject(nextInputs)
                    }
                }
                else -> out[key] = value
            }
        }
        return JsonObject(out)
    }

    /** The rewritten primary channel, or null when a Skip drops the binding. */
    private fun rewritePrimary(value: JsonElement, actions: Map<String, Action>): JsonElement? {
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return value
        return when (val action = actions[text.trim().lowercase()]) {
            is Action.Replace -> JsonPrimitive(action.target)
            Action.Drop -> null
            null -> value
        }
    }

    private data class FallbacksResult(val keep: Boolean, val element: JsonElement)

    private fun rewriteFallbacks(value: JsonElement, actions: Map<String, Action>): FallbacksResult {
        val array = value as? JsonArray ?: return FallbacksResult(true, value)
        if (array.isEmpty()) return FallbacksResult(true, value)
        val out = ArrayList<JsonElement>(array.size)
        var changed = false
        for (element in array) {
            val text = (element as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            when (val action = text?.let { actions[it.trim().lowercase()] }) {
                is Action.Replace -> {
                    out.add(JsonPrimitive(action.target))
                    changed = true
                }
                Action.Drop -> changed = true
                null -> out.add(element)
            }
        }
        if (!changed) return FallbacksResult(true, value)
        if (out.isEmpty()) return FallbacksResult(false, value)
        return FallbacksResult(true, JsonArray(out))
    }

    private fun rewriteDash(
        dash: JsonObject,
        actions: Map<String, Action>,
        removedGaugeIds: Set<String> = emptySet(),
    ): JsonObject {
        if (actions.isEmpty() && removedGaugeIds.isEmpty()) return dash
        val removedPlacements = HashSet<Pair<String, String>>()
        if (removedGaugeIds.isNotEmpty()) {
            (dash["pages"] as? JsonArray)?.forEach { pageElement ->
                val page = pageElement as? JsonObject ?: return@forEach
                val pageId = page.string("id") ?: return@forEach
                (page["items"] as? JsonArray)?.forEach { itemElement ->
                    val item = itemElement as? JsonObject ?: return@forEach
                    val ref = item.string("gauge_ref") ?: return@forEach
                    if (ref in removedGaugeIds) removedPlacements.add(pageId to ref)
                }
            }
        }
        val droppedGroups = HashSet<String>()
        val groups = dash["groups"] as? JsonArray
        val nextGroups: JsonArray? = groups?.let { array ->
            val out = ArrayList<JsonElement>(array.size)
            var changed = false
            for (element in array) {
                val group = element as? JsonObject
                if (group == null) {
                    out.add(element)
                    continue
                }
                val channel = group.string("channel")
                val action = channel?.let { actions[it.trim().lowercase()] }
                if (action == Action.Drop) {
                    changed = true
                    group.string("id")?.let(droppedGroups::add)
                    continue
                }
                var next = group
                if (action is Action.Replace) {
                    next = JsonObject(next + ("channel" to JsonPrimitive(action.target)))
                }
                next = rewriteFallbacksKey(next, actions)
                if (removedGaugeIds.isNotEmpty() || removedPlacements.isNotEmpty()) {
                    val members = next["members"] as? JsonArray
                    if (members != null && members.isNotEmpty()) {
                        val kept = members.filterNot { member ->
                            memberRemoved(member, removedGaugeIds, removedPlacements)
                        }
                        if (kept.size != members.size) {
                            if (kept.isEmpty()) {
                                // A group whose last member left is deleted, matching
                                // GroupEdits' empty-group invariant.
                                changed = true
                                next.string("id")?.let(droppedGroups::add)
                                continue
                            }
                            next = JsonObject(next + ("members" to JsonArray(kept)))
                        }
                    }
                }
                if (next != group) changed = true
                out.add(next)
            }
            if (!changed) array else JsonArray(out)
        }

        val pages = dash["pages"] as? JsonArray
        val nextPages: JsonArray? = pages?.let { array ->
            var pagesChanged = false
            val outPages = ArrayList<JsonElement>(array.size)
            for (pageElement in array) {
                val page = pageElement as? JsonObject
                if (page == null) {
                    outPages.add(pageElement)
                    continue
                }
                val items = page["items"] as? JsonArray
                if (items == null) {
                    outPages.add(pageElement)
                    continue
                }
                var itemsChanged = false
                val outItems = ArrayList<JsonElement>(items.size)
                for (itemElement in items) {
                    val item = itemElement as? JsonObject
                    if (item == null) {
                        outItems.add(itemElement)
                        continue
                    }
                    val gaugeRef = item.string("gauge_ref")
                    if (gaugeRef != null && gaugeRef in removedGaugeIds) {
                        itemsChanged = true
                        continue
                    }
                    var nextItem = item
                    val override = nextItem.string("channel_override")
                    when (val action = override?.let { actions[it.trim().lowercase()] }) {
                        is Action.Replace -> {
                            nextItem = JsonObject(
                                nextItem + ("channel_override" to JsonPrimitive(action.target)),
                            )
                        }
                        Action.Drop -> {
                            nextItem = JsonObject(nextItem.filterKeys { it != "channel_override" })
                        }
                        null -> Unit
                    }
                    val hint = nextItem.string("group")
                    if (hint != null && hint in droppedGroups && nextItem.containsKey("group")) {
                        nextItem = JsonObject(nextItem.filterKeys { it != "group" })
                    }
                    if (nextItem != item) itemsChanged = true
                    outItems.add(nextItem)
                }
                if (itemsChanged) {
                    pagesChanged = true
                    outPages.add(JsonObject(page + ("items" to JsonArray(outItems))))
                } else {
                    outPages.add(pageElement)
                }
            }
            if (!pagesChanged) array else JsonArray(outPages)
        }

        if (nextGroups == null && nextPages == null) return dash
        val out = LinkedHashMap<String, JsonElement>()
        for ((key, value) in dash) {
            when (key) {
                "groups" -> out[key] = nextGroups ?: value
                "pages" -> out[key] = nextPages ?: value
                else -> out[key] = value
            }
        }
        return JsonObject(out)
    }

    /** Whether a group `members` entry points at a removed gauge placement. */
    private fun memberRemoved(
        member: JsonElement,
        removedGaugeIds: Set<String>,
        removedPlacements: Set<Pair<String, String>>,
    ): Boolean {
        val obj = member as? JsonObject ?: return false
        val ref = obj.string("gauge_ref") ?: return false
        if (ref in removedGaugeIds) return true
        val pageId = obj.string("page_id") ?: return false
        return (pageId to ref) in removedPlacements
    }

    private fun rewriteFallbacksKey(group: JsonObject, actions: Map<String, Action>): JsonObject {
        if (!group.containsKey("fallbacks")) return group
        val value = group["fallbacks"] ?: return group
        val rewritten = rewriteFallbacks(value, actions)
        if (rewritten.keep && rewritten.element == value) return group
        return if (rewritten.keep) {
            JsonObject(group + ("fallbacks" to rewritten.element))
        } else {
            JsonObject(group.filterKeys { it != "fallbacks" })
        }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
