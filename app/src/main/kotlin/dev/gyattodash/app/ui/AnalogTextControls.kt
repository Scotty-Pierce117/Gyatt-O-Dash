package dev.gyattodash.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import dev.gyattodash.decoder.AnalogEdits

/**
 * Shared FontRef controls (family, weight, italic, tracking ems) for the
 * Labels & text section's label, title and readout typography (ticket #202).
 * Each field is an optional override; blank or Default removes it.
 */
@Composable
internal fun AnalogFontControls(
    gaugeId: String,
    prefix: String,
    font: AnalogEdits.FontRef?,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
    request: (AnalogEdits.FontRef) -> AnalogEditRequest,
) {
    val current = font ?: AnalogEdits.FontRef()
    LabelWithInfo(
        label = "Font",
        detail = "Optional font override: family, CSS weight 100–900, italic and " +
            "tracking in ems. Blank or Default removes the field so the family default applies.",
    )
    Column {
        AnalogTextOverrideField(
            stateKey = "$gaugeId/$prefix/font/family",
            label = "Font family",
            external = font?.family,
            placeholder = "Family default",
            supportingText = "Blank uses the family default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { request(current.copy(family = it)) },
        )
        AnalogIntField(
            stateKey = "$gaugeId/$prefix/font/weight",
            label = "Font weight",
            external = font?.weight,
            supportingText = "100–900; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { request(current.copy(weight = it)) },
        )
        AnalogToggleField(
            label = "Italic",
            selected = font?.italic,
            enabled = enabled,
            onSelect = { onEdit(request(current.copy(italic = it))) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/$prefix/font/tracking",
            label = "Tracking (em)",
            external = font?.tracking,
            supportingText = "Letter spacing in ems; blank default",
            allowNegative = true,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { request(current.copy(tracking = it)) },
        )
    }
}

/** Label font and size overrides; the label ring radius stays in Geometry. */
@Composable
internal fun AnalogLabelTypographyControls(
    gaugeId: String,
    labels: AnalogEdits.Labels,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    CollapsibleSubGroup(
        title = "Label font & size",
        stateKey = analogGroupStateKey("LabelsAndText", "Label font & size"),
        detail = "Tick-label typography overrides. The label ring radius remains in " +
            "Geometry's Radii subgroup; blank removes an override.",
    ) {
        AnalogFontControls(
            gaugeId = gaugeId,
            prefix = "labels",
            font = labels.font,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.labels(labels, labels.copy(font = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/labels/size",
            label = "Label size",
            external = labels.size,
            supportingText = "0 to 2; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.labels(labels, labels.copy(size = it)) },
        )
    }
}

/** Circular-dial readout typography, plate and alignment. */
@Composable
internal fun AnalogReadoutControls(
    gaugeId: String,
    readout: AnalogEdits.Readout,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    CollapsibleSubGroup(
        title = "Dial readout",
        stateKey = analogGroupStateKey("LabelsAndText", "Dial readout"),
        detail = "Circular-dial readout typography, plate rounding and alignment. " +
            "Units stay the data.units suffix; blank or Default removes an override.",
    ) {
        AnalogFontControls(
            gaugeId = gaugeId,
            prefix = "readout",
            font = readout.font,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.readout(readout, readout.copy(font = it)) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/readout/size",
            label = "Readout size",
            external = readout.size,
            supportingText = "0 to 2; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.readout(readout, readout.copy(size = it)) },
        )
        AnalogToggleField(
            label = "Tabular figures",
            selected = readout.tabular,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.readout(readout, readout.copy(tabular = it))) },
        )
        AnalogToggleField(
            label = "Readout plate",
            selected = readout.plate,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.readout(readout, readout.copy(plate = it))) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/readout/plate_radius",
            label = "Plate radius",
            external = readout.plateRadius,
            supportingText = "0 to 0.5; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.readout(readout, readout.copy(plateRadius = it)) },
        )
        AnalogToggleField(
            label = "Units inline",
            selected = readout.unitInline,
            enabled = enabled,
            detail = "Draws the data.units suffix after the value instead of below it.",
            onSelect = { onEdit(AnalogEditorActions.readout(readout, readout.copy(unitInline = it))) },
        )
        AnalogChoiceField(
            label = "Readout alignment",
            options = enumOptions(AnalogEdits.TEXT_ALIGNS),
            selected = readout.align,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.readout(readout, readout.copy(align = it))) },
        )
    }
}

/** On-gauge title override, placement, casing, size and font. */
@Composable
internal fun AnalogTitleControls(
    gaugeId: String,
    title: AnalogEdits.Title,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    CollapsibleSubGroup(
        title = "Title",
        stateKey = analogGroupStateKey("LabelsAndText", "Title"),
        detail = "Optional on-gauge title override, placement, casing, size and font. " +
            "Blank text falls back to the gauge name; the gauge name still identifies the gauge.",
    ) {
        AnalogTextOverrideField(
            stateKey = "$gaugeId/title/text",
            label = "Title text",
            external = title.text,
            placeholder = "Gauge name",
            supportingText = "Blank uses the gauge name",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.title(title, title.copy(text = it)) },
        )
        AnalogChoiceField(
            label = "Title position",
            options = enumOptions(AnalogEdits.TITLE_POSITIONS),
            selected = title.position,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.title(title, title.copy(position = it))) },
        )
        AnalogChoiceField(
            label = "Title casing",
            options = enumOptions(AnalogEdits.TITLE_TRANSFORMS),
            selected = title.transform,
            enabled = enabled,
            onSelect = { onEdit(AnalogEditorActions.title(title, title.copy(transform = it))) },
        )
        AnalogNumberField(
            stateKey = "$gaugeId/title/size",
            label = "Title size",
            external = title.size,
            supportingText = "0 to 2; blank default",
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.title(title, title.copy(size = it)) },
        )
        AnalogFontControls(
            gaugeId = gaugeId,
            prefix = "title",
            font = title.font,
            enabled = enabled,
            onInvalid = onInvalid,
            onEdit = onEdit,
            request = { AnalogEditorActions.title(title, title.copy(font = it)) },
        )
    }
}

/** Embedded branding asset overlay: picker plus normalized placement/size. */
@Composable
internal fun AnalogBrandingControls(
    gaugeId: String,
    branding: AnalogEdits.Branding,
    enabled: Boolean,
    onInvalid: (String?) -> Unit,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    CollapsibleSubGroup(
        title = "Branding",
        stateKey = analogGroupStateKey("LabelsAndText", "Branding"),
        detail = "Optional embedded logo or mark on the static layer. The asset must " +
            "exist in this gauge; never reproduce OEM logos or wordmarks. Placement is a " +
            "normalized top-left and width fraction of the short edge; blank/Default clears overrides.",
    ) {
        AnalogImagePickerControl(
            gaugeId = gaugeId,
            stateKey = "branding",
            label = "Branding image",
            imageId = branding.image,
            detail = "PNG, JPEG, GIF, HEIC, WEBP or SVG. Stored in this gauge's own " +
                "assets; files warn above 256 KiB and are refused above 2 MiB. SVG safety rules apply.",
            enabled = enabled,
            onPick = { asset -> onEdit(AnalogEditorActions.brandingImage(asset, branding)) },
        )
        if (branding.image != null) {
            val base = AnalogEditorActions.brandingForEdit(branding)
            AnalogRequiredNumberField(
                stateKey = "$gaugeId/branding/x",
                label = "Branding X",
                external = base.x!!,
                supportingText = "0 to 1; fraction of short edge",
                enabled = enabled,
                onInvalid = onInvalid,
                onEdit = onEdit,
                request = { AnalogEditorActions.branding(branding, base.copy(x = it)) },
            )
            AnalogRequiredNumberField(
                stateKey = "$gaugeId/branding/y",
                label = "Branding Y",
                external = base.y!!,
                supportingText = "0 to 1; fraction of short edge",
                enabled = enabled,
                onInvalid = onInvalid,
                onEdit = onEdit,
                request = { AnalogEditorActions.branding(branding, base.copy(y = it)) },
            )
            AnalogRequiredNumberField(
                stateKey = "$gaugeId/branding/width",
                label = "Branding width",
                external = base.width!!,
                supportingText = "Greater than 0, up to 1; share of short edge",
                enabled = enabled,
                onInvalid = onInvalid,
                onEdit = onEdit,
                request = { AnalogEditorActions.branding(branding, base.copy(width = it)) },
            )
            AnalogNumberField(
                stateKey = "$gaugeId/branding/opacity",
                label = "Branding opacity",
                external = branding.opacity,
                supportingText = "0 to 1; blank default 1",
                enabled = enabled,
                onInvalid = onInvalid,
                onEdit = onEdit,
                request = { AnalogEditorActions.branding(branding, base.copy(opacity = it)) },
            )
        }
    }
}
