package dev.gyattodash.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.PastedDashboards
import dev.gyattodash.decoder.PastedDashboard

/**
 * The dedicated full-screen **Paste dashboard JSON** screen (issue #73),
 * entered from the library's Author area. It is a screen, not a dialog: a
 * monospace scrollable editor capped at 4 MB with Paste (clipboard) and
 * Continue, then the source-independent structural validation and — once the
 * set validates — the **Channels source** picker among Baseline-bearing
 * entries, refusing with the ADR 0004 reason and an Import action when none
 * exists. Previewing stages the set; Compose wiring here stays thin.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PasteDashboardScreen(
    text: String,
    onTextChange: (String) -> Unit,
    sources: List<LibraryEntry>,
    error: String?,
    busy: Boolean,
    onError: (String?) -> Unit,
    onStage: (text: String, donorId: String) -> Unit,
    onImport: () -> Unit,
    onBack: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var localError by remember { mutableStateOf<String?>(null) }
    var validated by remember { mutableStateOf<PastedDashboard?>(null) }
    var selectedSourceId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(sources) {
        if (selectedSourceId == null || sources.none { it.id == selectedSourceId }) {
            selectedSourceId = sources.firstOrNull()?.id
        }
    }

    fun acceptText(next: String): Boolean {
        if (next.toByteArray(Charsets.UTF_8).size > PastedDashboards.MAX_BYTES) {
            localError = PastedDashboards.TOO_LARGE
            return false
        }
        onTextChange(next)
        validated = null
        localError = null
        onError(null)
        return true
    }

    val shownError = localError ?: error

    BackHandler(enabled = true) { onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Paste dashboard JSON") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(
                "Paste a complete .gdash v2 bundle from an LLM (dash, gauges and groups). " +
                    "Its channels block is ignored — you pick the channels source next.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { acceptText(it) },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                label = { Text("Dashboard JSON") },
                placeholder = { Text("{\"kind\":\"gdash\", ...}") },
                isError = shownError != null,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        val clip = clipboard.getText()?.text
                        if (clip.isNullOrEmpty()) {
                            localError = "The clipboard has no text to paste."
                        } else {
                            acceptText(clip)
                        }
                    },
                ) {
                    Text("Paste")
                }
                Button(
                    enabled = !busy && text.isNotBlank(),
                    onClick = {
                        when (val checked = PastedDashboards.validate(text)) {
                            is PastedDashboards.Check.Refused -> {
                                localError = checked.message
                                validated = null
                            }
                            is PastedDashboards.Check.Ok -> {
                                localError = null
                                onError(null)
                                validated = checked.dashboard
                            }
                        }
                    },
                ) {
                    Text("Continue")
                }
                Spacer(Modifier.weight(1f))
                if (validated != null) {
                    Text(
                        "\"${validated?.name}\" — ${validated?.pagesLabel()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            shownError?.let { message ->
                Spacer(Modifier.height(6.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            validated?.let {
                Spacer(Modifier.height(10.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text("Channels source", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    when (val choice = DashboardPasteUi.sourceChoice(sources)) {
                        is DashboardPasteUi.SourceChoice.None -> {
                            Text(
                                PastedDashboards.NO_SOURCE_MESSAGE,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = onImport) { Text("Import") }
                        }
                        is DashboardPasteUi.SourceChoice.Single -> {
                            SourceRow(
                                entry = choice.entry,
                                selected = true,
                                onClick = { selectedSourceId = choice.entry.id },
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(
                                enabled = !busy,
                                onClick = { onStage(text, choice.entry.id) },
                            ) {
                                Text("Preview")
                            }
                        }
                        is DashboardPasteUi.SourceChoice.Many -> {
                            choice.entries.forEach { entry ->
                                SourceRow(
                                    entry = entry,
                                    selected = entry.id == selectedSourceId,
                                    onClick = { selectedSourceId = entry.id },
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Button(
                                enabled = !busy && selectedSourceId != null,
                                onClick = {
                                    selectedSourceId?.let { donorId -> onStage(text, donorId) }
                                },
                            ) {
                                Text("Preview")
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun PastedDashboard.pagesLabel(): String =
    if (gauges.size == 1) "1 gauge" else "${gauges.size} gauges"

@Composable
internal fun SourceRow(
    entry: LibraryEntry,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.padding(start = 4.dp)) {
            Text(
                entry.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.signature != null) {
                Text(
                    "INI · ${entry.signature}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
