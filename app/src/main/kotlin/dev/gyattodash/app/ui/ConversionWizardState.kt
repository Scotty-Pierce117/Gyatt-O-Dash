package dev.gyattodash.app

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.ChannelManifest
import dev.gyattodash.decoder.DefinitionConversion
import dev.gyattodash.decoder.EntrySource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The conversion wizard's saveable progress for one dashboard + active
 * definition pair: where the user is, what each unmatched channel resolves to,
 * which mapped targets have had their units/scale warning confirmed, and the
 * identity of the plan those facts were made against.
 *
 * The immutable state lives outside the wizard composable so Not now/reopen
 * keeps it, and its [Saver] carries the primitives across rotation and process
 * recreation. Reopening reconciles it against the freshly loaded plan; a
 * changed plan (for example after editing gauges) resets it instead of
 * resuming stale positions/choices/confirmations. Applying, or switching the
 * dashboard or active definition, resets it to [EMPTY].
 */
internal data class ConversionWizardState(
    /** 0..unmatched.size-1 is a channel page; unmatched.size is the review step. */
    val position: Int = 0,
    val choices: Map<String, DefinitionConversion.ConversionChoice> = emptyMap(),
    /** Source names whose current mapped target's unit/scale warning was confirmed. */
    val confirmed: Set<String> = emptySet(),
    /** Identity of the plan this progress belongs to; empty before a plan is adopted. */
    val planKey: String = "",
) {
    fun saved(): Map<String, Any?> = mapOf(
        KEY_POSITION to position,
        KEY_CHOICES to encodeChoices(choices),
        KEY_CONFIRMED to encodeConfirmed(confirmed),
        KEY_PLAN_KEY to planKey,
    )

    companion object {
        val EMPTY = ConversionWizardState()

        private const val KEY_POSITION = "position"
        private const val KEY_CHOICES = "choices"
        private const val KEY_CONFIRMED = "confirmed"
        private const val KEY_PLAN_KEY = "planKey"

        /** Tolerant restore: a missing or malformed value reads as empty progress. */
        fun fromSaved(saved: Map<String, Any?>): ConversionWizardState = ConversionWizardState(
            position = (saved[KEY_POSITION] as? Int ?: 0).coerceAtLeast(0),
            choices = decodeChoices(saved[KEY_CHOICES] as? String),
            confirmed = decodeConfirmed(saved[KEY_CONFIRMED] as? String),
            planKey = saved[KEY_PLAN_KEY] as? String ?: "",
        )

        val Saver: Saver<ConversionWizardState, Any> = mapSaver(
            save = { it.saved() },
            restore = { fromSaved(it) },
        )
    }
}

private fun encodeChoices(
    choices: Map<String, DefinitionConversion.ConversionChoice>,
): String = buildJsonArray {
    for ((source, choice) in choices) {
        add(
            buildJsonObject {
                put("source", source)
                when (choice) {
                    is DefinitionConversion.ConversionChoice.Mapped -> {
                        put("kind", "mapped")
                        put("target", choice.target)
                    }
                    DefinitionConversion.ConversionChoice.LeftUnmapped -> put("kind", "leftUnmapped")
                    DefinitionConversion.ConversionChoice.Skipped -> put("kind", "deletedBinding")
                    DefinitionConversion.ConversionChoice.DeletedGauges -> put("kind", "deletedGauges")
                }
            },
        )
    }
}.toString()

private fun decodeChoices(text: String?): Map<String, DefinitionConversion.ConversionChoice> {
    if (text.isNullOrEmpty()) return emptyMap()
    val array = runCatching { Json.parseToJsonElement(text) as? JsonArray }.getOrNull()
        ?: return emptyMap()
    val out = LinkedHashMap<String, DefinitionConversion.ConversionChoice>()
    for (element in array) {
        val obj = element as? JsonObject ?: continue
        val source = (obj["source"] as? JsonPrimitive)?.content ?: continue
        val kind = (obj["kind"] as? JsonPrimitive)?.content
        when (kind) {
            "mapped" -> {
                val target = (obj["target"] as? JsonPrimitive)?.content ?: continue
                out[source] = DefinitionConversion.ConversionChoice.Mapped(target)
            }
            "leftUnmapped" -> out[source] = DefinitionConversion.ConversionChoice.LeftUnmapped
            "deletedBinding" -> out[source] = DefinitionConversion.ConversionChoice.Skipped
            "deletedGauges" -> out[source] = DefinitionConversion.ConversionChoice.DeletedGauges
            else -> Unit
        }
    }
    return out
}

private fun encodeConfirmed(confirmed: Set<String>): String = buildJsonArray {
    for (source in confirmed.sorted()) add(JsonPrimitive(source))
}.toString()

private fun decodeConfirmed(text: String?): Set<String> {
    if (text.isNullOrEmpty()) return emptySet()
    val array = runCatching { Json.parseToJsonElement(text) as? JsonArray }.getOrNull()
        ?: return emptySet()
    val out = LinkedHashSet<String>()
    for (element in array) {
        (element as? JsonPrimitive)?.content?.let(out::add)
    }
    return out
}

/** What system Back did inside the wizard. */
internal sealed interface ConversionWizardBack {
    data class Moved(val state: ConversionWizardState) : ConversionWizardBack
    data object Exit : ConversionWizardBack
}

/** One review row: an unmatched source and its current choice (if any). */
internal data class ConversionReviewDecision(
    val row: DefinitionConversion.Unmatched,
    val choice: DefinitionConversion.ConversionChoice?,
)

/**
 * Pure wizard navigation, choice gating and apply assembly (issue #109).
 * Composable wiring reads these rules; the JVM tests pin them.
 */
internal object ConversionWizardLogic {

    /**
     * A deterministic identity for [plan]: every auto-match, unmatched row
     * (including suggestions and flagged diff) and the target names. Progress
     * made against a different plan must not be resumed.
     */
    fun planKey(plan: DefinitionConversion.ConversionPlan): String = buildJsonObject {
        put(
            "targets",
            buildJsonArray {
                for (name in plan.targetNames) add(JsonPrimitive(name))
            },
        )
        put(
            "auto",
            buildJsonArray {
                for (match in plan.autoMatched) {
                    add(
                        buildJsonObject {
                            put("source", match.source)
                            put("target", match.target)
                            put("kind", match.kind.name)
                        },
                    )
                }
            },
        )
        put(
            "unmatched",
            buildJsonArray {
                for (row in plan.unmatched) {
                    add(
                        buildJsonObject {
                            put("source", row.source)
                            put(
                                "suggestions",
                                buildJsonArray {
                                    for (suggestion in row.suggestions) {
                                        add(JsonPrimitive(suggestion))
                                    }
                                },
                            )
                            row.flaggedTarget?.let { put("flagged", it) }
                            row.diff?.let { diff ->
                                put("sourceUnits", diff.sourceUnits ?: "")
                                put("targetUnits", diff.targetUnits ?: "")
                                put("sourceScale", diff.sourceScale)
                                put("targetScale", diff.targetScale)
                                put("sourceTranslate", diff.sourceTranslate)
                                put("targetTranslate", diff.targetTranslate)
                            }
                        },
                    )
                }
            },
        )
    }.toString()

    /**
     * Adopts [plan] into [state]: identical plans resume saved progress,
     * changed plans start fresh with the new plan key.
     */
    fun reconcile(
        state: ConversionWizardState,
        plan: DefinitionConversion.ConversionPlan,
    ): ConversionWizardState {
        val key = planKey(plan)
        return if (state.planKey == key) state else ConversionWizardState(planKey = key)
    }

    /**
     * Whether the host's open/restore effect should start the wizard: never
     * in preview mode or with no active definition; a restored open marker
     * reloads even when the session already offered conversion (for example
     * after an Activity recreation); otherwise auto-open only once per
     * session for a dashboard that needs conversion.
     */
    fun shouldOpenWizard(
        previewMode: Boolean,
        hasTarget: Boolean,
        restoredOpen: Boolean,
        sheetPresent: Boolean,
        conversionNeeded: Boolean,
        offered: Boolean,
    ): Boolean = when {
        previewMode || !hasTarget -> false
        sheetPresent -> false
        restoredOpen -> true
        else -> conversionNeeded && !offered
    }

    fun pageIndex(state: ConversionWizardState, plan: DefinitionConversion.ConversionPlan): Int =
        state.position.coerceIn(0, plan.unmatched.size)

    fun isReview(state: ConversionWizardState, plan: DefinitionConversion.ConversionPlan): Boolean =
        pageIndex(state, plan) >= plan.unmatched.size

    fun currentRow(
        state: ConversionWizardState,
        plan: DefinitionConversion.ConversionPlan,
    ): DefinitionConversion.Unmatched? = plan.unmatched.getOrNull(pageIndex(state, plan))

    fun choiceFor(
        state: ConversionWizardState,
        source: String,
    ): DefinitionConversion.ConversionChoice? = state.choices[source]

    fun isValidChoice(
        plan: DefinitionConversion.ConversionPlan,
        source: String,
        choice: DefinitionConversion.ConversionChoice?,
        canDeleteGauges: (String) -> Boolean,
    ): Boolean = when (choice) {
        null -> false
        is DefinitionConversion.ConversionChoice.Mapped ->
            plan.targetNames.any { it.equals(choice.target.trim(), ignoreCase = true) }
        DefinitionConversion.ConversionChoice.LeftUnmapped -> true
        DefinitionConversion.ConversionChoice.Skipped -> true
        DefinitionConversion.ConversionChoice.DeletedGauges -> canDeleteGauges(source)
    }

    fun needsConfirmation(
        state: ConversionWizardState,
        source: String,
        target: String,
        requiresConfirmation: (String, String) -> Boolean,
    ): Boolean = requiresConfirmation(source, target) && source !in state.confirmed

    private fun pageDecided(
        state: ConversionWizardState,
        row: DefinitionConversion.Unmatched,
        plan: DefinitionConversion.ConversionPlan,
        canDeleteGauges: (String) -> Boolean,
        requiresConfirmation: (String, String) -> Boolean,
    ): Boolean {
        val choice = state.choices[row.source] ?: return false
        if (!isValidChoice(plan, row.source, choice, canDeleteGauges)) return false
        if (choice is DefinitionConversion.ConversionChoice.Mapped &&
            needsConfirmation(state, row.source, choice.target, requiresConfirmation)
        ) {
            return false
        }
        return true
    }

    /**
     * Whether Next/Review/Apply is enabled: the current page has an explicit
     * valid choice, and any mapped target that differs in units/scale/offset is
     * confirmed. On the review step every unmatched page must be decided; with
     * zero unmatched channels that is vacuously true.
     */
    fun canProceed(
        state: ConversionWizardState,
        plan: DefinitionConversion.ConversionPlan,
        canDeleteGauges: (String) -> Boolean,
        requiresConfirmation: (String, String) -> Boolean = { _, _ -> false },
    ): Boolean {
        if (isReview(state, plan)) {
            return plan.unmatched.all { row ->
                pageDecided(state, row, plan, canDeleteGauges, requiresConfirmation)
            }
        }
        val row = currentRow(state, plan) ?: return false
        return pageDecided(state, row, plan, canDeleteGauges, requiresConfirmation)
    }

    /** Picking a target stores Map and clears any stale confirmation on a change. */
    fun selectMapped(
        state: ConversionWizardState,
        source: String,
        target: String,
    ): ConversionWizardState {
        val clean = target.trim()
        val current = state.choices[source]
        if (current is DefinitionConversion.ConversionChoice.Mapped &&
            current.target.equals(clean, ignoreCase = true)
        ) {
            return state
        }
        return state.copy(
            choices = state.choices + (source to DefinitionConversion.ConversionChoice.Mapped(clean)),
            confirmed = state.confirmed - source,
        )
    }

    fun selectLeftUnmapped(state: ConversionWizardState, source: String): ConversionWizardState =
        state.copy(
            choices = state.choices + (source to DefinitionConversion.ConversionChoice.LeftUnmapped),
            confirmed = state.confirmed - source,
        )

    fun selectDeleteBinding(state: ConversionWizardState, source: String): ConversionWizardState =
        state.copy(
            choices = state.choices + (source to DefinitionConversion.ConversionChoice.Skipped),
            confirmed = state.confirmed - source,
        )

    /** Delete gauges is refused when no gauge binds [source] primarily. */
    fun selectDeleteGauges(
        state: ConversionWizardState,
        source: String,
        canDeleteGauges: Boolean,
    ): ConversionWizardState {
        if (!canDeleteGauges) return state
        return state.copy(
            choices = state.choices + (source to DefinitionConversion.ConversionChoice.DeletedGauges),
            confirmed = state.confirmed - source,
        )
    }

    fun confirmMapped(
        state: ConversionWizardState,
        source: String,
        target: String,
    ): ConversionWizardState {
        val choice = state.choices[source]
        if (choice !is DefinitionConversion.ConversionChoice.Mapped) return state
        if (!choice.target.equals(target.trim(), ignoreCase = true)) return state
        return state.copy(confirmed = state.confirmed + source)
    }

    fun moveNext(
        state: ConversionWizardState,
        plan: DefinitionConversion.ConversionPlan,
    ): ConversionWizardState = state.copy(
        position = (pageIndex(state, plan) + 1).coerceAtMost(plan.unmatched.size),
    )

    /**
     * Back moves from review to the last channel page, and from a later channel
     * page to the previous one, preserving every choice. At the first page (or
     * the review step when nothing is unmatched) it asks the host to exit.
     */
    fun back(
        state: ConversionWizardState,
        plan: DefinitionConversion.ConversionPlan,
    ): ConversionWizardBack {
        if (isReview(state, plan)) {
            val count = plan.unmatched.size
            return if (count == 0) {
                ConversionWizardBack.Exit
            } else {
                ConversionWizardBack.Moved(state.copy(position = count - 1))
            }
        }
        val index = pageIndex(state, plan)
        return if (index > 0) {
            ConversionWizardBack.Moved(state.copy(position = index - 1))
        } else {
            ConversionWizardBack.Exit
        }
    }

    fun jumpTo(
        state: ConversionWizardState,
        plan: DefinitionConversion.ConversionPlan,
        index: Int,
    ): ConversionWizardState = if (index in plan.unmatched.indices) {
        state.copy(position = index)
    } else {
        state
    }

    /** Each review row in the plan's deterministic unmatched order. */
    fun reviewDecisions(
        plan: DefinitionConversion.ConversionPlan,
        state: ConversionWizardState,
    ): List<ConversionReviewDecision> = plan.unmatched.map { row ->
        ConversionReviewDecision(row = row, choice = state.choices[row.source])
    }

    /**
     * The map Apply hands to the converter: every unmatched source's explicit
     * choice in plan order, with mapped targets resolved to the plan's canonical
     * spelling. Auto-matched channels are not choices and are omitted.
     */
    fun assembleChoices(
        state: ConversionWizardState,
        plan: DefinitionConversion.ConversionPlan,
    ): Map<String, DefinitionConversion.ConversionChoice> {
        val out = LinkedHashMap<String, DefinitionConversion.ConversionChoice>()
        for (row in plan.unmatched) {
            val choice = state.choices[row.source] ?: continue
            out[row.source] = when (choice) {
                is DefinitionConversion.ConversionChoice.Mapped -> {
                    val canonical = plan.targetNames.firstOrNull {
                        it.equals(choice.target.trim(), ignoreCase = true)
                    } ?: choice.target.trim()
                    DefinitionConversion.ConversionChoice.Mapped(canonical)
                }
                else -> choice
            }
        }
        return out
    }

    /** Null when the source entry is absent from the manifest: no phantom warning. */
    fun unitScaleDiff(
        source: ChannelManifest?,
        target: ChannelManifest,
        sourceName: String,
        targetName: String,
    ): DefinitionConversion.UnitScaleDiff? =
        source?.let { DefinitionConversion.diffFor(it, target, sourceName, targetName) }

    /** Entry-based diff for callers holding cached [DefinitionConversion.channelsOf] maps. */
    fun unitScaleDiff(
        source: ChannelEntry?,
        target: ChannelEntry?,
    ): DefinitionConversion.UnitScaleDiff? = DefinitionConversion.diffFor(source, target)

    fun requiresConfirmation(
        source: ChannelManifest?,
        target: ChannelManifest,
        sourceName: String,
        targetName: String,
    ): Boolean = unitScaleDiff(source, target, sourceName, targetName) != null
}

/** The source kind label shown in the source-facts panel. */
internal fun sourceKindLabel(entry: ChannelEntry?): String = when {
    entry == null -> "not in source definition"
    entry.bits != null -> "bits"
    entry.source == EntrySource.expression -> "expression"
    entry.raw != null -> "scalar"
    else -> entry.source.name
}

/** Compact number text for scales, offsets and unit/scale details. */
internal fun formatWizardNumber(value: Double): String {
    if (value.isFinite() && value == value.toLong().toDouble()) return value.toLong().toString()
    return value.toString()
}

/** One binding-usage line naming the gauge, data/named input, and primary/fallback role. */
internal fun usageBindingText(binding: DefinitionConversion.ChannelUsage.Binding): String {
    val where = binding.input?.let { "input \"$it\"" } ?: "data"
    val role = when (binding.role) {
        DefinitionConversion.ChannelUsage.BindingRole.PRIMARY -> "primary"
        DefinitionConversion.ChannelUsage.BindingRole.FALLBACK -> "fallback"
    }
    return "${binding.gauge} — $where $role"
}

/** Delete-gauges option text using the document count, with distinct labels for display. */
internal fun deleteGaugesSummary(primaryGaugeCount: Int, primaryGaugeNames: List<String>): String = when {
    primaryGaugeCount <= 0 ->
        "Disabled: no gauge binds this channel as a primary channel."
    primaryGaugeCount == 1 ->
        "Deletes 1 gauge: ${primaryGaugeNames.firstOrNull() ?: "Unnamed gauge"}"
    primaryGaugeNames.isEmpty() ->
        "Deletes $primaryGaugeCount gauges"
    else ->
        "Deletes $primaryGaugeCount gauges: ${primaryGaugeNames.joinToString(", ")}"
}
