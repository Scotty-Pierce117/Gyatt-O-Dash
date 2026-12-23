package dev.gyattodash.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.AnalogEdits
import dev.gyattodash.decoder.GaugeEdits

/**
 * Geometry (Spec #194, ticket #201): dial shape, face extent, start/sweep and
 * counter-clockwise, centre offsets, margin, plus the face/label/title/readout
 * radii this section owns. Every control is a per-field override; blank or
 * Default removes it and Reset section clears all Geometry keys in one action.
 */
@Composable
internal fun GeometrySection(
    gaugeId: String,
    facts: GaugeEdits.Facts,
    message: String?,
    writesPaused: Boolean,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val analog = facts.analog
    val dial = analog.dial
    var localError by rememberSaveable(gaugeId) { mutableStateOf<String?>(null) }
    val enabled = !writesPaused

    CaptionWithInfo(
        text = "Dial shape, angles and centre.",
        title = "Geometry",
        detail = "Overrides the renderer preset. Blank fields and Default remove " +
            "overrides; Reset section clears dial geometry and its owned radii in " +
            "one undoable step.",
    )
    Spacer(Modifier.height(8.dp))

    AnalogChoiceField(
        label = "Dial shape",
        options = enumOptions(AnalogEdits.DIAL_SHAPES),
        selected = dial.shape,
        enabled = enabled,
        onSelect = { onEdit(AnalogEditorActions.dial(dial, dial.copy(shape = it))) },
    )

    AnalogNumberField(
        stateKey = "$gaugeId/geometry/face_deg",
        label = "Face degrees",
        external = dial.faceDeg,
        supportingText = "30–360°; partial face extent",
        enabled = enabled,
        onInvalid = { localError = it },
        onEdit = onEdit,
        request = { AnalogEditorActions.dial(dial, dial.copy(faceDeg = it)) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/geometry/start_deg",
        label = "Start angle",
        external = dial.startDeg,
        supportingText = "0 to less than 360°",
        enabled = enabled,
        onInvalid = { localError = it },
        onEdit = onEdit,
        request = { AnalogEditorActions.dial(dial, dial.copy(startDeg = it)) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/geometry/sweep_deg",
        label = "Sweep angle",
        external = dial.sweepDeg,
        supportingText = "30–360°",
        enabled = enabled,
        onInvalid = { localError = it },
        onEdit = onEdit,
        request = { AnalogEditorActions.dial(dial, dial.copy(sweepDeg = it)) },
    )
    AnalogToggleField(
        label = "Counter-clockwise",
        selected = dial.counterClockwise,
        enabled = enabled,
        onSelect = { onEdit(AnalogEditorActions.dial(dial, dial.copy(counterClockwise = it))) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/geometry/center_x",
        label = "Centre X",
        external = dial.centerX,
        supportingText = "−0.5 to 0.5 of short edge",
        allowNegative = true,
        enabled = enabled,
        onInvalid = { localError = it },
        onEdit = onEdit,
        request = { AnalogEditorActions.dial(dial, dial.copy(centerX = it)) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/geometry/center_y",
        label = "Centre Y",
        external = dial.centerY,
        supportingText = "−0.5 to 0.5 of short edge",
        allowNegative = true,
        enabled = enabled,
        onInvalid = { localError = it },
        onEdit = onEdit,
        request = { AnalogEditorActions.dial(dial, dial.copy(centerY = it)) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/geometry/margin",
        label = "Margin",
        external = dial.margin,
        supportingText = "0 to 0.5 of short edge",
        enabled = enabled,
        onInvalid = { localError = it },
        onEdit = onEdit,
        request = { AnalogEditorActions.dial(dial, dial.copy(margin = it)) },
    )

    CollapsibleSubGroup(
        title = "Radii",
        stateKey = analogGroupStateKey("Geometry", "Radii"),
        detail = "Per-ring radius tokens. Blank keeps the renderer's current formula; " +
            "values are fractions of the face radius. Track and tick radii live in Scale & ticks.",
    ) {
        AnalogNumberField(
            stateKey = "$gaugeId/geometry/face_radius",
            label = "Face radius",
            external = analog.face.radius,
            supportingText = "0 to 0.5",
            enabled = enabled,
            onInvalid = { localError = it },
            onEdit = onEdit,
            request = { AnalogEditorActions.face(analog.face, analog.face.copy(radius = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/geometry/labels_radius",
            label = "Label radius",
            external = analog.labels.radius,
            supportingText = "0 to 1.5; share of face radius",
            enabled = enabled,
            onInvalid = { localError = it },
            onEdit = onEdit,
            request = { AnalogEditorActions.labels(analog.labels, analog.labels.copy(radius = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/geometry/title_radius",
            label = "Title radius",
            external = analog.title.radius,
            supportingText = "0 to 1.5; share of face radius",
            enabled = enabled,
            onInvalid = { localError = it },
            onEdit = onEdit,
            request = { AnalogEditorActions.title(analog.title, analog.title.copy(radius = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/geometry/readout_radius",
            label = "Readout radius",
            external = analog.readout.radius,
            supportingText = "0 to 1.5; share of face radius",
            enabled = enabled,
            onInvalid = { localError = it },
            onEdit = onEdit,
            request = { AnalogEditorActions.readout(analog.readout, analog.readout.copy(radius = it)) },
        )
    }

    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    AnalogResetFooter(
        enabled = enabled,
        onReset = {
            localError = null
            onEdit(AnalogEditorActions.resetGeometry())
        },
    )
}

