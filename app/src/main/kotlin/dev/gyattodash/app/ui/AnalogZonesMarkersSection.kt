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
 * Zones & markers (Spec #194, ticket #202): zone band geometry, normal band
 * and redline configuration, the normal palette token, the markers list and
 * peak/min telltales with their style tokens. State colours remain in State
 * colours; Reset section clears only this section's keys.
 */
@Composable
internal fun ZonesAndMarkersSection(
    gaugeId: String,
    facts: GaugeEdits.Facts,
    message: String?,
    writesPaused: Boolean,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val analog = facts.analog
    val zones = analog.zones
    var localError by rememberSaveable(gaugeId) { mutableStateOf<String?>(null) }
    val enabled = !writesPaused
    val onInvalid: (String?) -> Unit = { localError = it }
    val submit: (AnalogEditRequest) -> Unit = { request ->
        localError = null
        onEdit(request)
    }

    CaptionWithInfo(
        text = "Zone bands, markers and peak/min telltales.",
        title = "Zones & markers",
        detail = "Overrides the renderer preset. Blank fields and Default remove " +
            "overrides; Reset section clears zones, markers, telltales, the normal " +
            "palette token and the peak/min hold toggles in one undoable step.",
    )
    Spacer(Modifier.height(8.dp))

    Text("Zones", style = MaterialTheme.typography.titleSmall)
    AnalogNumberField(
        stateKey = "$gaugeId/zones/width",
        label = "Zone width",
        external = zones.width,
        supportingText = "0 to 0.5; share of face radius; blank default",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
        request = { AnalogEditorActions.zones(zones, zones.copy(width = it)) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/zones/inset",
        label = "Zone inset",
        external = zones.inset,
        supportingText = "0 to 1; blank default",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
        request = { AnalogEditorActions.zones(zones, zones.copy(inset = it)) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/zones/opacity",
        label = "Zone opacity",
        external = zones.opacity,
        supportingText = "0 to 1; blank default",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
        request = { AnalogEditorActions.zones(zones, zones.copy(opacity = it)) },
    )
    AnalogToggleField(
        label = "Rounded zone caps",
        selected = zones.roundedCaps,
        enabled = enabled,
        onSelect = { submit(AnalogEditorActions.zones(zones, zones.copy(roundedCaps = it))) },
    )
    AnalogToggleField(
        label = "Normal band",
        selected = zones.normal,
        enabled = enabled,
        detail = "Draws the normal state band automatically when thresholds exist; " +
            "uses palette normal (with the normal fallback).",
        onSelect = { submit(AnalogEditorActions.zones(zones, zones.copy(normal = it))) },
    )
    AnalogToggleField(
        label = "Redline band",
        selected = zones.redline,
        enabled = enabled,
        detail = "Redline configuration; unset keeps the renderer preset (on for tach).",
        onSelect = { submit(AnalogEditorActions.zones(zones, zones.copy(redline = it))) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/zones/redline_width",
        label = "Redline width",
        external = zones.redlineWidth,
        supportingText = "0 to 0.5; share of face radius; blank preset",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
        request = { AnalogEditorActions.zones(zones, zones.copy(redlineWidth = it)) },
    )

    CollapsibleSubGroup(
        title = "Zone palette",
        stateKey = analogGroupStateKey("ZonesAndMarkers", "Zone palette"),
        detail = "Normal-band colour. Blank resets the token to the renderer's " +
            "default; state colours stay in State colours.",
    ) {
        AnalogColourControl(
            label = paletteTokenLabel("normal"),
            colour = analog.palette["normal"],
            enabled = enabled,
            dialogTitle = "${paletteTokenLabel("normal")} colour",
            validate = { value -> AnalogEdits.paletteColourProblem("normal", value) },
            onColour = { submit(AnalogEditorActions.palette("normal", it)) },
            detail = "Colour of the opt-in normal band; defaults to the normal fallback.",
        )
    }

    MarkersControls(
        gaugeId = gaugeId,
        markers = analog.markers,
        inputs = analog.inputs,
        min = facts.min,
        max = facts.max,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
    )
    TelltalesControls(
        gaugeId = gaugeId,
        behavior = analog.behavior,
        telltales = analog.telltales,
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
            onEdit(AnalogEditorActions.resetZonesAndMarkers())
        },
    )
}
