package dev.gyattodash.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.PackageIniCandidate

/** One selectable `.ini` entry from a firmware package. */
@Composable
internal fun PackageCandidateRow(
    candidate: PackageIniCandidate,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val content = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    candidate.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (candidate.entryPath != candidate.fileName) {
                    Text(
                        candidate.entryPath,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(2.dp))
                val signature = candidate.signature?.takeIf { it.isNotBlank() }
                Text(
                    signature ?: "No signature",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = if (signature != null) FontFamily.Monospace else FontFamily.Default,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val family = candidate.family?.label ?: "Unknown family"
                val errorText = candidate.error
                if (errorText != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (signature != null) {
                    Text(
                        family,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                androidx.compose.material3.Icon(
                    painterResource(R.drawable.ic_check),
                    contentDescription = "Selected",
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/** Direct-import candidate chooser: a sheet listing every `.ini` in a picked `.zip`. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DirectPackageCandidatesSheet(
    packageFile: String,
    candidates: List<PackageIniCandidate>,
    busy: Boolean,
    error: String?,
    onPick: (PackageIniCandidate) -> Unit,
    onDismiss: () -> Unit,
) {
    AppBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        closeEnabled = !busy,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Choose .ini file", style = MaterialTheme.typography.titleLarge)
            Text(
                packageFile,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Reading .ini…", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (error != null) {
                ErrorSurface(error)
            }
            for (candidate in candidates) {
                PackageCandidateRow(
                    candidate = candidate,
                    selected = false,
                    onClick = { if (!busy) onPick(candidate) },
                )
            }
        }
    }
}
