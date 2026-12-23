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
 * Needle & indicator (Spec #194, ticket #202): needle shape/length/width/
 * taper/image/glow/shadow, tail counterweight, hub radius/finish, needle/hub/
 * glow palette tokens and the indicator type with arc_fill/orbit/segments
 * configs. Every control is an override with Default/no-override or blank
 * removal; Reset section clears needle, indicator and its palette tokens in
 * one undoable step.
 */
@Composable
internal fun NeedleAndIndicatorSection(
    gaugeId: String,
    facts: GaugeEdits.Facts,
    message: String?,
    writesPaused: Boolean,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val analog = facts.analog
    val needle = analog.needle
    val indicator = analog.indicator
    var localError by rememberSaveable(gaugeId) { mutableStateOf<String?>(null) }
    val enabled = !writesPaused
    val onInvalid: (String?) -> Unit = { localError = it }

    CaptionWithInfo(
        text = "Needle, hub, palette colours and indicator mechanism.",
        title = "Needle & indicator",
        detail = "Overrides the renderer preset. Blank fields and Default remove " +
            "overrides; Reset section clears needle, indicator and the needle/hub/glow " +
            "palette tokens in one undoable step.",
    )
    Spacer(Modifier.height(8.dp))

    Text("Needle", style = MaterialTheme.typography.titleSmall)
    AnalogChoiceField(
        label = "Needle shape",
        options = enumOptions(AnalogEdits.NEEDLE_SHAPES),
        selected = needle.shape,
        enabled = enabled,
        onSelect = { onEdit(AnalogEditorActions.needle(needle, needle.copy(shape = it))) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/needle/length",
        label = "Needle length",
        external = needle.length,
        supportingText = "0.05 to 1.4; share of face radius; blank default",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
        request = { AnalogEditorActions.needle(needle, needle.copy(length = it)) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/needle/width",
        label = "Needle width",
        external = needle.width,
        supportingText = "0.002 to 0.3; share of face radius; blank default",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
        request = { AnalogEditorActions.needle(needle, needle.copy(width = it)) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/needle/taper",
        label = "Needle taper",
        external = needle.taper,
        supportingText = "0 to 1; blank default",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
        request = { AnalogEditorActions.needle(needle, needle.copy(taper = it)) },
    )
    AnalogImagePickerControl(
        gaugeId = gaugeId,
        stateKey = "needle",
        label = "Needle image",
        imageId = needle.image,
        detail = "Used when needle shape is Image. PNG, JPEG, GIF, HEIC, WEBP or SVG; " +
            "stored in this gauge's assets with the same budgets and SVG safety rules as face images.",
        enabled = enabled,
        onPick = { asset -> onEdit(AnalogEditorActions.needleImage(asset)) },
    )
    AnalogToggleField(
        label = "Needle shadow",
        selected = needle.shadow,
        enabled = enabled,
        detail = "Drawn under the needle; usable together with glow.",
        onSelect = { onEdit(AnalogEditorActions.needle(needle, needle.copy(shadow = it))) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/needle/glow",
        label = "Needle glow",
        external = needle.glow,
        supportingText = "0 to 1; blank default",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
        request = { AnalogEditorActions.needle(needle, needle.copy(glow = it)) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/needle/hub_radius",
        label = "Hub radius",
        external = needle.hubRadius,
        supportingText = "0 to 0.3; share of face radius; blank default",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
        request = { AnalogEditorActions.needle(needle, needle.copy(hubRadius = it)) },
    )
    AnalogChoiceField(
        label = "Hub finish",
        options = enumOptions(AnalogEdits.HUB_FINISHES),
        selected = needle.hubFinish,
        enabled = enabled,
        onSelect = { onEdit(AnalogEditorActions.needle(needle, needle.copy(hubFinish = it))) },
    )

    CollapsibleSubGroup(
        title = "Tail",
        stateKey = analogGroupStateKey("NeedleAndIndicator", "Tail"),
        detail = "Counterweight behind the pivot. Length is required when a tail is " +
            "present (0 to 1.4); width and taper are optional. Removing clears the tail.",
    ) {
        val tail = needle.tail
        if (tail == null) {
            AnalogButton(
                label = "Add tail",
                enabled = enabled,
                onClick = {
                    onInvalid(null)
                    onEdit(
                        AnalogEditorActions.needle(
                            needle,
                            needle.copy(tail = AnalogEditorActions.DEFAULT_NEEDLE_TAIL),
                        ),
                    )
                },
            )
        } else {
            AnalogRequiredNumberField(
                stateKey = "$gaugeId/needle/tail/length",
                label = "Tail length",
                external = tail.length,
                supportingText = "0 to 1.4; share of face radius",
                enabled = enabled,
                onInvalid = onInvalid,
                onEdit = onEdit,
                request = {
                    AnalogEditorActions.needle(needle, needle.copy(tail = tail.copy(length = it)))
                },
            )
            AnalogNumberField(
                stateKey = "$gaugeId/needle/tail/width",
                label = "Tail width",
                external = tail.width,
                supportingText = "0.002 to 0.3; blank default",
                enabled = enabled,
                onInvalid = onInvalid,
                onEdit = onEdit,
                request = {
                    AnalogEditorActions.needle(needle, needle.copy(tail = tail.copy(width = it)))
                },
            )
            AnalogNumberField(
                stateKey = "$gaugeId/needle/tail/taper",
                label = "Tail taper",
                external = tail.taper,
                supportingText = "0 to 1; blank default",
                enabled = enabled,
                onInvalid = onInvalid,
                onEdit = onEdit,
                request = {
                    AnalogEditorActions.needle(needle, needle.copy(tail = tail.copy(taper = it)))
                },
            )
            AnalogButton(
                label = "Remove tail",
                enabled = enabled,
                onClick = {
                    onInvalid(null)
                    onEdit(AnalogEditorActions.needle(needle, needle.copy(tail = null)))
                },
            )
        }
    }

    CollapsibleSubGroup(
        title = "Palette",
        stateKey = analogGroupStateKey("NeedleAndIndicator", "Palette"),
        detail = "Needle, hub and glow colours. Blank resets a token to the " +
            "renderer's derived default.",
    ) {
        AnalogEditorActions.NEEDLE_INDICATOR_PALETTE_TOKENS.forEach { token ->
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

    Spacer(Modifier.height(4.dp))
    Text("Indicator", style = MaterialTheme.typography.titleSmall)
    AnalogChoiceField(
        label = "Indicator type",
        options = enumOptions(AnalogEdits.INDICATOR_TYPES),
        selected = indicator.type,
        enabled = enabled,
        detail = "Unset keeps each renderer's preset; any type can override any of " +
            "the five curated circular dials.",
        onSelect = { onEdit(AnalogEditorActions.indicator(indicator, indicator.copy(type = it))) },
    )
    IndicatorArcFillControls(
        gaugeId = gaugeId,
        indicator = indicator,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
    )
    IndicatorOrbitControls(
        gaugeId = gaugeId,
        indicator = indicator,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
    )
    IndicatorSegmentsControls(
        gaugeId = gaugeId,
        indicator = indicator,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = onEdit,
    )

    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    AnalogResetFooter(
        enabled = enabled,
        onReset = {
            localError = null
            onEdit(AnalogEditorActions.resetNeedleAndIndicator())
        },
    )
}
