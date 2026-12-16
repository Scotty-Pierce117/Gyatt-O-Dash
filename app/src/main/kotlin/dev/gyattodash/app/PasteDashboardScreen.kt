package dev.gyattodash.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.PastedDashboard
import dev.gyattodash.decoder.PastedDashboards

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
                title = {
                    Text(
                        "Paste dashboard JSON",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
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
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                shape = MaterialTheme.shapes.medium,
                label = { Text("Dashboard JSON") },
                placeholder = { Text("{\"kind\":\"gdash\", ...}") },
                isError = shownError != null,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                    Icon(
                        painterResource(R.drawable.ic_content_copy),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Paste")
                }
                if (text.isNotEmpty()) {
                    IconButton(
                        onClick = { acceptText("") },
                        enabled = !busy,
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Clear pasted JSON")
                    }
                }
                Spacer(Modifier.weight(1f))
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
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Continue")
                }
            }
            shownError?.let { message ->
                Spacer(Modifier.height(8.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.Info,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            validated?.let { dashboard ->
                Spacer(Modifier.height(8.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            modifier = Modifier.size(28.dp),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.18f),
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                dashboard.name,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                dashboard.pagesLabel(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text("Channels source", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    when (val choice = DashboardPasteUi.sourceChoice(sources)) {
                        is DashboardPasteUi.SourceChoice.None -> {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(verticalAlignment = Alignment.Top) {
                                        Icon(
                                            Icons.Filled.Info,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            PastedDashboards.NO_SOURCE_MESSAGE,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Button(onClick = onImport) {
                                        Icon(
                                            painterResource(R.drawable.ic_upload),
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("Import")
                                    }
                                }
                            }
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
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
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
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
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
    val signature = entry.signature?.trim()?.takeIf { it.isNotEmpty() }
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        shape = MaterialTheme.shapes.medium,
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        border = if (selected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
        } else {
            null
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null)
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    entry.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (signature != null) {
                    Spacer(Modifier.height(2.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (selected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    ) {
                        Text(
                            "INI · $signature",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
