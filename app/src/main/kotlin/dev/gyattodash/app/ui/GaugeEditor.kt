package dev.gyattodash.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.GaugeEdits
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** The authored facts the editor needs, read once from the bundle's gauges. */
internal data class GaugeInfo(
    val id: String,
    val name: String,
    val channel: String?,
    val units: String?,
    val motionPreset: String?,
)

private val gaugeJson = Json { ignoreUnknownKeys = true }

internal fun Bundle.gaugeInfo(): Map<String, GaugeInfo> = gaugesJson.mapNotNull { text ->
    val root = runCatching { gaugeJson.parseToJsonElement(text).jsonObject }.getOrNull()
        ?: return@mapNotNull null
    val id = root.string("id") ?: return@mapNotNull null
    val data = root["data"] as? JsonObject
    GaugeInfo(
        id = id,
        name = root.string("name") ?: id,
        channel = data?.string("channel"),
        units = data?.string("units"),
        motionPreset = (root["motion"] as? JsonObject)?.string("preset"),
    )
}.associateBy { it.id }

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

/** The six presets gauge-core ships, with the specs written out for the editor. */
internal data class MotionPresetChoice(
    val id: String,
    val label: String,
    val detail: String,
)

internal val MOTION_PRESETS = listOf(
    MotionPresetChoice("instant", "Instant", "snaps to each sample"),
    MotionPresetChoice("responsive", "Responsive", "EMA τ45 ms"),
    MotionPresetChoice("smooth", "Smooth", "EMA τ160 ms"),
    MotionPresetChoice("analog", "Analog", "spring 300 / 0.9 / fall 0.7"),
    MotionPresetChoice("heavy", "Heavy", "spring 90 / 1.0 / fall 0.8"),
    MotionPresetChoice("racing", "Racing", "spring 900 / 0.55 / fall 0.5"),
)

/**
 * The gauge editor (issues #37, #45, #60): one sheet for the facts an
 * instance's gauge is authored by.
 *
 * It replaces the tap-tap properties sheet that used to answer the second tap:
 * holding a gauge's **body** in edit mode opens it, the platform long-press's
 * own confirmation (a `LONG_PRESS` haptic) marking the open. A tap still only
 * selects, and a hold on a **corner handle** still cycles the resize aspect
 * mode — the two long-presses are distinct hit targets, so neither steals the
 * other's press.
 *
 * Stage 1 carries **Binding** (the channel picker, the display range and the
 * units) and **Motion** (the six presets). The thresholds, the group section
 * and the readout family's typography arrive in the next stages of #60, so
 * their sections are marked as placeholders rather than shipped as controls
 * that do nothing.
 *
 * Every write goes through the store's atomic document path: the channel is the
 * instance's `channel_override` in the dash document, while the range and units
 * are the gauge document's `data.range`/`data.units` — both binding facts, so
 * the host rebuilds the gauge they change.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun GaugeEditorSheet(
    gauge: GaugeInfo,
    binding: String?,
    preset: String?,
    /** The gauge document's live range and units; null when it has no document. */
    facts: GaugeEdits.Facts?,
    /** False on a from-scratch dashboard: it has no Baseline to reset to. */
    canReset: Boolean,
    /** A refused write, in the store's words. */
    message: String?,
    onDismiss: () -> Unit,
    onPickChannel: () -> Unit,
    onPreset: (String) -> Unit,
    onApply: (min: Double, max: Double, units: String?) -> Unit,
    onReset: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // The drafts are seeded from the document and re-seeded whenever it moves:
    // a refused write leaves `facts` where it was, so the field the user typed
    // keeps their value while the message below explains why it did not land.
    var minText by remember(facts) { mutableStateOf(numberText(facts?.min)) }
    var maxText by remember(facts) { mutableStateOf(numberText(facts?.max)) }
    var unitsText by remember(facts) { mutableStateOf(facts?.units.orEmpty()) }
    var localError by remember(facts) { mutableStateOf<String?>(null) }

    fun apply() {
        val min = minText.trim().toDoubleOrNull()
        val max = maxText.trim().toDoubleOrNull()
        if (min == null || max == null) {
            localError = "A range needs both a minimum and a maximum."
            return
        }
        localError = null
        onApply(min, max, unitsText.trim().ifBlank { null })
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(gauge.name, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                if (canReset) {
                    "Saves into the dashboard's documents; the Baseline stays untouched."
                } else {
                    "Saves into the dashboard's documents."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(16.dp))
            Text("Binding", style = MaterialTheme.typography.titleMedium)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onPickChannel)
                    .padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Channel",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        binding ?: "Unbound",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                Text("Choose", color = MaterialTheme.colorScheme.primary)
            }

            Spacer(Modifier.height(4.dp))
            Text(
                "Display range",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "The scale every placement of this gauge is drawn against.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            if (facts == null) {
                // A gauge whose document is missing or torn: the store would
                // refuse the write anyway, so the sheet says it once, here.
                Text(
                    "This gauge has no document in this dashboard, so its range " +
                        "and units cannot be edited. Re-import the dash to repair it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = minText,
                        onValueChange = {
                            minText = it
                            localError = null
                        },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        isError = localError != null,
                        label = { Text("Min") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    Spacer(Modifier.width(12.dp))
                    OutlinedTextField(
                        value = maxText,
                        onValueChange = {
                            maxText = it
                            localError = null
                        },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        isError = localError != null,
                        label = { Text("Max") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                }

                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = unitsText,
                    onValueChange = { unitsText = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Units") },
                    placeholder = { Text("e.g. rpm") },
                    supportingText = { Text("Blank leaves the face without a suffix.") },
                )

                val shown = localError ?: message
                shown?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Button(onClick = { apply() }) { Text("Apply range and units") }
                }
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            Text("Gauge response", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MOTION_PRESETS.forEach { choice ->
                    FilterChip(
                        selected = choice.id == preset,
                        onClick = { onPreset(choice.id) },
                        label = { Text(choice.label) },
                    )
                }
            }
            val detail = MOTION_PRESETS.firstOrNull { it.id == preset }?.detail
            if (detail != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(20.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            Placeholder("Thresholds and group", "Not editable yet.")
            Spacer(Modifier.height(16.dp))
            Placeholder("Typography", "Not editable yet.")

            Spacer(Modifier.height(20.dp))
            if (canReset) {
                TextButton(onClick = onReset) { Text("Reset this placement to the Baseline") }
            }
        }
    }
}

/** A section whose controls arrive with a later stage of the editor. */
@Composable
private fun Placeholder(title: String, note: String) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(4.dp))
    Text(
        note,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A stored number as the field shows it: 0.0 reads as "0", not "0.0". */
private fun numberText(value: Double?): String = when {
    value == null -> ""
    value == value.toLong().toDouble() -> value.toLong().toString()
    else -> value.toString()
}
