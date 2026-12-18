package dev.gyattodash.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.EcuFamily
import dev.gyattodash.decoder.ImportReviewResult

/** A picked `.ini` held while the confirm sheet is open. */
internal data class PendingIni(
    val fileName: String,
    val text: String,
    val result: ImportReviewResult,
    val expectedSignature: String?,
)

internal val IMPORT_FAMILIES = listOf(
    EcuFamily.RUSEFI,
    EcuFamily.FOME,
    EcuFamily.SPEEDUINO,
    EcuFamily.MS2,
    EcuFamily.MS3,
)

/**
 * The import confirm sheet (Ticket B item 6): shows the parsed signature,
 * channel count, family auto-detection with an override, duplicate revisions
 * and connected-ECU signature validation before anything is written.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ImportConfirmSheet(
    pending: PendingIni,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onImport: (EcuFamily, Int) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    AppBottomSheet(
        onDismissRequest = {
            if (!busy) onDismiss()
        },
        sheetState = sheetState,
        closeEnabled = !busy,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
        ) {
            Text("Import definition", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                pending.fileName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))

            when (val result = pending.result) {
                is ImportReviewResult.Refused -> {
                    ErrorSurface(result.message)
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
                is ImportReviewResult.Ok -> {
                    var selectedFamily by remember(pending) {
                        mutableStateOf(result.review.detectedFamily)
                    }
                    val review = result.review
                    Text(
                        review.signature,
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = FontFamily.Monospace,
                    )
                    Spacer(Modifier.height(8.dp))
                    InfoLine("Channels", "${review.channelCount} channels")
                    InfoLine("Block size", "${review.blockSize} bytes")
                    InfoLine(
                        "Detected family",
                        review.detectedFamily?.label ?: "Not detected — choose one",
                    )
                    Spacer(Modifier.height(10.dp))

                    Text(
                        if (review.needsFamilyOverride) "Choose family (override)" else "Family (override)",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (family in IMPORT_FAMILIES) {
                            FilterChip(
                                selected = selectedFamily == family,
                                onClick = { selectedFamily = family },
                                label = { Text(family.label) },
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    if (review.duplicateSignature) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Installed at revision(s) " +
                                        "${review.existingRevisions.joinToString(", ")}; importing " +
                                        "adds revision ${review.suggestedRevision} alongside.",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                InfoHint(
                                    title = "Duplicate signature",
                                    detail = "The existing definition and dashboards linked to " +
                                        "it are left untouched.",
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    } else {
                        InfoLine("Revision", "${review.suggestedRevision}")
                    }

                    if (review.expectedSignature != null) {
                        Text(
                            "Connected ECU signature: ${review.expectedSignature}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    if (review.signatureMismatch) {
                        ErrorSurface(
                            "This .ini reports \"${review.signature}\", which does not match the " +
                                "connected ECU's signature \"${review.expectedSignature}\". Choose the " +
                                "matching .ini file.",
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    if (error != null) {
                        ErrorSurface(error)
                        Spacer(Modifier.height(8.dp))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
                        Button(
                            onClick = { selectedFamily?.let { onImport(it, review.suggestedRevision) } },
                            enabled = !busy && review.canImport && selectedFamily != null,
                            shape = RoundedCornerShape(20.dp),
                        ) {
                            Text(if (busy) "Importing…" else "Import")
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun InfoLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            label,
            modifier = Modifier.padding(end = 12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun ErrorSurface(message: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Text(
            message,
            modifier = Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
