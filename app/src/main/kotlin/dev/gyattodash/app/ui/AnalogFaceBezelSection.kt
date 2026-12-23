package dev.gyattodash.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.AnalogEdits
import dev.gyattodash.decoder.Backgrounds
import dev.gyattodash.decoder.GaugeEdits
import kotlinx.coroutines.launch

/**
 * Face & bezel (Spec #194, ticket #201): face material/image/fit/align/inset
 * and inset-ring rows; bezel style/profile/finish/width/highlight and inner
 * trim ring; the palette tokens this section owns; effects and stale look in a
 * collapsible Effects & overlay subgroup.
 */
@Composable
internal fun FaceAndBezelSection(
    gaugeId: String,
    facts: GaugeEdits.Facts,
    message: String?,
    writesPaused: Boolean,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val analog = facts.analog
    val face = analog.face
    val bezel = analog.bezel
    var localError by rememberSaveable(gaugeId) { mutableStateOf<String?>(null) }
    val enabled = !writesPaused
    val onInvalid: (String?) -> Unit = { localError = it }
    val submit: (AnalogEditRequest) -> Unit = { request ->
        localError = null
        onEdit(request)
    }

    CaptionWithInfo(
        text = "Face, bezel, palette and effects.",
        title = "Face & bezel",
        detail = "Overrides the renderer preset. Blank fields and Default remove " +
            "overrides; Reset section clears face, bezel, effects, stale look and the " +
            "face/bezel palette tokens in one undoable step.",
    )
    Spacer(Modifier.height(8.dp))

    Text(
        "Face",
        style = MaterialTheme.typography.titleSmall,
    )
    FaceImageControl(gaugeId, face.image, enabled, submit)
    AnalogChoiceField(
        label = "Face material",
        options = enumOptions(AnalogEdits.FACE_MATERIALS),
        selected = face.material,
        enabled = enabled,
        onSelect = { submit(AnalogEditorActions.face(face, face.copy(material = it))) },
    )
    AnalogChoiceField(
        label = "Image fit",
        options = enumOptions(AnalogEdits.IMAGE_FITS),
        selected = face.imageFit,
        enabled = enabled,
        onSelect = { submit(AnalogEditorActions.face(face, face.copy(imageFit = it))) },
        detail = "How the face image fills the face. Default is contain.",
    )
    AnalogChoiceField(
        label = "Image alignment",
        options = enumOptions(AnalogEdits.FACE_IMAGE_ALIGNS),
        selected = face.imageAlign,
        enabled = enabled,
        onSelect = { submit(AnalogEditorActions.face(face, face.copy(imageAlign = it))) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/face/inset",
        label = "Face inset",
        external = face.inset,
        supportingText = "0 to 0.45",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
        request = { AnalogEditorActions.face(face, face.copy(inset = it)) },
    )
    InsetRingsControls(gaugeId, face, enabled, onInvalid, submit)

    Spacer(Modifier.height(4.dp))
    Text(
        "Bezel",
        style = MaterialTheme.typography.titleSmall,
    )
    AnalogChoiceField(
        label = "Bezel style",
        options = enumOptions(AnalogEdits.BEZEL_STYLES),
        selected = bezel.style,
        enabled = enabled,
        onSelect = { submit(AnalogEditorActions.bezel(bezel, bezel.copy(style = it))) },
    )
    AnalogChoiceField(
        label = "Bezel profile",
        options = enumOptions(AnalogEdits.BEZEL_PROFILES),
        selected = bezel.profile,
        enabled = enabled,
        onSelect = { submit(AnalogEditorActions.bezel(bezel, bezel.copy(profile = it))) },
    )
    AnalogChoiceField(
        label = "Bezel finish",
        options = enumOptions(AnalogEdits.BEZEL_FINISHES),
        selected = bezel.finish,
        enabled = enabled,
        onSelect = { submit(AnalogEditorActions.bezel(bezel, bezel.copy(finish = it))) },
    )
    AnalogNumberField(
        stateKey = "$gaugeId/bezel/width",
        label = "Bezel width",
        external = bezel.width,
        supportingText = "0 to 0.5; share of face radius",
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
        request = { AnalogEditorActions.bezel(bezel, bezel.copy(width = it)) },
    )
    AnalogToggleField(
        label = "Bezel highlight",
        selected = bezel.highlight,
        enabled = enabled,
        onSelect = { submit(AnalogEditorActions.bezel(bezel, bezel.copy(highlight = it))) },
    )
    InnerRingControls(gaugeId, bezel, enabled, onInvalid, submit)

    FacePaletteAndEffectsControls(
        gaugeId = gaugeId,
        analog = analog,
        enabled = enabled,
        onInvalid = onInvalid,
        onEdit = submit,
    )

    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    AnalogResetFooter(
        enabled = enabled,
        onReset = { submit(AnalogEditorActions.resetFaceAndBezel()) },
    )
}

@Composable
private fun FaceImageControl(
    gaugeId: String,
    imageId: String?,
    enabled: Boolean,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var notice by rememberSaveable(gaugeId) { mutableStateOf<String?>(null) }
    var error by rememberSaveable(gaugeId) { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            error = null
            when (val picked = preparePickedImage(context, uri)) {
                is PickedImage.Refused -> error = picked.message
                is PickedImage.Prepared -> {
                    notice = picked.image.warning
                    onEdit(AnalogEditorActions.faceImage(picked.image.toJson()))
                }
            }
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        LabelWithInfo(
            label = "Face image",
            detail = "PNG, JPEG, GIF, HEIC, WEBP or SVG. Photos are stored as PNG and " +
                "downscaled to ~2048 px. Files warn above 256 KiB and are refused above " +
                "2 MiB; SVG safety rules apply.",
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                imageId?.let { "Image set: $it" } ?: "No image",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            AnalogButton(
                label = if (imageId == null) "Choose…" else "Replace…",
                enabled = enabled,
                onClick = {
                    error = null
                    focusManager.clearFocus()
                    picker.launch(arrayOf("image/*", "image/svg+xml"))
                },
            )
            if (imageId != null) {
                AnalogButton(
                    label = "Remove",
                    enabled = enabled,
                    onClick = {
                        notice = null
                        error = null
                        onEdit(AnalogEditorActions.faceImage(null))
                    },
                )
            }
        }
        EditorMessage(
            text = notice,
            color = MaterialTheme.colorScheme.tertiary,
        )
        EditorMessage(text = error)
    }
}

@Composable
private fun InsetRingsControls(
    gaugeId: String,
    face: AnalogEdits.Face,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val rings = face.insetRings
    CollapsibleSubGroup(
        title = "Inset rings",
        stateKey = analogGroupStateKey("FaceAndBezel", "Inset rings"),
        detail = "Decorative rings drawn inside the face. Each ring has an inset " +
            "and width (share of the face), with optional colour and opacity.",
    ) {
        if (rings.isEmpty()) {
            Text(
                "No inset rings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        rings.forEachIndexed { index, ring ->
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Ring ${index + 1}",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    AnalogButton(
                        label = "Remove",
                        enabled = enabled,
                        onClick = {
                            onInvalid(null)
                            onEdit(AnalogEditorActions.removeInsetRing(index))
                        },
                    )
                }
                AnalogRequiredNumberField(
                    stateKey = "$gaugeId/face/ring/$index/inset",
                    label = "Inset",
                    external = ring.inset,
                    supportingText = "0 to 1; required",
                    enabled = enabled,
                    onInvalid = onInvalid,
                    onEdit = onEdit,
                    request = {
                        AnalogEditorActions.updateInsetRing(index, face, ring.copy(inset = it))
                    },
                )
                AnalogRequiredNumberField(
                    stateKey = "$gaugeId/face/ring/$index/width",
                    label = "Width",
                    external = ring.width,
                    supportingText = "0 to 0.5; required",
                    enabled = enabled,
                    onInvalid = onInvalid,
                    onEdit = onEdit,
                    request = {
                        AnalogEditorActions.updateInsetRing(index, face, ring.copy(width = it))
                    },
                )
                AnalogNumberField(
                    stateKey = "$gaugeId/face/ring/$index/opacity",
                    label = "Opacity",
                    external = ring.opacity,
                    supportingText = "0 to 1; blank default",
                    enabled = enabled,
                    onInvalid = onInvalid,
                    onEdit = onEdit,
                    request = {
                        AnalogEditorActions.updateInsetRing(index, face, ring.copy(opacity = it))
                    },
                )
                AnalogColourControl(
                    label = "Ring colour",
                    colour = ring.colour,
                    enabled = enabled,
                    dialogTitle = "Ring ${index + 1} colour",
                    validate = ::cssColourProblem,
                    onColour = {
                        onEdit(AnalogEditorActions.updateInsetRing(index, face, ring.copy(colour = it)))
                    },
                )
                HorizontalDivider()
            }
        }
        AnalogButton(
            label = "Add ring",
            filled = true,
            enabled = enabled && rings.size < AnalogEdits.MAX_INSET_RINGS,
            onClick = {
                onInvalid(null)
                onEdit(AnalogEditorActions.addInsetRing(AnalogEditorActions.DEFAULT_INSET_RING))
            },
        )
        if (rings.size >= AnalogEdits.MAX_INSET_RINGS) {
            Text(
                "Maximum ${AnalogEdits.MAX_INSET_RINGS} rings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun InnerRingControls(
    gaugeId: String,
    bezel: AnalogEdits.Bezel,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    val ring = bezel.innerRing
    if (ring == null) {
        AnalogButton(
            label = "Add inner trim ring",
            enabled = enabled,
            onClick = {
                onInvalid(null)
                onEdit(
                    AnalogEditorActions.bezel(
                        bezel,
                        bezel.copy(innerRing = AnalogEditorActions.DEFAULT_INNER_RING),
                    ),
                )
            },
        )
        return
    }
    CollapsibleSubGroup(
        title = "Inner trim ring",
        stateKey = analogGroupStateKey("FaceAndBezel", "Inner trim ring"),
        detail = "A thin ring inside the bezel. Width is required; colour and inset " +
            "fall back to the renderer defaults when blank.",
        initialExpanded = true,
    ) {
        AnalogRequiredNumberField(
            stateKey = "$gaugeId/bezel/inner_ring/width",
            label = "Inner ring width",
            external = ring.width,
            supportingText = "0 to 0.5; required",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = {
                AnalogEditorActions.bezel(bezel, bezel.copy(innerRing = ring.copy(width = it)))
            },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/bezel/inner_ring/inset",
            label = "Inner ring inset",
            external = ring.inset,
            supportingText = "0 to 1; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = {
                AnalogEditorActions.bezel(bezel, bezel.copy(innerRing = ring.copy(inset = it)))
            },
        )
        AnalogColourControl(
            label = "Inner ring colour",
            colour = ring.colour,
            enabled = enabled,
            dialogTitle = "Inner ring colour",
            validate = ::cssColourProblem,
            onColour = {
                onEdit(AnalogEditorActions.bezel(bezel, bezel.copy(innerRing = ring.copy(colour = it))))
            },
        )
        AnalogButton(
            label = "Remove inner ring",
            enabled = enabled,
            onClick = {
                onInvalid(null)
                onEdit(AnalogEditorActions.bezel(bezel, bezel.copy(innerRing = null)))
            },
        )
    }
}
