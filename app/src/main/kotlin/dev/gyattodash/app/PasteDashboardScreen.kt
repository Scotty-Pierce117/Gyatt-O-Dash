package dev.gyattodash.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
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
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.PastedDashboard
import dev.gyattodash.decoder.PastedDashboards

/**
 * The dedicated full-screen **Paste dashboard JSON** screen (issue #73),
 * entered from the library's Author area. It is a screen, not a dialog: a
 * monospace scrollable editor capped at 4 MB with Paste (clipboard) and
 * Continue, then definition-independent structural validation and — once the
 * set validates — staging against the active ECU definition, prompting to add
 * or choose one when none exists. Compose wiring here stays thin.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PasteDashboardScreen(
    text: String,
    onTextChange: (String) -> Unit,
    activeDefinition: EcuDefinition?,
    error: String?,
    busy: Boolean,
    onError: (String?) -> Unit,
    onStage: (text: String) -> Unit,
    onOpenDefinitions: () -> Unit,
    onBack: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var localError by remember { mutableStateOf<String?>(null) }
    var validated by remember { mutableStateOf<PastedDashboard?>(null) }
    var editorFocused by remember { mutableStateOf(false) }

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

    val introDetail = "From an LLM or file. Its channels block is ignored; the " +
        "dashboard is validated against the active ECU definition."
    val introRow: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Complete .gdash v2 bundle (dash, gauges, groups).",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            InfoHint(title = "Paste dashboard JSON", detail = introDetail)
        }
    }
    val editorField: @Composable (Modifier) -> Unit = { fieldModifier ->
        OutlinedTextField(
            value = text,
            onValueChange = { acceptText(it) },
            modifier = fieldModifier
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
    }
    val pasteButton: @Composable () -> Unit = {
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
    }
    val clearButton: @Composable () -> Unit = {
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
    }
    val continueButton: @Composable (Modifier) -> Unit = { buttonModifier ->
        Button(
            enabled = !busy && text.isNotBlank(),
            modifier = buttonModifier.pressScale(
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
    val errorBanner: @Composable () -> Unit = {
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
    }
    val validatedBanner: @Composable () -> Unit = {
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
    }
    val validatedSection: @Composable () -> Unit = {
        validated?.let { dashboard ->
            Column(modifier = Modifier.fillMaxWidth()) {
                if (activeDefinition == null) {
                    RevealOnMount {
                        ActiveDefinitionNotice(onOpenDefinitions = onOpenDefinitions)
                    }
                } else {
                    Text("Active ECU definition", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ) {
                        Text(
                            activeDefinition.label,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        enabled = !busy,
                        onClick = { onStage(text) },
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

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val sideBySide = landscapeTwoPaneFor(maxWidth.value, maxHeight.value)
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = ScaffoldDefaults.contentWindowInsets.union(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
            ),
            topBar = {
                TopAppBar(
                    windowInsets = TopAppBarDefaults.windowInsets.union(
                        WindowInsets.displayCutout.only(
                            WindowInsetsSides.Horizontal + WindowInsetsSides.Top,
                        ),
                    ),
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
                    actions = {
                        if (sideBySide) {
                            InfoHint(title = "Paste dashboard JSON", detail = introDetail)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                )
            },
        ) { padding ->
            if (sideBySide) {
                // Landscape: the editor keeps the full height on the left and
                // the actions/preview scroll on the right, so the keyboard
                // shrinks both panes instead of collapsing the editor to zero.
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .consumeWindowInsets(padding)
                        .imePadding()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        editorField(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(0.42f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pasteButton()
                            clearButton()
                        }
                        Spacer(Modifier.height(6.dp))
                        continueButton(Modifier.fillMaxWidth())
                        errorBanner()
                        validatedBanner()
                        if (validated != null) {
                            Spacer(Modifier.height(8.dp))
                            validatedSection()
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        // The Scaffold padding already reserves the navigation-bar
                        // inset; consume it so imePadding adds only the keyboard height
                        // above that instead of stacking both insets.
                        .consumeWindowInsets(padding)
                        .imePadding()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    introRow()
                    Spacer(Modifier.height(4.dp))
                    editorField(Modifier.weight(1f))
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pasteButton()
                        clearButton()
                        Spacer(Modifier.weight(1f))
                        continueButton(Modifier)
                    }
                    errorBanner()
                    validatedBanner()
                    if (validated != null) {
                        Spacer(Modifier.height(8.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            validatedSection()
                        }
                    }
                }
            }
        }
    }
}

private fun PastedDashboard.pagesLabel(): String =
    if (gauges.size == 1) "1 gauge" else "${gauges.size} gauges"
