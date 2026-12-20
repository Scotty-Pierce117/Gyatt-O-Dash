package dev.gyattodash.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.GaugeFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The **preview window** (issue #68 re-scope, item 3; ADR 0006): a dedicated
 * Activity with its own window, not a Compose dialog. It renders ONE gauge
 * document through the vendored engine on a JS-side synthetic sweep so
 * motion, zone colours and threshold transitions are visible before
 * committing.
 *
 * It is the accept step for **in-app authoring**: the caller supplies the
 * gauge document, the confirm label and action id ([EXTRA_CONFIRM_LABEL],
 * [EXTRA_ACTION]) and the editable name prefilled on the screen
 * ([EXTRA_EDITABLE_NAME]). The window itself performs no placement or write;
 * it reports `RESULT_OK` with the action id and the confirmed name
 * ([EXTRA_CHOSEN_NAME]), or `RESULT_CANCELED` on Back. In the gauge editor's
 * Edit with AI return-to-editor mode (issue #146) the caller passes
 * "Use in editor"/`use_in_editor`, and the validated document travels back to
 * the gauge editor as a pending draft without creating a palette entry.
 *
 * Spec #93 adds the non-destructive **preview actions**: Save to device and
 * Share (prefilled from the editable name, `.ltgauge`), and the Rendered /
 * Code tabs with copy/collapse. [EXTRA_READ_ONLY] opens it for a historical
 * **design card**: Back only in the bottom chrome while Save to device, Share
 * and Code stay available (Ticket C).
 *
 * Activity-level window enter/exit transitions are intentionally skipped here
 * (like the palette and standalone authoring windows) to avoid WebView
 * first-paint/edge-to-edge inset flicker and window-transition risk; a future
 * follow-up can revisit shared window transitions once the preview is warm.
 */
class PreviewActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableGyattEdgeToEdge()
        val dynamicColor = SettingsStore(applicationContext).load().dynamicColor
        applyGyattWindowBackground(dynamicColor)
        val gaugeJson = intent.getStringExtra(EXTRA_GAUGE_JSON)
        if (gaugeJson.isNullOrBlank()) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        val readOnly = intent.getBooleanExtra(EXTRA_READ_ONLY, false)
        val confirmLabel = intent.getStringExtra(EXTRA_CONFIRM_LABEL)
            ?.takeIf { it.isNotBlank() }
        val action = intent.getStringExtra(EXTRA_ACTION)
            ?.takeIf { it.isNotBlank() }
        if (!readOnly && (confirmLabel == null || action == null)) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        val gaugeName = runCatching {
            JSONObject(gaugeJson).optString("name")
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Gauge preview"
        val editableName = intent.getStringExtra(EXTRA_EDITABLE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: gaugeName

        setContent {
            GyattTheme(dynamicColor = dynamicColor) {
                PreviewScreen(
                    gaugeJson = gaugeJson,
                    gaugeName = gaugeName,
                    confirmLabel = confirmLabel,
                    action = action,
                    editableName = editableName,
                    readOnly = readOnly,
                    onCancel = {
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                    },
                    onConfirm = { chosenName ->
                        if (action == null) {
                            setResult(Activity.RESULT_CANCELED)
                        } else {
                            setResult(
                                Activity.RESULT_OK,
                                Intent()
                                    .putExtra(EXTRA_ACTION, action)
                                    .putExtra(EXTRA_CHOSEN_NAME, chosenName),
                            )
                        }
                        finish()
                    },
                )
            }
        }
    }

    companion object {
        const val EXTRA_GAUGE_JSON = "dev.gyattodash.app.PREVIEW_GAUGE_JSON"
        const val EXTRA_CONFIRM_LABEL = "dev.gyattodash.app.PREVIEW_CONFIRM_LABEL"
        const val EXTRA_ACTION = "dev.gyattodash.app.PREVIEW_ACTION"

        /** The editable name field's initial value on the Accept screen. */
        const val EXTRA_EDITABLE_NAME = "dev.gyattodash.app.PREVIEW_EDITABLE_NAME"

        /** The name the user confirmed on the Accept screen (trimmed, never blank). */
        const val EXTRA_CHOSEN_NAME = "dev.gyattodash.app.PREVIEW_CHOSEN_NAME"

        /** Read-only historical preview: Back only, no confirm/Add to library. */
        const val EXTRA_READ_ONLY = "dev.gyattodash.app.PREVIEW_READ_ONLY"

        /** Build the preview window's intent: document + accept contract + name. */
        fun intent(
            context: Context,
            gaugeJson: String,
            confirmLabel: String,
            action: String,
            editableName: String,
        ): Intent = Intent(context, PreviewActivity::class.java)
            .putExtra(EXTRA_GAUGE_JSON, gaugeJson)
            .putExtra(EXTRA_CONFIRM_LABEL, confirmLabel)
            .putExtra(EXTRA_ACTION, action)
            .putExtra(EXTRA_EDITABLE_NAME, editableName)
            .putExtra(EXTRA_READ_ONLY, false)

        /**
         * Build a read-only preview intent for a historical design card
         * (Ticket C): Back only in the chrome; Save to device, Share and Code
         * stay available and the Activity always returns RESULT_CANCELED.
         */
        fun readOnlyIntent(
            context: Context,
            gaugeJson: String,
            name: String,
        ): Intent = Intent(context, PreviewActivity::class.java)
            .putExtra(EXTRA_GAUGE_JSON, gaugeJson)
            .putExtra(EXTRA_EDITABLE_NAME, name)
            .putExtra(EXTRA_READ_ONLY, true)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PreviewScreen(
    gaugeJson: String,
    gaugeName: String,
    confirmLabel: String?,
    action: String?,
    editableName: String,
    readOnly: Boolean,
    onCancel: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val fallbackName = editableName.ifBlank { gaugeName }
    var chosenName by remember(editableName) { mutableStateOf(fallbackName) }
    var nameFocused by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(PreviewTab.Rendered) }
    var codeCollapsed by remember { mutableStateOf(false) }
    var pendingSave by remember { mutableStateOf<PendingPreviewExport?>(null) }
    val actions = PreviewActionModel.of(
        hasDocument = gaugeJson.isNotBlank(),
        readOnly = readOnly,
        canSaveToLibrary = confirmLabel != null && action != null,
    )
    val nameBorder by animateColorAsState(
        targetValue = if (nameFocused) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outline
        },
        animationSpec = tween(durationMillis = 180),
        label = "previewNameBorder",
    )
    val backInteraction = remember { MutableInteractionSource() }
    val confirmInteraction = remember { MutableInteractionSource() }
    val fieldEntrance = remember {
        MutableTransitionState(false).apply { targetState = true }
    }

    fun reportNotice(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    fun exportDocument(): Pair<String, String> {
        val name = if (readOnly) {
            AuthoringAccept.effectiveName(fallbackName, fallbackName, "Gauge")
        } else {
            AuthoringAccept.effectiveName(chosenName, fallbackName, "Gauge")
        }
        val text = if (readOnly) gaugeJson else AuthoringAccept.renameGaugeJson(gaugeJson, name)
        return name to text
    }

    val saver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val pending = pendingSave
        pendingSave = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (pending == null) {
            reportNotice("The export was interrupted before it could be written. Save the gauge again.")
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val saved = writePreviewExportToUri(context.contentResolver, uri, pending)
            saved.onSuccess {
                snackbarHostState.showSnackbar(previewSavedMessage(pending))
            }.onFailure {
                snackbarHostState.showSnackbar(previewSaveFailedMessage("gauge", it))
            }
        }
    }

    fun saveToDevice() {
        val (name, text) = exportDocument()
        pendingSave = PendingPreviewExport(name = name, text = text)
        runCatching { saver.launch(GaugeFiles.exportFileName(name)) }.onFailure { error ->
            pendingSave = null
            reportNotice("There is no file picker to save the gauge: ${error.message}")
        }
    }

    fun shareGauge() {
        val (name, text) = exportDocument()
        val fileName = GaugeFiles.exportFileName(name)
        scope.launch {
            val written = withContext(Dispatchers.IO) {
                runCatching { writeShareExportFile(context, fileName, text) }
            }
            written.onSuccess { file ->
                runCatching {
                    shareExportedFile(
                        context,
                        file,
                        name,
                        shareChooserTitle(PreviewDocumentKind.GAUGE),
                    )
                }.onFailure { error ->
                    Diag.event("export", "sharing \"$name\" failed: ${error.message}")
                    snackbarHostState.showSnackbar(previewShareFailedMessage("gauge", error))
                }
            }.onFailure { error ->
                Diag.event("export", "sharing \"$name\" failed: ${error.message}")
                snackbarHostState.showSnackbar(previewShareFailedMessage("gauge", error))
            }
        }
    }

    BackHandler(enabled = true) { onCancel() }

    val infoHint: @Composable () -> Unit = {
        InfoHint(
            title = "Test-signal preview",
            detail = "The test signal sweeps through the gauge's range so motion, " +
                "state colours and threshold transitions render with no ECU attached.",
        )
    }
    val nameField: @Composable (Boolean) -> Unit = { compact ->
        OutlinedTextField(
            value = chosenName,
            onValueChange = { chosenName = it },
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { nameFocused = it.isFocused },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            label = { Text("Name") },
            placeholder = if (compact) {
                { Text("Use \"$fallbackName\"") }
            } else {
                null
            },
            supportingText = if (compact) {
                null
            } else {
                { Text("Leave blank to use \"$fallbackName\".") }
            },
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedBorderColor = nameBorder,
                unfocusedBorderColor = nameBorder,
            ),
        )
    }
    val tabRow: @Composable () -> Unit = {
        if (actions.codeTab) {
            TabRow(
                selectedTabIndex = selectedTab.ordinal,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                PreviewTab.entries.forEach { tab ->
                    Tab(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        text = { Text(tab.label) },
                    )
                }
            }
        }
    }
    val previewPane: @Composable (Modifier) -> Unit = { paneModifier ->
        if (selectedTab == PreviewTab.Code && actions.codeTab) {
            PreviewCodePane(
                text = gaugeJson,
                collapsed = codeCollapsed,
                onToggleCollapse = { codeCollapsed = !codeCollapsed },
                onCopy = {
                    clipboard.setText(AnnotatedString(gaugeJson))
                    reportNotice("Copied JSON.")
                },
                modifier = paneModifier,
            )
        } else {
            Surface(
                modifier = paneModifier,
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                PreviewGaugeSurface(
                    gaugeJson = gaugeJson,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
    val actionButtons: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalButton(
                onClick = onCancel,
                modifier = Modifier
                    .weight(1f)
                    .pressScale(backInteraction),
                interactionSource = backInteraction,
            ) { Text("Back") }
            if (actions.saveToLibrary && confirmLabel != null) {
                Button(
                    onClick = {
                        onConfirm(chosenName.trim().ifEmpty { fallbackName })
                    },
                    modifier = Modifier
                        .weight(1f)
                        .pressScale(confirmInteraction),
                    interactionSource = confirmInteraction,
                ) { Text(confirmLabel) }
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        if (landscapeTwoPaneFor(maxWidth.value, maxHeight.value)) {
            // Landscape: preview/Code keeps the left pane at full available
            // height and the controls (name, Back/confirm, Save/Share) sit in
            // a right pane so the keyboard only shortens both columns
            // proportionally instead of collapsing the preview to zero.
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
                contentColor = MaterialTheme.colorScheme.onBackground,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(0.58f)
                                .fillMaxHeight()
                                .padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 8.dp),
                        ) {
                            tabRow()
                            if (actions.codeTab) Spacer(Modifier.height(4.dp))
                            previewPane(
                                Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(0.42f)
                                .fillMaxHeight()
                                .padding(start = 4.dp, end = 12.dp, top = 2.dp, bottom = 8.dp),
                        ) {
                            // The header and name field scroll inside their own
                            // weight so a short landscape window with the
                            // keyboard open never pushes Back / confirm off
                            // screen (issue #116 F2). With room they simply
                            // leave the action row at the bottom as before.
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(
                                        onClick = onCancel,
                                        modifier = Modifier.size(40.dp),
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.ArrowBack,
                                            contentDescription = "Back",
                                        )
                                    }
                                    Text(
                                        gaugeName,
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    infoHint()
                                    if (actions.saveToDevice) {
                                        IconButton(
                                            onClick = { saveToDevice() },
                                            modifier = Modifier.size(40.dp),
                                        ) {
                                            Icon(
                                                painterResource(R.drawable.ic_save),
                                                contentDescription = "Save to device",
                                            )
                                        }
                                    }
                                    if (actions.share) {
                                        IconButton(
                                            onClick = { shareGauge() },
                                            modifier = Modifier.size(40.dp),
                                        ) {
                                            Icon(
                                                painterResource(R.drawable.ic_share),
                                                contentDescription = "Share",
                                            )
                                        }
                                    }
                                }
                                if (!readOnly) {
                                    Spacer(Modifier.height(2.dp))
                                    nameField(true)
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            actionButtons()
                        }
                    }
                    SnackbarHost(
                        snackbarHostState,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)),
                    )
                }
            }
        } else {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                topBar = {
                    TopAppBar(
                        title = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        gaugeName,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "Test-signal preview",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                infoHint()
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = onCancel) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                )
                            }
                        },
                        actions = {
                            if (actions.saveToDevice) {
                                IconButton(onClick = { saveToDevice() }) {
                                    Icon(
                                        painterResource(R.drawable.ic_save),
                                        contentDescription = "Save to device",
                                    )
                                }
                            }
                            if (actions.share) {
                                IconButton(onClick = { shareGauge() }) {
                                    Icon(
                                        painterResource(R.drawable.ic_share),
                                        contentDescription = "Share",
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            titleContentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    )
                },
                bottomBar = {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 3.dp,
                    ) {
                        Box(
                            // Union IME with navigation bars so the action bar sits
                            // directly above the keyboard, with no stacked nav-bar gap
                            // above the IME; Scaffold's content padding keeps the
                            // name field and preview above this bar.
                            modifier = Modifier
                                .fillMaxWidth()
                                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            actionButtons()
                        }
                    }
                },
                snackbarHost = { SnackbarHost(snackbarHostState) },
                containerColor = MaterialTheme.colorScheme.background,
            ) { padding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    if (!readOnly) {
                        AnimatedVisibility(
                            visibleState = fieldEntrance,
                            enter = fadeIn(tween(durationMillis = 180)) + scaleIn(
                                initialScale = 0.98f,
                                animationSpec = tween(
                                    durationMillis = 200,
                                    easing = FastOutSlowInEasing,
                                ),
                            ),
                        ) {
                            nameField(false)
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    tabRow()
                    if (actions.codeTab) Spacer(Modifier.height(8.dp))
                    previewPane(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/**
 * The Code tab's raw JSON viewer: scrollable monospace text with Copy and a
 * Collapse/Expand toggle (Spec #93 preview actions).
 */
@Composable
internal fun PreviewCodePane(
    text: String,
    collapsed: Boolean,
    onToggleCollapse: () -> Unit,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Raw JSON",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onCopy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) { Text("Copy") }
                TextButton(
                    onClick = onToggleCollapse,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) { Text(if (collapsed) "Expand" else "Collapse") }
            }
            if (!collapsed) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                ) {
                    SelectionContainer {
                        Text(
                            text,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}
