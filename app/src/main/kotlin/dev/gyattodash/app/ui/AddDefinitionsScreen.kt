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
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint

/**
 * The Add definitions screen (Spec #98 Ticket B; issues #110, #111): one
 * general ECU definition wizard card covering every non-derived family, and
 * the local `.ini`/`.zip` import entry point.
 */
@Composable
internal fun AddDefinitionsScreen(
    onImportFile: () -> Unit,
    onOpenDefinitionWizard: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Use the definition wizard or import a local .ini or .zip.",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                InfoHint(
                    title = "Add definitions",
                    detail = "The definition wizard covers rusEFI, FOME, Speeduino and " +
                        "MegaSquirt MS2/MS3. Open families fetch from upstream at runtime or " +
                        "use the bundled Speeduino copy; MegaSquirt suggests the firmware page " +
                        "and reads your .zip or .ini on device. Every definition records its " +
                        "source and licence.",
                )
            }
        }
        item { ImportFileCard(onImportFile) }
        item { DefinitionWizardCard(onOpenDefinitionWizard) }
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
private fun DefinitionWizardCard(onOpenDefinitionWizard: () -> Unit) {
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
                    "ECU definition wizard",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                InfoHint(
                    title = "ECU definition wizard",
                    detail = "rusEFI, FOME and Speeduino fetch or use the bundled definition " +
                        "in two steps; MegaSquirt MS2/MS3 suggests the matching firmware " +
                        "package and reads your downloaded .zip or .ini on device. Nothing " +
                        "is written until Finish.",
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Fetch an open-family definition or read a MegaSquirt firmware package on " +
                    "device.",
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
