package dev.gyattodash.app

import androidx.compose.runtime.Composable
import dev.gyattodash.decoder.AnalogEdits

@Composable
internal fun RangeHandlingControls(
    gaugeId: String,
    range: AnalogEdits.RangeStyle,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    CollapsibleSubGroup(
        title = "Range handling",
        stateKey = analogGroupStateKey("ScaleAndTicks", "Range handling"),
        detail = "Over/under-range readout and pegged-end indicator. Raw shows the " +
            "unclamped value; clamp stops at the range; optional colours default to " +
            "palette crit / low_crit.",
    ) {
        AnalogChoiceField(
            label = "Readout mode",
            options = enumOptions(AnalogEdits.RANGE_READOUTS),
            selected = range.readout,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.rangeStyle(range, range.copy(readout = it))) },
        )
        AnalogChoiceField(
            label = "Off-range indicator",
            options = enumOptions(AnalogEdits.RANGE_INDICATORS),
            selected = range.indicator,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.rangeStyle(range, range.copy(indicator = it))) },
        )
        AnalogColourControl(
            label = "Over-range colour",
            colour = range.overColour,
            enabled = enabled,
            dialogTitle = "Over-range colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(AnalogEditorActions.rangeStyle(range, range.copy(overColour = it))) },
        )
        AnalogColourControl(
            label = "Under-range colour",
            colour = range.underColour,
            enabled = enabled,
            dialogTitle = "Under-range colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(AnalogEditorActions.rangeStyle(range, range.copy(underColour = it))) },
        )
    }
}

@Composable
internal fun TrackControls(
    gaugeId: String,
    track: AnalogEdits.Track,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    CollapsibleSubGroup(
        title = "Track",
        stateKey = analogGroupStateKey("ScaleAndTicks", "Track"),
        detail = "The scale track ring behind ticks and zones. Unset tokens keep the " +
            "renderer's current track (arc meters show one; needle dials do not).",
    ) {
        AnalogToggleField(
            label = "Track visible",
            selected = track.visible,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.track(track, track.copy(visible = it))) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/track/width",
            label = "Track width",
            external = track.width,
            supportingText = "0 to 0.5",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.track(track, track.copy(width = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/track/opacity",
            label = "Track opacity",
            external = track.opacity,
            supportingText = "0 to 1",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.track(track, track.copy(opacity = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/track/radius",
            label = "Track radius",
            external = track.radius,
            supportingText = "0 to 1.5; share of face radius",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.track(track, track.copy(radius = it)) },
        )
        AnalogColourControl(
            label = "Track colour",
            colour = track.colour,
            enabled = enabled,
            dialogTitle = "Track colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(AnalogEditorActions.track(track, track.copy(colour = it))) },
        )
        AnalogChoiceField(
            label = "Track caps",
            options = enumOptions(AnalogEdits.LINE_CAPS),
            selected = track.caps,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.track(track, track.copy(caps = it))) },
        )
    }
}

@Composable
internal fun TicksCountAndStepControls(
    gaugeId: String,
    ticks: AnalogEdits.Ticks,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    CollapsibleSubGroup(
        title = "Tick counts & steps",
        stateKey = analogGroupStateKey("ScaleAndTicks", "Tick counts & steps"),
        detail = "Counts are fallbacks; value steps override them when set. Step " +
            "values are in channel units and must be greater than 0.",
    ) {
        AnalogIntField(
            stateKey = "$gaugeId/ticks/major",
            label = "Major tick count",
            external = ticks.major,
            supportingText = "0–120; fallback count",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.ticks(ticks, ticks.copy(major = it)) },
        )
        AnalogIntField(
            stateKey = "$gaugeId/ticks/minor_per_major",
            label = "Minor ticks per major",
            external = ticks.minorPerMajor,
            supportingText = "0–24; fallback count",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.ticks(ticks, ticks.copy(minorPerMajor = it)) },
        )
        AnalogIntField(
            stateKey = "$gaugeId/ticks/mid_per_major",
            label = "Mid ticks per major",
            external = ticks.midPerMajor,
            supportingText = "0–24; fallback count",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.ticks(ticks, ticks.copy(midPerMajor = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/ticks/major_step",
            label = "Major step",
            external = ticks.majorStep,
            supportingText = "Channel units; greater than 0",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.ticks(ticks, ticks.copy(majorStep = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/ticks/mid_step",
            label = "Mid step",
            external = ticks.midStep,
            supportingText = "Channel units; greater than 0",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.ticks(ticks, ticks.copy(midStep = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/ticks/minor_step",
            label = "Minor step",
            external = ticks.minorStep,
            supportingText = "Channel units; greater than 0",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.ticks(ticks, ticks.copy(minorStep = it)) },
        )
    }
}

@Composable
internal fun TicksSizeAndColourControls(
    gaugeId: String,
    ticks: AnalogEdits.Ticks,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    CollapsibleSubGroup(
        title = "Tick sizes & colours",
        stateKey = analogGroupStateKey("ScaleAndTicks", "Tick sizes & colours"),
        detail = "Per-class lengths (0 to 1) and widths (0 to 0.5), plus colours. " +
            "Major colour defaults to palette trim; colours accept CSS #hex, rgb() or rgba().",
    ) {
        AnalogNumberField(
            stateKey = "$gaugeId/ticks/length",
            label = "Major length",
            external = ticks.length,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.ticks(ticks, ticks.copy(length = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/ticks/width",
            label = "Major width",
            external = ticks.width,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.ticks(ticks, ticks.copy(width = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/ticks/mid_length",
            label = "Mid length",
            external = ticks.midLength,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.ticks(ticks, ticks.copy(midLength = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/ticks/mid_width",
            label = "Mid width",
            external = ticks.midWidth,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.ticks(ticks, ticks.copy(midWidth = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/ticks/minor_length",
            label = "Minor length",
            external = ticks.minorLength,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.ticks(ticks, ticks.copy(minorLength = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/ticks/minor_width",
            label = "Minor width",
            external = ticks.minorWidth,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.ticks(ticks, ticks.copy(minorWidth = it)) },
        )
        AnalogColourControl(
            label = "Major tick colour",
            colour = ticks.colour,
            enabled = enabled,
            dialogTitle = "Major tick colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(AnalogEditorActions.ticks(ticks, ticks.copy(colour = it))) },
        )
        AnalogColourControl(
            label = "Mid tick colour",
            colour = ticks.midColour,
            enabled = enabled,
            dialogTitle = "Mid tick colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(AnalogEditorActions.ticks(ticks, ticks.copy(midColour = it))) },
        )
        AnalogColourControl(
            label = "Minor tick colour",
            colour = ticks.minorColour,
            enabled = enabled,
            dialogTitle = "Minor tick colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(AnalogEditorActions.ticks(ticks, ticks.copy(minorColour = it))) },
        )
    }
}
