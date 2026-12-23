package dev.gyattodash.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.gyattodash.decoder.AnalogEdits

/**
 * Face & bezel's palette tokens plus the collapsible Effects & overlay group
 * (effects and stale look). Split from the main section file so each Compose
 * function stays small.
 */
@Composable
internal fun FacePaletteAndEffectsControls(
    gaugeId: String,
    analog: AnalogEdits.AnalogFacts,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    CollapsibleSubGroup(
        title = "Palette",
        stateKey = analogGroupStateKey("FaceAndBezel", "Palette"),
        detail = "Face, bezel and accent colours. Blank resets a token to the " +
            "renderer's derived default; state colours stay in State colours.",
    ) {
        AnalogEditorActions.FACE_BEZEL_PALETTE_TOKENS.forEach { token ->
            val current = analog.palette[token]
            AnalogColourControl(
                label = paletteTokenLabel(token),
                colour = current,
                enabled = enabled,
                dialogTitle = "${paletteTokenLabel(token)} colour",
                validate = { value -> AnalogEdits.paletteColourProblem(token, value) },
                onColour = { onEdit(AnalogEditorActions.palette(token, it)) },
            )
        }
    }

    CollapsibleSubGroup(
        title = "Effects & overlay",
        stateKey = analogGroupStateKey("FaceAndBezel", "Effects & overlay"),
        detail = "Whole-gauge effects and the stale-data look. Unset effects stay " +
            "neutral so the renderer output is unchanged; stale opacity is 0.15–1 " +
            "(default 0.4), label defaults to STALE.",
    ) {
        val effects = analog.effects
        AnalogNumberField(
            stateKey = "$gaugeId/effects/outer_shadow",
            label = "Outer shadow",
            external = effects.outerShadow,
            supportingText = "0 to 1",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = {
                AnalogEditorActions.effects(effects, effects.copy(outerShadow = it))
            },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/effects/inner_shadow",
            label = "Inner shadow",
            external = effects.innerShadow,
            supportingText = "0 to 1",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = {
                AnalogEditorActions.effects(effects, effects.copy(innerShadow = it))
            },
        )
        AnalogToggleField(
            label = "Reflection",
            selected = effects.reflection,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.effects(effects, effects.copy(reflection = it))) },
        )
        AnalogToggleField(
            label = "Vignette",
            selected = effects.vignette,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.effects(effects, effects.copy(vignette = it))) },
        )
        AnalogToggleField(
            label = "Text shadow",
            selected = effects.textShadow,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.effects(effects, effects.copy(textShadow = it))) },
        )
        AnalogToggleField(
            label = "Text outline",
            selected = effects.textOutline,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.effects(effects, effects.copy(textOutline = it))) },
        )

        Text(
            "Stale look",
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.titleSmall,
        )
        val stale = analog.stale
        AnalogNumberField(
            stateKey = "$gaugeId/stale/opacity",
            label = "Stale opacity",
            external = stale.opacity,
            supportingText = "0.15 to 1; default 0.4",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = {
                AnalogEditorActions.stale(stale, stale.copy(opacity = it))
            },
        )
        AnalogToggleField(
            label = "Stale label",
            selected = stale.showLabel,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.stale(stale, stale.copy(showLabel = it))) },
        )
        AnalogTextOverrideField(
            stateKey = "$gaugeId/stale/label",
            label = "Stale label text",
            external = stale.label,
            placeholder = "STALE",
            supportingText = "Blank uses STALE",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.stale(stale, stale.copy(label = it)) },
        )
        AnalogColourControl(
            label = "Stale label colour",
            colour = stale.colour,
            enabled = enabled,
            dialogTitle = "Stale label colour",
            validate = ::cssColourProblem,
            onColour = { onEdit(AnalogEditorActions.stale(stale, stale.copy(colour = it))) },
        )
    }
}
