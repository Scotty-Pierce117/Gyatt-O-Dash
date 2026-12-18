package dev.gyattodash.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.CatalogueDownloadState
import dev.gyattodash.decoder.CatalogueEntry
import dev.gyattodash.decoder.CatalogueEntryKind
import dev.gyattodash.decoder.DefinitionAcquisition
import dev.gyattodash.decoder.DefinitionCatalogue
import dev.gyattodash.decoder.DefinitionCatalogueDownloader
import dev.gyattodash.decoder.DefinitionFetcher
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Add definitions screen (Spec #98 Ticket B; issue #110): one-tap
 * upstream downloads for the open families, the MegaSquirt MS2/MS3 definition
 * wizard card, and the local `.ini`/`.zip` import entry point.
 */
@Composable
internal fun AddDefinitionsScreen(
    store: LibraryStore,
    fetcher: DefinitionFetcher,
    onDefinitionsChanged: () -> Unit,
    onImportFile: () -> Unit,
    onOpenDefinitionWizard: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var states by remember { mutableStateOf<Map<String, CatalogueDownloadState>>(emptyMap()) }
    val cancels = remember { HashMap<String, AtomicBoolean>() }

    fun startDownload(entry: CatalogueEntry) {
        val existing = states[entry.key]
        if (existing is CatalogueDownloadState.Downloading || existing is CatalogueDownloadState.Verifying) return
        val token = AtomicBoolean(false)
        cancels[entry.key] = token
        states = states + (entry.key to CatalogueDownloadState.Downloading(0, null))
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                DefinitionCatalogueDownloader.download(
                    entry = entry,
                    fetcher = fetcher,
                    store = store.definitions,
                    onState = { next ->
                        scope.launch {
                            val current = states[entry.key]
                            if (current !is CatalogueDownloadState.Installed &&
                                current !is CatalogueDownloadState.Failed &&
                                current !is CatalogueDownloadState.Cancelled
                            ) {
                                states = states + (entry.key to next)
                            }
                        }
                    },
                    isCancelled = { token.get() },
                )
            }
            states = states + (entry.key to result)
            cancels.remove(entry.key)
            when (result) {
                is CatalogueDownloadState.Installed -> {
                    onDefinitionsChanged()
                    onMessage(
                        if (result.alreadyInstalled) {
                            "Already installed: ${result.signature}"
                        } else {
                            "Installed ${result.signature} (revision ${result.revision})."
                        },
                    )
                }
                is CatalogueDownloadState.Failed -> onMessage(result.message)
                CatalogueDownloadState.Cancelled -> onMessage("Download cancelled.")
                else -> Unit
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Download open-family definitions, use the MegaSquirt wizard, or import a local .ini or .zip.",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                InfoHint(
                    title = "Add definitions",
                    detail = "Open-family definitions download from upstream; every download " +
                        "verifies the signature and checksum before it is stored. MegaSquirt " +
                        "MS2/MS3 definitions are proprietary: the definition wizard suggests the " +
                        "firmware package and reads your downloaded .zip or .ini on device.",
                )
            }
        }
        item { ImportFileCard(onImportFile) }
        item { MegaSquirtWizardCard(onOpenDefinitionWizard) }
        items(DefinitionCatalogue.entries, key = { it.key }) { entry ->
            CatalogueEntryCard(
                entry = entry,
                state = states[entry.key] ?: CatalogueDownloadState.Idle,
                onDownload = { startDownload(entry) },
                onCancel = { cancels[entry.key]?.set(true) },
            )
        }
    }
}

@Composable
private fun ImportFileCard(onImportFile: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Import .ini or .zip from device", style = MaterialTheme.typography.titleMedium)
                InfoHint(
                    title = "Import definition",
                    detail = "A .ini is parsed on device with its ECU family auto-detected. " +
                        "A .zip lists its .ini files on device; picking one opens the same " +
                        "confirm sheet. Override the family and revision before importing.",
                )
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = onImportFile) {
                Icon(
                    painterResource(R.drawable.ic_upload),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("Select file…")
            }
        }
    }
}

@Composable
private fun MegaSquirtWizardCard(onOpenDefinitionWizard: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(R.drawable.ic_tune),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "MegaSquirt MS2/MS3",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Guided setup suggests your firmware package and reads its .ini on device. " +
                    "Not hosted or distributed with this app.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Licence: ${DefinitionAcquisition.LICENCE_PROPRIETARY}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Button(onClick = onOpenDefinitionWizard) {
                Icon(
                    painterResource(R.drawable.ic_tune),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Open definition wizard")
            }
        }
    }
}

@Composable
private fun CatalogueEntryCard(
    entry: CatalogueEntry,
    state: CatalogueDownloadState,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(R.drawable.ic_download),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    entry.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                entry.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Licence: ${entry.licence}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            when (entry.kind) {
                is CatalogueEntryKind.Download -> DownloadEntryActions(state, onDownload, onCancel)
                else -> Unit
            }
        }
    }
}

@Composable
private fun DownloadEntryActions(
    state: CatalogueDownloadState,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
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
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onCancel) { Text("Cancel") }
        }
        CatalogueDownloadState.Verifying -> {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            Text("Verifying signature and checksum…", style = MaterialTheme.typography.bodySmall)
        }
        is CatalogueDownloadState.Installed -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (state.alreadyInstalled) {
                        "Already installed: ${state.signature}"
                    } else {
                        "Installed: ${state.signature} (revision ${state.revision})"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        is CatalogueDownloadState.Failed -> {
            Text(
                state.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = onDownload) {
                Icon(
                    painterResource(R.drawable.ic_download),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Retry")
            }
        }
        CatalogueDownloadState.Cancelled -> {
            Text(
                "Cancelled.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = onDownload) { Text("Download") }
        }
        CatalogueDownloadState.Idle -> {
            Button(onClick = onDownload) {
                Icon(
                    painterResource(R.drawable.ic_download),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Download")
            }
        }
    }
}
