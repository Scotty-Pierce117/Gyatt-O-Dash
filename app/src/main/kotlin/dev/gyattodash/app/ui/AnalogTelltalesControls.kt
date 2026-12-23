package dev.gyattodash.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.gyattodash.decoder.AnalogEdits

/**
 * Peak/min telltale controls (ticket #202): the data.peak_hold/min_hold
 * toggles plus optional style tokens for the runtime peak and min markers.
 * State colours stay in State colours; telltales are volatile and reset by the
 * dashboard's Reset telltales action.
 */
@Composable
internal fun TelltalesControls(
    gaugeId: String,
    behavior: AnalogEdits.Behavior,
    telltales: AnalogEdits.Telltales,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    CollapsibleSubGroup(
        title = "Peak & min telltales",
        stateKey = analogGroupStateKey("ZonesAndMarkers", "Peak & min telltales"),
        detail = "Runtime max/min tick markers. peak_hold/min_hold enable tracking " +
            "per gauge (volatile; Reset telltales clears live hosts). Style tokens are " +
            "optional overrides; blank or Default removes them.",
    ) {
        AnalogToggleField(
            label = "Peak telltale",
            selected = behavior.peakHold,
            enabled = enabled,
            detail = "Track and draw the runtime maximum (data.peak_hold).",
            onSelect = { onEdit(AnalogEditorActions.telltaleToggles(behavior, behavior.copy(peakHold = it))) },
        )
        AnalogToggleField(
            label = "Min telltale",
            selected = behavior.minHold,
            enabled = enabled,
            detail = "Track and draw the runtime minimum (data.min_hold).",
            onSelect = { onEdit(AnalogEditorActions.telltaleToggles(behavior, behavior.copy(minHold = it))) },
        )
        TelltaleStyleBlock(
            gaugeId = gaugeId,
            side = "peak",
            spec = telltales.peak,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            onSpec = { spec ->
                AnalogEditorActions.telltales(telltales, telltales.copy(peak = spec))
            },
        )
        TelltaleStyleBlock(
            gaugeId = gaugeId,
            side = "min",
            spec = telltales.min,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            onSpec = { spec ->
                AnalogEditorActions.telltales(telltales, telltales.copy(min = spec))
            },
        )
    }
}

@Composable
private fun TelltaleStyleBlock(
    gaugeId: String,
    side: String,
    spec: AnalogEdits.Telltale?,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
    onSpec: (AnalogEdits.Telltale?) -> AnalogEditRequest,
) {
    val title = side.replaceFirstChar { it.uppercase() }
    if (spec == null) {
        AnalogButton(
            label = "Add $side style",
            enabled = enabled,
            onClick = {
                onInvalid(null)
                onEdit(onSpec(AnalogEdits.Telltale()))
            },
        )
        return
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text("$title style", style = MaterialTheme.typography.labelLarge)
        AnalogChoiceField(
            label = "Shape",
            options = enumOptions(AnalogEdits.MARKER_SHAPES),
            selected = spec.shape,
            enabled = enabled,
            onSelect = { onEdit(onSpec(spec.copy(shape = it))) },
        )
        AnalogColourControl(
            label = "$title colour",
            colour = spec.colour,
            enabled = enabled,
            dialogTitle = "$title telltale colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(onSpec(spec.copy(colour = it))) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/telltales/$side/size",
            label = "Size",
            external = spec.size,
            supportingText = "0 to 1; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { onSpec(spec.copy(size = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/telltales/$side/radius",
            label = "Radius",
            external = spec.radius,
            supportingText = "0 to 1.5; share of face radius; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { onSpec(spec.copy(radius = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/telltales/$side/width",
            label = "Width",
            external = spec.width,
            supportingText = "0 to 0.5; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { onSpec(spec.copy(width = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/telltales/$side/opacity",
            label = "Opacity",
            external = spec.opacity,
            supportingText = "0 to 1; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { onSpec(spec.copy(opacity = it)) },
        )
        AnalogButton(
            label = "Remove $side style",
            enabled = enabled,
            onClick = {
                onInvalid(null)
                onEdit(onSpec(null))
            },
        )
    }
}
