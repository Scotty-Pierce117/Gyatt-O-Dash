package dev.gyattodash.app

import androidx.compose.foundation.layout.Spacer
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
 * Labels & text (Spec #194, ticket #202): tick labels, display numbers and
 * multiplier, units context, dial readout typography, title override and
 * branding. Labels, title and readout radii remain owned by Geometry's Radii
 * subgroup. Every control is a per-field override; Reset section clears the
 * section's optional style/data keys in one undoable step.
 */
@Composable
internal fun LabelsAndTextSection(
    gaugeId: String,
    facts: GaugeEdits.Facts,
    message: String?,
    writesPaused: Boolean,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val analog = facts.analog
    val labels = analog.labels
    var localError by rememberSaveable(gaugeId) { mutableStateOf<String?>(null) }
    val enabled = !writesPaused
    val onInvalid: (String?) -> Unit = { localError = it }

    CaptionWithInfo(
        text = "Tick labels, numbers, units, readout, title and branding.",
        title = "Labels & text",
        detail = "Overrides the renderer preset. Blank fields and Default remove " +
            "overrides; Reset section clears labels, title, readout, branding, the " +
            "label/value/plate palette tokens and data multiplier/digits in one undoable step.",
    )
    Spacer(Modifier.height(8.dp))

    Text("Labels", style = MaterialTheme.typography.titleSmall)
    AnalogIntField(
        stateKey = "$gaugeId/labels/every",
        label = "Label every Nth major tick",
        external = labels.every,
        supportingText = "1 or greater; blank default 1",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
        request = { AnalogEditorActions.labels(labels, labels.copy(every = it)) },
    )
    AnalogChoiceField(
        label = "Label orientation",
        options = enumOptions(AnalogEdits.LABEL_ORIENTATIONS),
        selected = labels.orientation,
        enabled = enabled,
        onSelect = { onEdit(AnalogEditorActions.labels(labels, labels.copy(orientation = it))) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/labels/rotation",
        label = "Label rotation offset",
        external = labels.rotation,
        supportingText = "-360 to 360; blank default 0",
        allowNegative = true,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
        request = { AnalogEditorActions.labels(labels, labels.copy(rotation = it)) },
    )
    AnalogColourControl(
        label = "Label colour",
        colour = labels.colour,
        enabled = enabled,
        dialogTitle = "Label colour",
        validate = ::cssColourProblem,
        onColour = { onEdit(AnalogEditorActions.labels(labels, labels.copy(colour = it))) },
        detail = "Defaults to the palette label token.",
    )
    AnalogIntField(
        stateKey = "$gaugeId/labels/digits",
        label = "Label decimals",
        external = labels.digits,
        supportingText = "0–6; blank uses step-derived digits",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
        request = { AnalogEditorActions.labels(labels, labels.copy(digits = it)) },
    )
    AnalogToggleField(
        label = "Zone colours on labels",
        selected = labels.zoneColours,
        enabled = enabled,
        detail = "Colours each label by the threshold state band it marks; normal keeps the label colour.",
        onSelect = { onEdit(AnalogEditorActions.labels(labels, labels.copy(zoneColours = it))) },
    )
    AnalogLabelTypographyControls(
        gaugeId = gaugeId,
        labels = labels,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
    )

    Spacer(Modifier.height(4.dp))
    Text("Numbers & units", style = MaterialTheme.typography.titleSmall)
    AnalogNumberField(
        stateKey = "$gaugeId/labels/multiplier",
        label = "Display multiplier",
        external = analog.behavior.multiplier,
        supportingText = "Display-only, non-zero; default 1",
        allowNegative = true,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
        request = { AnalogEditorActions.multiplier(it) },
    )
    AnalogIntField(
        stateKey = "$gaugeId/labels/readout_digits",
        label = "Readout decimals",
        external = facts.typography.digits,
        supportingText = "0–6; blank uses 0",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
        request = { AnalogEditorActions.dataDigits(it) },
    )
    val units = facts.units?.takeIf { it.isNotBlank() }
    CaptionWithInfo(
        text = units?.let { "Units suffix: $it" } ?: "No units suffix set",
        title = "Units",
        detail = "data.units is the display suffix only and is edited in Binding. " +
            "Unit conversion stays definition-owned; thresholds, zones and range stay in channel units.",
    )

    AnalogReadoutControls(
        gaugeId = gaugeId,
        readout = analog.readout,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
    )
    AnalogTitleControls(
        gaugeId = gaugeId,
        title = analog.title,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
    )
    AnalogBrandingControls(
        gaugeId = gaugeId,
        branding = analog.branding,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
    )

    CollapsibleSubGroup(
        title = "Palette",
        stateKey = analogGroupStateKey("LabelsAndText", "Palette"),
        detail = "Tick-label, readout value and readout plate colours. Blank resets a token to the " +
            "renderer default; state colours stay in State colours.",
    ) {
        AnalogEditorActions.LABELS_TEXT_PALETTE_TOKENS.forEach { token ->
            AnalogColourControl(
                label = paletteTokenLabel(token),
                colour = analog.palette[token],
                enabled = enabled,
                dialogTitle = "${paletteTokenLabel(token)} colour",
                validate = { value -> AnalogEdits.paletteColourProblem(token, value) },
                onColour = { onEdit(AnalogEditorActions.palette(token, it)) },
            )
        }
    }

    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    AnalogResetFooter(
        enabled = enabled,
        onReset = {
            localError = null
            onEdit(AnalogEditorActions.resetLabelsAndText())
        },
    )
}
