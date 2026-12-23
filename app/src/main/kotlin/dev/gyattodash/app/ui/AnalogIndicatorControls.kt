package dev.gyattodash.app

import androidx.compose.runtime.Composable
import dev.gyattodash.decoder.AnalogEdits

/**
 * The needle & indicator section's arc_fill, orbit and segments config
 * controls (ticket #202). Each sub-object is a partial override with Default
 * fallbacks; unset fields keep the renderer preset.
 */
@Composable
internal fun IndicatorArcFillControls(
    gaugeId: String,
    indicator: AnalogEdits.Indicator,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val fill = indicator.arcFill ?: AnalogEdits.ArcFill()
    val request: (AnalogEdits.ArcFill) -> AnalogEditRequest = { next ->
        AnalogEditorActions.indicator(indicator, indicator.copy(arcFill = next))
    }
    CollapsibleSubGroup(
        title = "Arc fill",
        detail = "Filled progress arc used when indicator type is arc_fill; blank " +
            "or Default removes an override so the preset default applies.",
        stateKey = analogGroupStateKey("NeedleAndIndicator", "Arc fill"),
        initialExpanded = indicator.type == "arc_fill",
        expandWhen = indicator.type == "arc_fill",
    ) {
        AnalogNumberField(
            stateKey = "$gaugeId/indicator/arc_fill/width",
            label = "Arc fill width",
            external = fill.width,
            supportingText = "0 to 0.5; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { request(fill.copy(width = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/indicator/arc_fill/inset",
            label = "Arc fill inset",
            external = fill.inset,
            supportingText = "0 to 1; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { request(fill.copy(inset = it)) },
        )
        AnalogChoiceField(
            label = "Arc fill caps",
            options = enumOptions(AnalogEdits.LINE_CAPS),
            selected = fill.caps,
            enabled = enabled,
            onSelect = { onEdit(request(fill.copy(caps = it))) },
        )
        AnalogColourControl(
            label = "Arc fill colour",
            colour = fill.colour,
            enabled = enabled,
            dialogTitle = "Arc fill colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(request(fill.copy(colour = it))) },
        )
    }
}

@Composable
internal fun IndicatorOrbitControls(
    gaugeId: String,
    indicator: AnalogEdits.Indicator,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val orbit = indicator.orbit ?: AnalogEdits.Orbit()
    val request: (AnalogEdits.Orbit) -> AnalogEditRequest = { next ->
        AnalogEditorActions.indicator(indicator, indicator.copy(orbit = next))
    }
    CollapsibleSubGroup(
        title = "Orbit",
        detail = "Marker orbiting the scale when indicator type is orbit; blank or " +
            "Default removes an override so the preset default applies.",
        stateKey = analogGroupStateKey("NeedleAndIndicator", "Orbit"),
        initialExpanded = indicator.type == "orbit",
        expandWhen = indicator.type == "orbit",
    ) {
        AnalogNumberField(
            stateKey = "$gaugeId/indicator/orbit/radius",
            label = "Orbit radius",
            external = orbit.radius,
            supportingText = "0 to 1.5; share of face radius; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { request(orbit.copy(radius = it)) },
        )
        AnalogChoiceField(
            label = "Orbit shape",
            options = enumOptions(AnalogEdits.ORBIT_SHAPES),
            selected = orbit.shape,
            enabled = enabled,
            onSelect = { onEdit(request(orbit.copy(shape = it))) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/indicator/orbit/size",
            label = "Orbit size",
            external = orbit.size,
            supportingText = "0 to 0.5; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { request(orbit.copy(size = it)) },
        )
        AnalogColourControl(
            label = "Orbit colour",
            colour = orbit.colour,
            enabled = enabled,
            dialogTitle = "Orbit colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(request(orbit.copy(colour = it))) },
        )
    }
}

@Composable
internal fun IndicatorSegmentsControls(
    gaugeId: String,
    indicator: AnalogEdits.Indicator,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val segments = indicator.segments ?: AnalogEdits.Segments()
    val request: (AnalogEdits.Segments) -> AnalogEditRequest = { next ->
        AnalogEditorActions.indicator(indicator, indicator.copy(segments = next))
    }
    CollapsibleSubGroup(
        title = "Segments",
        detail = "Discrete lit/unlit segments when indicator type is segments; blank " +
            "or Default removes an override so the preset default applies.",
        stateKey = analogGroupStateKey("NeedleAndIndicator", "Segments"),
        initialExpanded = indicator.type == "segments",
        expandWhen = indicator.type == "segments",
    ) {
        AnalogIntField(
            stateKey = "$gaugeId/indicator/segments/count",
            label = "Segment count",
            external = segments.count,
            supportingText = "1–${AnalogEdits.MAX_SEGMENTS}; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { request(segments.copy(count = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/indicator/segments/gap",
            label = "Segment gap",
            external = segments.gap,
            supportingText = "0 to 1; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { request(segments.copy(gap = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/indicator/segments/start_deg",
            label = "Start angle",
            external = segments.startDeg,
            supportingText = "0 to 360°; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { request(segments.copy(startDeg = it)) },
        )
        AnalogToggleField(
            label = "Symmetric segments",
            selected = segments.symmetric,
            enabled = enabled,
            onSelect = { onEdit(request(segments.copy(symmetric = it))) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/indicator/segments/width",
            label = "Segment width",
            external = segments.width,
            supportingText = "0 to 0.5; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { request(segments.copy(width = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/indicator/segments/radius",
            label = "Segment ring radius",
            external = segments.radius,
            supportingText = "0 to 1.5; share of face radius; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { request(segments.copy(radius = it)) },
        )
        AnalogColourControl(
            label = "Lit segment colour",
            colour = segments.litColour,
            enabled = enabled,
            dialogTitle = "Lit segment colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(request(segments.copy(litColour = it))) },
        )
        AnalogColourControl(
            label = "Unlit segment colour",
            colour = segments.unlitColour,
            enabled = enabled,
            dialogTitle = "Unlit segment colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(request(segments.copy(unlitColour = it))) },
        )
    }
}
