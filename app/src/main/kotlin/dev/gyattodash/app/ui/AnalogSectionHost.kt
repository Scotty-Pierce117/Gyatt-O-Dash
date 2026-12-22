package dev.gyattodash.app

import androidx.compose.runtime.Composable
import dev.gyattodash.decoder.GaugeEdits

/**
 * Renders the six curated circular analog editor sections (issues #201/#202)
 * from one branch, keeping GaugeEditorSurface's section switch small and the
 * per-section Compose entry points in their own files.
 */
@Composable
internal fun AnalogSectionHost(
    section: GaugeEditorSection,
    gaugeId: String,
    facts: GaugeEdits.Facts,
    message: String?,
    writesPaused: Boolean,
    onEdit: (AnalogEditRequest) -> Unit,
) {
    when (section) {
        GaugeEditorSection.Geometry -> GeometrySection(
            gaugeId = gaugeId,
            facts = facts,
            message = message,
            writesPaused = writesPaused,
            onEdit = onEdit,
        )
        GaugeEditorSection.FaceAndBezel -> FaceAndBezelSection(
            gaugeId = gaugeId,
            facts = facts,
            message = message,
            writesPaused = writesPaused,
            onEdit = onEdit,
        )
        GaugeEditorSection.ScaleAndTicks -> ScaleAndTicksSection(
            gaugeId = gaugeId,
            facts = facts,
            message = message,
            writesPaused = writesPaused,
            onEdit = onEdit,
        )
        GaugeEditorSection.LabelsAndText -> LabelsAndTextSection(
            gaugeId = gaugeId,
            facts = facts,
            message = message,
            writesPaused = writesPaused,
            onEdit = onEdit,
        )
        GaugeEditorSection.ZonesAndMarkers -> ZonesAndMarkersSection(
            gaugeId = gaugeId,
            facts = facts,
            message = message,
            writesPaused = writesPaused,
            onEdit = onEdit,
        )
        GaugeEditorSection.NeedleAndIndicator -> NeedleAndIndicatorSection(
            gaugeId = gaugeId,
            facts = facts,
            message = message,
            writesPaused = writesPaused,
            onEdit = onEdit,
        )
        else -> Unit
    }
}
