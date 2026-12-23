package dev.gyattodash.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.gyattodash.decoder.AnalogEdits

/**
 * The marker list editor (ticket #202): add/update/remove rows, each with
 * exactly one fixed channel value or named data.inputs channel, plus optional
 * label, colour, shape, radius, width and opacity. Not screen-draggable.
 */
@Composable
internal fun MarkersControls(
    gaugeId: String,
    markers: List<AnalogEdits.Marker>,
    inputs: Set<String>,
    min: Double?,
    max: Double?,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    CollapsibleSubGroup(
        title = "Markers",
        stateKey = analogGroupStateKey("ZonesAndMarkers", "Markers"),
        detail = "Pointer bugs on the dial. Each marker is either a fixed value in " +
            "channel units or a named data.inputs channel (exactly one), optionally " +
            "labelled and styled. Markers are not screen-draggable.",
    ) {
        if (markers.isEmpty()) {
            Text(
                "No markers.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        markers.forEachIndexed { index, marker ->
            MarkerRow(
                gaugeId = gaugeId,
                index = index,
                marker = marker,
                markers = markers,
                inputs = inputs,
                min = min,
                max = max,
                enabled = enabled,
                onInvalid = onInvalid,
                onEdit = onEdit,
            )
            HorizontalDivider()
        }
        AnalogButton(
            label = "Add marker",
            filled = true,
            enabled = enabled && markers.size < AnalogEdits.MAX_MARKERS,
            onClick = {
                onInvalid(null)
                onEdit(
                    AnalogEditorActions.addMarker(
                        AnalogEditorActions.defaultMarker(min, max),
                    ),
                )
            },
        )
        when {
            markers.size >= AnalogEdits.MAX_MARKERS -> Text(
                "Maximum ${AnalogEdits.MAX_MARKERS} markers.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            inputs.isEmpty() -> Text(
                "No named inputs (data.inputs); markers use fixed values.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MarkerRow(
    gaugeId: String,
    index: Int,
    marker: AnalogEdits.Marker,
    markers: List<AnalogEdits.Marker>,
    inputs: Set<String>,
    min: Double?,
    max: Double?,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val source = AnalogEditorActions.markerSource(marker)
    val update: (AnalogEdits.Marker) -> AnalogEditRequest = { next ->
        AnalogEditorActions.updateMarker(index, marker, next, markers)
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Marker ${index + 1}",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge,
            )
            AnalogButton(
                label = "Remove",
                enabled = enabled,
                onClick = {
                    onInvalid(null)
                    onEdit(AnalogEditorActions.removeMarker(index))
                },
            )
        }
        if (inputs.isNotEmpty() || marker.input != null) {
            AnalogChoiceField(
                label = "Marker source",
                options = listOf("Fixed value" to "value", "Input" to "input"),
                selected = source,
                enabled = enabled,
                onSelect = { chosen ->
                    if (chosen != null && chosen != source) {
                        onEdit(
                            update(
                                AnalogEditorActions.markerWithSource(
                                    marker = marker,
                                    source = chosen,
                                    inputs = inputs,
                                    min = min,
                                    max = max,
                                ),
                            ),
                        )
                    }
                },
            )
        } else {
            LabelWithInfo(
                label = "Source: fixed value",
                detail = "Add named channels to data.inputs to place a live input marker.",
            )
        }
        if (source == "input") {
            AnalogChoiceField(
                label = "Input channel",
                options = AnalogEditorActions.markerInputOptions(inputs, marker.input)
                    .map { it to it },
                selected = marker.input,
                enabled = enabled,
                onSelect = { chosen ->
                    if (chosen != null && chosen != marker.input) {
                        onEdit(update(marker.copy(input = chosen)))
                    }
                },
            )
        } else {
            AnalogRequiredNumberField(
                stateKey = "$gaugeId/markers/$index/value",
                label = "Value",
                external = AnalogEditorActions.markerFixedValue(marker, min, max),
                supportingText = "Channel units",
                enabled = enabled,
                allowNegative = true,
                onInvalid = onInvalid,
                onEdit = onEdit,
                request = { update(marker.copy(value = it)) },
            )
        }
        AnalogTextOverrideField(
            stateKey = "$gaugeId/markers/$index/label",
            label = "Label",
            external = marker.label,
            supportingText = "Optional",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { update(marker.copy(label = it)) },
        )
        AnalogColourControl(
            label = "Marker colour",
            colour = marker.colour,
            enabled = enabled,
            dialogTitle = "Marker ${index + 1} colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(update(marker.copy(colour = it))) },
        )
        AnalogChoiceField(
            label = "Marker shape",
            options = enumOptions(AnalogEdits.MARKER_SHAPES),
            selected = marker.shape,
            enabled = enabled,
            onSelect = { onEdit(update(marker.copy(shape = it))) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/markers/$index/radius",
            label = "Radius",
            external = marker.radius,
            supportingText = "0 to 1.5; share of face radius; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { update(marker.copy(radius = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/markers/$index/width",
            label = "Width",
            external = marker.width,
            supportingText = "0 to 0.5; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { update(marker.copy(width = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/markers/$index/opacity",
            label = "Opacity",
            external = marker.opacity,
            supportingText = "0 to 1; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { update(marker.copy(opacity = it)) },
        )
    }
}
