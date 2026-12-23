package dev.gyattodash.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.AnalogEdits

/**
 * Binding's value transform (Spec #190 / ticket #201): data.value_scale and
 * data.value_offset, per-control writes validated through #197. Units remain
 * suffix-only; definition conversion stays separate and is explained in the
 * InfoHint.
 */
@Composable
internal fun BindingValueTransformControls(
    gaugeId: String,
    behavior: AnalogEdits.Behavior,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    Spacer(Modifier.height(12.dp))
    LabelWithInfo(
        label = "Value transform",
        detail = "Applied to the decoded value before motion, thresholds, zones and " +
            "readout: raw × scale + offset. Units stay suffix-only; definition " +
            "conversion is separate.",
    )
    Spacer(Modifier.height(4.dp))
    AdaptiveFieldPair(
        first = { fieldModifier ->
            AnalogNumberField(
                stateKey = "$gaugeId/binding/value_scale",
                label = "Scale",
                external = behavior.valueScale,
                modifier = fieldModifier,
                supportingText = "Default 1; 0 allowed",
                allowNegative = true,
                enabled = enabled,
                onInvalid = onInvalid,
                onEdit = onEdit,
                request = { AnalogEditorActions.valueTransform(behavior, behavior.copy(valueScale = it)) },
            )
        },
        second = { fieldModifier ->
            AnalogNumberField(
                stateKey = "$gaugeId/binding/value_offset",
                label = "Offset",
                external = behavior.valueOffset,
                modifier = fieldModifier,
                supportingText = "Default 0",
                allowNegative = true,
                enabled = enabled,
                onInvalid = onInvalid,
                onEdit = onEdit,
                request = { AnalogEditorActions.valueTransform(behavior, behavior.copy(valueOffset = it)) },
            )
        },
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        AnalogButton(
            label = "Reset value transform",
            enabled = enabled,
            onClick = {
                onInvalid(null)
                onEdit(AnalogEditorActions.resetValueTransform())
            },
        )
    }
}

/**
 * Gauge response's motion primitives, per-gauge refresh_hz and startup sweep.
 * The six preset chips stay above; these are optional overrides on the preset.
 */
@Composable
internal fun GaugeResponsePrimitivesControls(
    gaugeId: String,
    motion: AnalogEdits.Motion,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    Spacer(Modifier.height(8.dp))
    CollapsibleSubGroup(
        title = "Motion primitives",
        detail = "Optional motion model overrides on top of the selected preset; " +
            "blank removes an override. Per-element, spike, blink and per-state motion " +
            "stay document/AI-authored.",
        stateKey = analogGroupStateKey("GaugeResponse", "Motion primitives"),
    ) {
        AnalogChoiceField(
            label = "Motion model",
            options = enumOptions(AnalogEdits.MOTION_MODELS),
            selected = motion.model,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.motion(motion, motion.copy(model = it))) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/response/tau_ms",
            label = "Tau (ms)",
            external = motion.tauMs,
            supportingText = "EMA time constant; greater than 0",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.motion(motion, motion.copy(tauMs = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/response/stiffness",
            label = "Stiffness",
            external = motion.stiffness,
            supportingText = "Greater than 0",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.motion(motion, motion.copy(stiffness = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/response/damping_ratio",
            label = "Damping ratio",
            external = motion.dampingRatio,
            supportingText = "Greater than 0",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.motion(motion, motion.copy(dampingRatio = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/response/rise_scale",
            label = "Rise scale",
            external = motion.riseScale,
            supportingText = "Greater than 0",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.motion(motion, motion.copy(riseScale = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/response/fall_scale",
            label = "Fall scale",
            external = motion.fallScale,
            supportingText = "Greater than 0",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.motion(motion, motion.copy(fallScale = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/response/max_slew",
            label = "Max slew",
            external = motion.maxSlew,
            supportingText = "Range per second; greater than 0",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.motion(motion, motion.copy(maxSlew = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/response/deadband",
            label = "Deadband",
            external = motion.deadband,
            supportingText = "0 to less than 0.5",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.motion(motion, motion.copy(deadband = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/response/refresh_hz",
            label = "Refresh rate (Hz)",
            external = motion.refreshHz,
            supportingText = "1–120; per-gauge draw cap",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.refreshHz(it) },
        )

        AnalogChoiceField(
            label = "Startup sweep",
            options = listOf("Off" to false, "On" to true),
            selected = motion.startupSweep != null,
            enabled = enabled,
            detail = "One-time min → max → live self-test on first mount; off when " +
                "absent. Duration defaults to 1200 ms (100–10000) and easing to ease_out.",
            onSelect = { on ->
                if (on == true) {
                    if (motion.startupSweep == null) {
                        onEdit(AnalogEditorActions.startupSweep(AnalogEdits.StartupSweep()))
                    }
                } else if (motion.startupSweep != null) {
                    onEdit(AnalogEditorActions.startupSweep(null))
                }
            },
        )
        val sweep = motion.startupSweep
        if (sweep != null) {
            AnalogNumberField(
                stateKey = "$gaugeId/response/sweep_duration",
                label = "Sweep duration (ms)",
                external = sweep.durationMs,
                supportingText = "100–10000; default 1200",
                enabled = enabled,
                onInvalid = onInvalid,
                onEdit = onEdit,
                request = { AnalogEditorActions.motion(motion, motion.copy(startupSweep = sweep.copy(durationMs = it))) },
            )
            AnalogChoiceField(
                label = "Sweep easing",
                options = enumOptions(AnalogEdits.STARTUP_EASINGS),
                selected = sweep.easing,
                enabled = enabled,
                onSelect = { onEdit(AnalogEditorActions.motion(motion, motion.copy(startupSweep = sweep.copy(easing = it)))) },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            AnalogButton(
                label = "Reset response primitives",
                enabled = enabled,
                onClick = {
                    onInvalid(null)
                    onEdit(AnalogEditorActions.resetMotionPrimitives())
                },
            )
        }
    }
}
