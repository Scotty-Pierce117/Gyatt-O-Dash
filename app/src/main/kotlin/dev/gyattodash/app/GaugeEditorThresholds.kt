package dev.gyattodash.app

import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.Thresholds

/**
 * Pure editing/validation helpers for the gauge editor's Thresholds section
 * (issue #146): the standalone gauge form unchanged, and a group member's
 * inline group fields (four boundaries, per-boundary jitter and fade) using the
 * same model and validation messages the removed Group editor used.
 */

/** The inline Thresholds form's draft text for a group's model values. */
internal data class GroupThresholdInputs(
    /** Boundary token (`low_crit`, `low_warn`, `warn`, `crit`) to field text. */
    val boundaries: Map<String, String>,
    /** Boundary token to jitter field text. */
    val jitter: Map<String, String>,
    /** Fade field text; blank clears the override. */
    val fade: String,
)

/** Parsing outcome for a group's inline Thresholds fields. */
internal sealed interface GroupThresholdsOutcome {
    data class Ok(
        val thresholds: Thresholds.Values,
        val jitter: Map<String, Double?>,
        val fadeMs: Double?,
    ) : GroupThresholdsOutcome

    data class Invalid(val message: String) : GroupThresholdsOutcome
}

/** Parsing outcome for a standalone gauge's Thresholds fields. */
internal sealed interface StandaloneThresholdsOutcome {
    data class Ok(
        val thresholds: Thresholds.Values,
        val jitter: Double?,
        val fadeMs: Double?,
    ) : StandaloneThresholdsOutcome

    data class Invalid(val message: String) : StandaloneThresholdsOutcome
}

internal object GaugeEditorThresholds {

    const val NON_NUMERIC_THRESHOLD = "Every non-blank threshold must be a number."
    const val NON_NUMERIC_JITTER = "Every non-blank jitter must be a number."
    const val NON_NUMERIC_FADE = "The fade must be a number of milliseconds."
    const val NON_NUMERIC_ZONE_JITTER = "Jitter must be a number of channel units."

    /** The initial inline field text for a member's group model. */
    fun fieldsFor(group: GroupEdits.Facts): GroupThresholdInputs = GroupThresholdInputs(
        boundaries = Thresholds.BOUNDARIES.associateWith { boundary ->
            numberText(group.thresholds.get(boundary))
        },
        jitter = Thresholds.BOUNDARIES.associateWith { boundary ->
            numberText(group.jitter[boundary])
        },
        fade = numberText(group.fadeMs),
    )

    /** The inline group caption naming how many members share the threshold set. */
    fun groupCaption(memberCount: Int): String {
        val count = memberCount.coerceAtLeast(0)
        return if (count == 1) {
            "The group's thresholds are shared by its 1 member."
        } else {
            "All $count members share these thresholds."
        }
    }

    /** Validates and parses a group member's inline Thresholds fields. */
    fun parseGroup(inputs: GroupThresholdInputs): GroupThresholdsOutcome {
        val boundaryTexts = Thresholds.BOUNDARIES.map { inputs.boundaries[it].orEmpty() }
        if (
            boundaryTexts.any { it.isNotBlank() } &&
            boundaryTexts.any { it.isNotBlank() && EditTransform.parse(it) == null }
        ) {
            return GroupThresholdsOutcome.Invalid(NON_NUMERIC_THRESHOLD)
        }
        val thresholds = Thresholds.Values(
            lowCrit = EditTransform.parse(inputs.boundaries["low_crit"].orEmpty()),
            lowWarn = EditTransform.parse(inputs.boundaries["low_warn"].orEmpty()),
            warn = EditTransform.parse(inputs.boundaries["warn"].orEmpty()),
            crit = EditTransform.parse(inputs.boundaries["crit"].orEmpty()),
        )
        val jitterTexts = Thresholds.BOUNDARIES.map { inputs.jitter[it].orEmpty() }
        if (jitterTexts.any { it.isNotBlank() && EditTransform.parse(it) == null }) {
            return GroupThresholdsOutcome.Invalid(NON_NUMERIC_JITTER)
        }
        val jitter = Thresholds.BOUNDARIES.associateWith { boundary ->
            EditTransform.parse(inputs.jitter[boundary].orEmpty())
        }
        val fade = EditTransform.parse(inputs.fade)
        if (inputs.fade.isNotBlank() && fade == null) {
            return GroupThresholdsOutcome.Invalid(NON_NUMERIC_FADE)
        }
        var problem = Thresholds.problem(thresholds) ?: Thresholds.fadeProblem(fade)
        if (problem == null) {
            for (boundary in Thresholds.BOUNDARIES) {
                problem = Thresholds.marginProblem(jitter[boundary], "${stateLabel(boundary)} jitter")
                if (problem != null) break
            }
        }
        return if (problem == null) {
            GroupThresholdsOutcome.Ok(thresholds, jitter, fade)
        } else {
            GroupThresholdsOutcome.Invalid(problem)
        }
    }

    /** Validates and parses a standalone gauge's Thresholds fields unchanged. */
    fun parseStandalone(
        lowCrit: String,
        lowWarn: String,
        warn: String,
        crit: String,
        jitter: String,
        fade: String,
    ): StandaloneThresholdsOutcome {
        val texts = listOf(lowCrit, lowWarn, warn, crit)
        if (texts.any { it.isNotBlank() && EditTransform.parse(it) == null }) {
            return StandaloneThresholdsOutcome.Invalid(NON_NUMERIC_THRESHOLD)
        }
        val values = Thresholds.Values(
            lowCrit = EditTransform.parse(lowCrit),
            lowWarn = EditTransform.parse(lowWarn),
            warn = EditTransform.parse(warn),
            crit = EditTransform.parse(crit),
        )
        val jitterValue = EditTransform.parse(jitter)
        if (jitter.isNotBlank() && jitterValue == null) {
            return StandaloneThresholdsOutcome.Invalid(NON_NUMERIC_ZONE_JITTER)
        }
        val fadeValue = EditTransform.parse(fade)
        if (fade.isNotBlank() && fadeValue == null) {
            return StandaloneThresholdsOutcome.Invalid(NON_NUMERIC_FADE)
        }
        val problem = Thresholds.problem(values)
            ?: Thresholds.marginProblem(jitterValue, "Jitter")
            ?: Thresholds.fadeProblem(fadeValue)
        return if (problem == null) {
            StandaloneThresholdsOutcome.Ok(values, jitterValue, fadeValue)
        } else {
            StandaloneThresholdsOutcome.Invalid(problem)
        }
    }
}
