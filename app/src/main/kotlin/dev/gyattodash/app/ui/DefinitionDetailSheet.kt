package dev.gyattodash.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.CatalogueDownloadState
import dev.gyattodash.decoder.DefinitionProvenance
import dev.gyattodash.decoder.DefinitionUpdate
import dev.gyattodash.decoder.EcuDefinition

/** The detail sheet for one stored definition (Ticket B item 2). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DefinitionDetailSheet(
    definition: EcuDefinition,
    active: Boolean,
    update: DefinitionUpdate?,
    updateState: CatalogueDownloadState?,
    linkedDashboards: List<LibraryEntry>,
    onDismiss: () -> Unit,
    onSetActive: () -> Unit,
    onHide: () -> Unit,
    onDelete: () -> Unit,
    onUpdate: (DefinitionUpdate) -> Unit,
    onCancelUpdate: () -> Unit,
    /** Edits a Derived definition's name (Spec #98 Ticket D: editable in the sheet). */
    onRename: (String) -> Unit = {},
) {
    var confirmDelete by remember(definition.id) { mutableStateOf(false) }
    var renaming by remember(definition.id) { mutableStateOf(false) }
    var nameDraft by remember(definition.id) { mutableStateOf(definition.name) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    AppBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                "Definition details",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                definition.signature,
                style = MaterialTheme.typography.titleLarge,
                fontFamily = FontFamily.Monospace,
            )
            Spacer(Modifier.height(12.dp))

            DetailField("Name", definition.name)
            DetailField("Family", definition.family.label)
            DetailField("Channels", "${definition.channelCount} channels")
            DetailField("Revision", "${definition.revision}")
            DetailField("Provenance", definition.provenance.label)
            DetailField("Source", definitionSource(definition))
            DetailField("Licence", definition.licence ?: "Not recorded")
            if (definition.provenance == DefinitionProvenance.BUNDLED &&
                definition.family == dev.gyattodash.decoder.EcuFamily.SPEEDUINO
            ) {
                Text(
                    "Bundled Speeduino definition (GPL-2.0, speeduino/speeduino). " +
                        "See NOTICE.md for attribution.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
            }
            if (definition.addedAt.isNotBlank()) {
                DetailField("Added", definition.addedAt)
            }

            if (update != null) {
                Spacer(Modifier.height(10.dp))
                UpdateActionCard(update, updateState, onUpdate, onCancelUpdate)
            }

            Spacer(Modifier.height(16.dp))
            if (active) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Active definition", style = MaterialTheme.typography.labelLarge)
                    }
                }
            } else {
                Button(
                    onClick = onSetActive,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Text("Set active")
                }
            }
            if (definition.provenance == DefinitionProvenance.DERIVED) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        nameDraft = definition.name
                        renaming = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Icon(
                        Icons.Filled.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Edit name")
                }
            }
            Spacer(Modifier.height(8.dp))
            if (definition.provenance == DefinitionProvenance.BUNDLED) {
                OutlinedButton(
                    onClick = onHide,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_visibility_off),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Hide bundled definition")
                }
            } else {
                OutlinedButton(
                    onClick = { confirmDelete = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_delete),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (renaming) {
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Edit definition name") },
            text = {
                DialogTextColumn {
                    OutlinedTextField(
                        value = nameDraft,
                        onValueChange = { nameDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Name") },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = nameDraft.trim().isNotEmpty(),
                    onClick = {
                        renaming = false
                        onRename(nameDraft)
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renaming = false }) { Text("Cancel") }
            },
            shape = RoundedCornerShape(28.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete definition") },
            text = {
                DialogTextColumn {
                    Text(deleteWarning(definition, linkedDashboards))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            },
            shape = RoundedCornerShape(28.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

@Composable
private fun UpdateActionCard(
    update: DefinitionUpdate,
    state: CatalogueDownloadState?,
    onUpdate: (DefinitionUpdate) -> Unit,
    onCancel: () -> Unit,
) {
    val busy = state is CatalogueDownloadState.Downloading || state is CatalogueDownloadState.Verifying
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Update available: revision ${update.revision}",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                InfoHint(
                    title = "Definition update",
                    detail = "A new revision is stored alongside the installed one; existing " +
                        "dashboards stay on their recorded revision and keep working.",
                )
            }
            if (update.installedRevision != null) {
                Text(
                    "Installed revision ${update.installedRevision}.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(Modifier.height(8.dp))
            if (busy) {
                ConnectedDownloadProgress(state!!, onCancel)
            } else {
                Button(onClick = { onUpdate(update) }) {
                    Icon(
                        painterResource(R.drawable.ic_download),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Update to revision ${update.revision}")
                }
            }
            when (state) {
                is CatalogueDownloadState.Failed -> Text(
                    state.message,
                    modifier = Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                CatalogueDownloadState.Cancelled -> Text(
                    "Update cancelled.",
                    modifier = Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                else -> Unit
            }
        }
    }
}

@Composable
private fun DetailField(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            label,
            modifier = Modifier.width(96.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

internal fun definitionSource(definition: EcuDefinition): String {
    val url = definition.sourceUrl?.takeIf { it.isNotBlank() }
    if (url != null) return url
    return when (definition.provenance) {
        DefinitionProvenance.BUNDLED -> "Bundled with the app"
        DefinitionProvenance.DOWNLOADED -> "Downloaded from upstream"
        DefinitionProvenance.IMPORTED -> "Imported from your device (.ini file)"
        DefinitionProvenance.DERIVED -> "Derived from a dashboard's manifest"
    }
}

internal fun deleteWarning(definition: EcuDefinition, linkedDashboards: List<LibraryEntry>): String {
    val base = "Delete \"${definition.signature}\" (revision ${definition.revision})? " +
        "This cannot be undone."
    if (linkedDashboards.isEmpty()) {
        return base
    }
    val names = linkedDashboards.joinToString(", ") { it.name }.ifBlank { "unnamed dashboard" }
    return "$base These dashboards are linked to it: $names. They keep their own " +
        "snapshots and keep working."
}
