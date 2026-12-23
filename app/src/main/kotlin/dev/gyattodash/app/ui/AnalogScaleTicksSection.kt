package dev.gyattodash.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.AnalogEdits
import dev.gyattodash.decoder.GaugeEdits

/**
 * Scale & ticks (Spec #194, ticket #201): scale type linear/log/custom with
 * monotonic breakpoint rows, over/under-range handling, track tokens, and all
 * tick classes/steps/count fallbacks/length/width/colour/shape/radius/
 * placement/skip_small/zone_colours.
 */
@Composable
internal fun ScaleAndTicksSection(
    gaugeId: String,
    facts: GaugeEdits.Facts,
    message: String?,
    writesPaused: Boolean,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val analog = facts.analog
    val scale = analog.scale
    var localError by rememberSaveable(gaugeId) { mutableStateOf<String?>(null) }
    val enabled = !writesPaused
    val onInvalid: (String?) -> Unit = { localError = it }
    val submit: (AnalogEditRequest) -> Unit = { request ->
        localError = null
        onEdit(request)
    }

    CaptionWithInfo(
        text = "Scale mapping, range handling, track and ticks.",
        title = "Scale & ticks",
        detail = "Overrides the renderer preset. Blank fields and Default remove " +
            "overrides; Reset section clears data.scale, ticks, track, range " +
            "handling and the trim palette token in one undoable step without " +
            "touching range or thresholds.",
    )
    Spacer(Modifier.height(8.dp))

    Text("Scale", style = MaterialTheme.typography.titleSmall)
    AnalogChoiceField(
        label = "Scale type",
        options = enumOptions(AnalogEdits.SCALE_TYPES),
        selected = scale.type,
        enabled = enabled,
        detail = "Linear is the default. Log requires a positive data range; " +
            "Custom uses the breakpoint list below and switching away from Custom " +
            "clears it.",
        onSelect = { type ->
            submit(
                AnalogEditorActions.scale(
                    scale,
                    AnalogEditorActions.scaleForType(scale, type, facts.min, facts.max),
                ),
            )
        },
    )
    if (scale.type == "custom") {
        ScaleBreakpointRows(
            gaugeId = gaugeId,
            scale = scale,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = submit,
        )
    }

    RangeHandlingControls(
        gaugeId = gaugeId,
        range = analog.range,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
    )
    TrackControls(
        gaugeId = gaugeId,
        track = analog.track,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
    )
    AnalogColourControl(
        label = "Trim colour",
        colour = analog.palette["trim"],
        enabled = enabled,
        dialogTitle = "Trim colour",
        validate = { value -> AnalogEdits.paletteColourProblem("trim", value) },
        onColour = { submit(AnalogEditorActions.palette("trim", it)) },
        detail = "Default tick and structural trim colour; blank restores the palette default.",
    )

    Spacer(Modifier.height(4.dp))
    Text("Ticks", style = MaterialTheme.typography.titleSmall)
    val ticks = analog.ticks
    AnalogChoiceField(
        label = "Tick shape",
        options = enumOptions(AnalogEdits.TICK_SHAPES),
        selected = ticks.shape,
        enabled = enabled,
        onSelect = { submit(AnalogEditorActions.ticks(ticks, ticks.copy(shape = it))) },
    )
    AnalogChoiceField(
        label = "Tick placement",
        options = enumOptions(AnalogEdits.TICK_PLACEMENTS),
        selected = ticks.placement,
        enabled = enabled,
        onSelect = { submit(AnalogEditorActions.ticks(ticks, ticks.copy(placement = it))) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/ticks/radius",
        label = "Tick radius",
        external = ticks.radius,
        supportingText = "0 to 1.5; share of face radius; blank default",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
        request = { AnalogEditorActions.ticks(ticks, ticks.copy(radius = it)) },
    )
    AnalogToggleField(
        label = "Zone colours on ticks",
        selected = ticks.zoneColours,
        enabled = enabled,
        detail = "Colour each tick by the threshold state band it marks; normal " +
            "keeps the class colour.",
        onSelect = { submit(AnalogEditorActions.ticks(ticks, ticks.copy(zoneColours = it))) },
    )
    AnalogToggleField(
        label = "Skip small ticks",
        selected = ticks.skipSmall,
        enabled = enabled,
        onSelect = { submit(AnalogEditorActions.ticks(ticks, ticks.copy(skipSmall = it))) },
    )
    TicksCountAndStepControls(
        gaugeId = gaugeId,
        ticks = ticks,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
    )
    TicksSizeAndColourControls(
        gaugeId = gaugeId,
        ticks = ticks,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
    )

    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    AnalogResetFooter(
        enabled = enabled,
        onReset = {
            localError = null
            onEdit(AnalogEditorActions.resetScaleAndTicks())
        },
    )
}

@Composable
private fun ScaleBreakpointRows(
    gaugeId: String,
    scale: AnalogEdits.Scale,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val points = scale.breakpoints
    val nextPoints = AnalogEditorActions.insertBreakpoint(points)
    Column(modifier = Modifier.fillMaxWidth()) {
        LabelWithInfo(
            label = "Breakpoints",
            detail = "Strictly increasing values and positions; the first point is 0 " +
                "and the last is 1. Add splits the last segment so the list stays valid.",
        )
        points.forEachIndexed { index, point ->
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Point ${index + 1}",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    if (index != 0 && index != points.lastIndex) {
                        AnalogButton(
                            label = "Remove",
                            enabled = enabled,
                            onClick = {
                                onInvalid(null)
                                onEdit(AnalogEditorActions.removeBreakpoint(index))
                            },
                        )
                    }
                }
                AnalogRequiredNumberField(
                    stateKey = "$gaugeId/scale/bp/$index/value",
                    label = "Value",
                    external = point.value,
                    enabled = enabled,
                    allowNegative = true,
                    onInvalid = onInvalid,
                    onEdit = onEdit,
                    request = {
                        AnalogEditorActions.updateBreakpoint(index, scale, point.copy(value = it))
                    },
                )
                AnalogRequiredNumberField(
                    stateKey = "$gaugeId/scale/bp/$index/pct",
                    label = "Percent",
                    external = point.pct,
                    supportingText = "0 to 1",
                    enabled = enabled,
                    onInvalid = onInvalid,
                    onEdit = onEdit,
                    request = {
                        AnalogEditorActions.updateBreakpoint(index, scale, point.copy(pct = it))
                    },
                )
                HorizontalDivider()
            }
        }
        AnalogButton(
            label = "Add breakpoint",
            filled = true,
            enabled = enabled && nextPoints != null,
            onClick = {
                val next = nextPoints ?: return@AnalogButton
                onInvalid(null)
                onEdit(AnalogEditorActions.scale(scale, scale.copy(breakpoints = next)))
            },
        )
        if (points.size >= AnalogEdits.MAX_BREAKPOINTS) {
            Text(
                "Maximum ${AnalogEdits.MAX_BREAKPOINTS} breakpoints.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (nextPoints == null) {
            Text(
                "Add a wider segment before adding another point.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
