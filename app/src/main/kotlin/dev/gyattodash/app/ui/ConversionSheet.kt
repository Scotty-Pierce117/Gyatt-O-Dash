package dev.gyattodash.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.ChannelManifest
import dev.gyattodash.decoder.DefinitionConversion
import dev.gyattodash.decoder.EcuDefinition
import kotlinx.serialization.json.JsonObject

/**
 * State the conversion wizard needs: the loaded plan plus the exact live
 * dashboard/gauge/source-manifest snapshot it was built from, or loading/error.
 */
internal data class ConversionSheetState(
    val entryName: String,
    val target: EcuDefinition,
    val suggestedName: String = "",
    val plan: DefinitionConversion.ConversionPlan? = null,
    /** Live dashboard document read with [plan]. */
    val dash: JsonObject? = null,
    /** Live gauge documents read with [plan], in document order. */
    val gauges: List<JsonObject> = emptyList(),
    /** Stored source manifest snapshot [plan] was matched against. */
    val sourceManifest: ChannelManifest? = null,
    val loading: Boolean = true,
)

/** What the converted-entry summary dialog lists after Apply. */
internal data class ConversionSummaryNotice(
    val entryName: String,
    val summary: DefinitionConversion.ConversionSummary,
)

/**
 * The summary dialog shown after Apply opens the converted entry. It is the
 * post-apply counterpart to the wizard: mapped, left unmapped, delete-binding
 * and deleted-gauge outcomes, with an empty state only when all four are empty.
 */
@Composable
internal fun ConversionSummaryDialog(
    entryName: String,
    summary: DefinitionConversion.ConversionSummary,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Converted \"$entryName\"") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (summary.mapped.isNotEmpty()) {
                    SummarySectionTitle("Mapped (${summary.mapped.size})")
                    for (item in summary.mapped) {
                        SummaryLine("${item.source} → ${item.target}")
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (summary.leftUnmapped.isNotEmpty()) {
                    SummarySectionTitle("Left unmapped (${summary.leftUnmapped.size})")
                    for (name in summary.leftUnmapped) {
                        SummaryLine("$name — kept as written, renders unbound")
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (summary.dropped.isNotEmpty()) {
                    SummarySectionTitle("Delete binding (${summary.dropped.size})")
                    for (name in summary.dropped) {
                        SummaryLine("$name — binding removed")
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (summary.deletedGauges.isNotEmpty()) {
                    SummarySectionTitle("Deleted gauges (${summary.deletedGauges.size})")
                    for (name in summary.deletedGauges) {
                        SummaryLine("$name — gauge removed")
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (summary.mapped.isEmpty() && summary.isClean()) {
                    Text(
                        "Nothing needed mapping; the dashboard was copied against the active definition.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

@Composable
private fun SummarySectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun SummaryLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier.padding(vertical = 1.dp),
    )
}
