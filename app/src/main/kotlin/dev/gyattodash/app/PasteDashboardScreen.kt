package dev.gyattodash.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
    var editorFocused by remember { mutableStateOf(false) }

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
    val fieldBorder by animateColorAsState(
        targetValue = when {
            shownError != null -> MaterialTheme.colorScheme.error
            editorFocused -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.outline
        },
        animationSpec = tween(durationMillis = 180),
        label = "pasteFieldBorder",
    )
    val pasteInteraction = remember { MutableInteractionSource() }
    val continueInteraction = remember { MutableInteractionSource() }
    val continueContainer by animateColorAsState(
        targetValue = if (!busy && text.isNotBlank()) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
        },
        animationSpec = tween(durationMillis = 180),
        label = "pasteContinueContainer",
    )
    val continueContent by animateColorAsState(
        targetValue = if (!busy && text.isNotBlank()) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        },
        animationSpec = tween(durationMillis = 180),
        label = "pasteContinueContent",
    )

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
                    .fillMaxWidth()
                    .onFocusChanged { editorFocused = it.isFocused },
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                shape = MaterialTheme.shapes.medium,
                label = { Text("Dashboard JSON") },
                placeholder = { Text("{\"kind\":\"gdash\", ...}") },
                isError = shownError != null,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = fieldBorder,
                    unfocusedBorderColor = fieldBorder,
                    errorBorderColor = fieldBorder,
                ),
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    enabled = !busy,
                    modifier = Modifier.pressScale(pasteInteraction, enabled = !busy),
                    interactionSource = pasteInteraction,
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
                AnimatedVisibility(
                    visible = text.isNotEmpty(),
                    enter = fadeIn(tween(durationMillis = 160)) + scaleIn(
                        initialScale = 0.8f,
                        animationSpec = tween(durationMillis = 180),
                    ) + expandHorizontally(
                        animationSpec = tween(durationMillis = 180),
                    ),
                    exit = fadeOut(tween(durationMillis = 100)) + scaleOut(
                        targetScale = 0.8f,
                        animationSpec = tween(durationMillis = 140),
                    ) + shrinkHorizontally(
                        animationSpec = tween(durationMillis = 160),
                    ),
                ) {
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
                    modifier = Modifier.pressScale(
                        continueInteraction,
                        enabled = !busy && text.isNotBlank(),
                    ),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = continueContainer,
                        contentColor = continueContent,
                        disabledContainerColor = continueContainer,
                        disabledContentColor = continueContent,
                    ),
                    interactionSource = continueInteraction,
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
            var lastShownError by remember { mutableStateOf<String?>(null) }
            if (shownError != null) lastShownError = shownError
            AnimatedVisibility(
                visible = shownError != null,
                enter = fadeIn(tween(durationMillis = 160)) + expandVertically(
                    animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                ),
                exit = fadeOut(tween(durationMillis = 100)) + shrinkVertically(
                    animationSpec = tween(durationMillis = 160, easing = FastOutLinearInEasing),
                ),
            ) {
                lastShownError?.let { message ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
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
            }
            var lastValidated by remember { mutableStateOf<PastedDashboard?>(null) }
            if (validated != null) lastValidated = validated
            AnimatedVisibility(
                visible = validated != null,
                enter = fadeIn(tween(durationMillis = 180)) + expandVertically(
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                ),
                exit = fadeOut(tween(durationMillis = 120)) + shrinkVertically(
                    animationSpec = tween(durationMillis = 180, easing = FastOutLinearInEasing),
                ),
            ) {
                lastValidated?.let { dashboard ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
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
                }
            }
            validated?.let { dashboard ->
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
                            PasteRevealOnMount {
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

/**
 * Expands/fades a block as it first enters composition (the ADR 0004
 * no-source card and each channel source row when validation opens the picker).
 */
@Composable
private fun PasteRevealOnMount(content: @Composable () -> Unit) {
    val visibleState = remember {
        MutableTransitionState(false).apply { targetState = true }
    }
    AnimatedVisibility(
        visibleState = visibleState,
        enter = fadeIn(tween(durationMillis = 160)) + expandVertically(
            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        ),
        exit = fadeOut(tween(durationMillis = 100)) + shrinkVertically(
            animationSpec = tween(durationMillis = 160, easing = FastOutLinearInEasing),
        ),
    ) {
        content()
    }
}

@Composable
internal fun SourceRow(
    entry: LibraryEntry,
    selected: Boolean,
    onClick: () -> Unit,
) {
    PasteRevealOnMount {
        val signature = entry.signature?.trim()?.takeIf { it.isNotEmpty() }
        val container by animateColorAsState(
            targetValue = if (selected) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
            animationSpec = tween(durationMillis = 180),
            label = "sourceRowContainer",
        )
        val contentColor by animateColorAsState(
            targetValue = if (selected) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            animationSpec = tween(durationMillis = 180),
            label = "sourceRowContent",
        )
        val borderColor by animateColorAsState(
            targetValue = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                Color.Transparent
            },
            animationSpec = tween(durationMillis = 180),
            label = "sourceRowBorder",
        )
        val borderWidth by animateDpAsState(
            targetValue = if (selected) 1.dp else 0.dp,
            animationSpec = tween(durationMillis = 180),
            label = "sourceRowBorderWidth",
        )
        val scale by animateFloatAsState(
            targetValue = if (selected) 1.01f else 1f,
            animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
            label = "sourceRowScale",
        )
        Surface(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 3.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
            shape = MaterialTheme.shapes.medium,
            color = container,
            contentColor = contentColor,
            border = BorderStroke(borderWidth, borderColor),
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
}
