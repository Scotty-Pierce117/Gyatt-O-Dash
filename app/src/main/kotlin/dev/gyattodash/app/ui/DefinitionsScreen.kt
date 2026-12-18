package dev.gyattodash.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.CatalogueDownloadState
import dev.gyattodash.decoder.ConnectedAcquisition
import dev.gyattodash.decoder.ConnectedDecision
import dev.gyattodash.decoder.DefinitionUpdate
import dev.gyattodash.decoder.DefinitionUpdateStatus
import dev.gyattodash.decoder.DefinitionUpdates
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.UpstreamIni

/** Callbacks the definitions list needs; grouped to keep composables small. */
internal data class DefinitionsActions(
    val onBack: () -> Unit,
    val onAdd: () -> Unit,
    val onShowDetail: (EcuDefinition) -> Unit,
    val onSetActive: (EcuDefinition) -> Unit,
    val onRefresh: () -> Unit,
    val onUseConnected: () -> Unit,
    val onSwitchConnected: (EcuDefinition) -> Unit,
    val onAddConnected: (UpstreamIni) -> Unit,
    val onOpenUrl: (String) -> Unit,
    val onImportIni: (String?) -> Unit,
    val onCancelConnected: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DefinitionsTopBar(
    title: String,
    onBack: () -> Unit,
    onAdd: (() -> Unit)? = null,
) {
    TopAppBar(
        title = {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
        },
        actions = {
            if (onAdd != null) {
                IconButton(onClick = onAdd) {
                    Icon(
                        painterResource(R.drawable.ic_add),
                        contentDescription = "Add definitions",
                    )
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
        ),
    )
}

@Composable
internal fun DefinitionsListScreen(
    groups: List<EcuDefinitionsStore.FamilyGroup>,
    activeDefinitionId: String?,
    updateStatus: DefinitionUpdateStatus,
    refreshing: Boolean,
    refreshError: String?,
    connectedSignature: String?,
    connectedDecision: ConnectedDecision?,
    connectedDownload: CatalogueDownloadState?,
    connectedReadBusy: Boolean,
    connectedReadError: String?,
    actions: DefinitionsActions,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp),
    ) {
        item { UpdateBannerCard(updateStatus, refreshing, refreshError, actions.onRefresh) }
        item {
            ConnectedEcuCard(
                signature = connectedSignature,
                decision = connectedDecision,
                downloadState = connectedDownload,
                readBusy = connectedReadBusy,
                readError = connectedReadError,
                actions = actions,
            )
        }
        if (groups.isEmpty()) {
            item {
                Text(
                    "No definitions are installed. Add one from the catalogue or import an .ini.",
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        for (family in groups) {
            item(key = "family-${family.family.name}") {
                Text(
                    family.family.label,
                    modifier = Modifier.padding(start = 20.dp, end = 16.dp, top = 18.dp, bottom = 6.dp),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            for (group in family.signatures) {
                items(group.definitions, key = { it.id }) { definition ->
                    DefinitionRow(
                        definition = definition,
                        active = definition.id == activeDefinitionId,
                        update = DefinitionUpdates.rowUpdate(definition, updateStatus),
                        actions = actions,
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )
                }
            }
        }
    }
}

@Composable
private fun UpdateBannerCard(
    status: DefinitionUpdateStatus,
    refreshing: Boolean,
    error: String?,
    onRefresh: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(if (status.hasUpdates) R.drawable.ic_download else R.drawable.ic_history),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = if (status.hasUpdates) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(status.label, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Last checked: ${status.checkedAtLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !refreshing,
                    shape = RoundedCornerShape(20.dp),
                ) {
                    if (refreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("Checking…")
                    } else {
                        Icon(
                            painterResource(R.drawable.ic_refresh),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Refresh")
                    }
                }
            }
            if (error != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Couldn't refresh: $error",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else if (status.lastCheckedAt == null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Checks the hosted manifest for newer revisions.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectedEcuCard(
    signature: String?,
    decision: ConnectedDecision?,
    downloadState: CatalogueDownloadState?,
    readBusy: Boolean,
    readError: String?,
    actions: DefinitionsActions,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(R.drawable.ic_usb),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(10.dp))
                Text("Connected ECU", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(8.dp))
            if (signature == null) {
                Text(
                    "Connect a dashboard or tap \"Use connected ECU\" to read its signature.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
            } else {
                Text(
                    signature,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                if (decision == null) {
                    Text(
                        "Looking up the reported signature…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (decision.matchesActive) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Matches the active definition.", style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    ConnectedMismatchBody(decision, downloadState, actions)
                }
                Spacer(Modifier.height(10.dp))
            }
            OutlinedButton(
                onClick = actions.onUseConnected,
                enabled = !readBusy,
            ) {
                if (readBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("Reading ECU…")
                } else {
                    Text("Use connected ECU")
                }
            }
            if (readError != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    readError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectedMismatchBody(
    decision: ConnectedDecision,
    downloadState: CatalogueDownloadState?,
    actions: DefinitionsActions,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                if (decision.activeSignature != null) {
                    "Different from the active definition."
                } else {
                    "No active definition matches this ECU."
                },
                style = MaterialTheme.typography.titleSmall,
            )
            if (decision.activeSignature != null) {
                Text(
                    "Active: ${decision.activeSignature}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(6.dp))
            decision.switchTarget?.let { target ->
                Button(onClick = { actions.onSwitchConnected(target) }) {
                    Text("Switch to matching definition")
                }
            }
            if (decision.ambiguousCandidates.isNotEmpty()) {
                Text(
                    "Several stored definitions share this signature:",
                    style = MaterialTheme.typography.bodySmall,
                )
                for (candidate in decision.ambiguousCandidates) {
                    OutlinedButton(
                        onClick = { actions.onSwitchConnected(candidate) },
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        Text("Switch to ${candidate.name} · rev ${candidate.revision}")
                    }
                }
            }
            if (decision.storedDefinition == null && decision.canAdd) {
                ConnectedAddActions(decision, downloadState, actions)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectedAddActions(
    decision: ConnectedDecision,
    downloadState: CatalogueDownloadState?,
    actions: DefinitionsActions,
) {
    when (val acquisition = decision.acquisition) {
        is ConnectedAcquisition.Upstream -> {
            val busy = downloadState is CatalogueDownloadState.Downloading ||
                downloadState is CatalogueDownloadState.Verifying
            if (busy) {
                ConnectedDownloadProgress(downloadState, actions.onCancelConnected)
            } else if (downloadState !is CatalogueDownloadState.Installed) {
                Button(onClick = { actions.onAddConnected(acquisition.source) }) {
                    Icon(
                        painterResource(R.drawable.ic_download),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (downloadState is CatalogueDownloadState.Failed) "Retry adding definition" else "Add this definition")
                }
            }
            when (downloadState) {
                is CatalogueDownloadState.Failed -> Text(
                    downloadState.message,
                    modifier = Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                is CatalogueDownloadState.Installed -> Text(
                    if (downloadState.alreadyInstalled) {
                        "Already installed."
                    } else {
                        "Added revision ${downloadState.revision}."
                    },
                    modifier = Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                CatalogueDownloadState.Cancelled -> Text(
                    "Download cancelled.",
                    modifier = Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                else -> Unit
            }
        }
        is ConnectedAcquisition.FirmwarePage -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Proprietary definitions: download the matching firmware package, then " +
                        "import its .ini.",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                )
                InfoHint(
                    title = "${acquisition.family.label} definitions",
                    detail = "The import validates the .ini against this ECU's reported " +
                        "signature before storing it.",
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedButton(onClick = { actions.onOpenUrl(acquisition.url) }) {
                    Icon(
                        painterResource(R.drawable.ic_open_in_new),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Open firmware page")
                }
                Button(onClick = { actions.onImportIni(decision.signature) }) { Text("Add this definition") }
            }
        }
        is ConnectedAcquisition.ManualImport -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "No upstream file is published for this signature. Import the matching " +
                        ".ini from your device.",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                )
                InfoHint(
                    title = "Manual .ini import",
                    detail = "Add this definition opens your .ini picker and validates the " +
                        ".ini against the connected ECU's signature before storing it.",
                )
            }
            Button(onClick = { actions.onImportIni(decision.signature) }) { Text("Add this definition") }
        }
        is ConnectedAcquisition.Stored -> Unit
    }
}

@Composable
internal fun ConnectedDownloadProgress(
    state: CatalogueDownloadState,
    onCancel: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        when (state) {
            is CatalogueDownloadState.Downloading -> {
                val fraction = state.fraction
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(4.dp))
                Text(downloadProgressLabel(state), style = MaterialTheme.typography.bodySmall)
            }
            CatalogueDownloadState.Verifying -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                Text("Verifying signature and checksum…", style = MaterialTheme.typography.bodySmall)
            }
            else -> Unit
        }
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = onCancel) { Text("Cancel") }
    }
}

internal fun downloadProgressLabel(state: CatalogueDownloadState.Downloading): String {
    val receivedKb = state.received / 1024
    val total = state.total
    return if (total != null) {
        val totalKb = total / 1024
        val percent = ((state.fraction ?: 0f) * 100).toInt()
        "Downloading… $receivedKb / $totalKb KB ($percent%)"
    } else {
        "Downloading… $receivedKb KB"
    }
}

@Composable
private fun DefinitionRow(
    definition: EcuDefinition,
    active: Boolean,
    update: DefinitionUpdate?,
    actions: DefinitionsActions,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { actions.onShowDetail(definition) },
        color = if (active) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surface
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = active,
                onClick = { actions.onSetActive(definition) },
            )
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    definition.signature,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${definition.channelCount} channels · Revision ${definition.revision}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Badge(definition.provenance.label, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                    if (active) {
                        Badge("Active", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    if (update != null) {
                        Badge("Update · rev ${update.revision}", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                painterResource(R.drawable.ic_chevron_right),
                contentDescription = "Definition details",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
internal fun Badge(
    text: String,
    container: androidx.compose.ui.graphics.Color,
    content: androidx.compose.ui.graphics.Color,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = container,
        contentColor = content,
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConnectedMismatchDialog(
    decision: ConnectedDecision,
    onSwitch: (EcuDefinition) -> Unit,
    onAdd: () -> Unit,
    onKeep: () -> Unit,
    onOpenDefinitions: () -> Unit,
) {
    val switchTarget = decision.switchTarget
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onKeep,
        title = { Text("Connected ECU differs") },
        text = {
            Column {
                Text(
                    "The ECU reports:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    decision.signature,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (decision.activeSignature != null) {
                        "The active definition is ${decision.activeSignature}."
                    } else {
                        "No active definition is set."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            if (switchTarget != null) {
                androidx.compose.material3.TextButton(
                    onClick = { onSwitch(switchTarget) },
                ) { Text("Switch to matching definition") }
            } else if (decision.canAdd) {
                androidx.compose.material3.TextButton(onClick = onAdd) { Text("Add this definition") }
            } else if (decision.ambiguousCandidates.isNotEmpty()) {
                androidx.compose.material3.TextButton(onClick = onOpenDefinitions) { Text("Open definitions") }
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onKeep) { Text("Keep current") }
        },
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}
