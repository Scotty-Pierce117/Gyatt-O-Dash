package dev.gyattodash.app

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.gyattodash.decoder.Backgrounds
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.Thresholds
import kotlin.math.abs
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * The full-screen **Gauge editor** (issues #37, #60, #87, #146): one shared
 * surface for the dashboard edit session's **Attributes** entry and the
 * palette window's transient pre-place **Edit** copy.
 *
 * The surface is rendered in a full-screen modal [Dialog] window
 * (`usePlatformDefaultWidth = false`, `decorFitsSystemWindows = false`) so
 * TalkBack and keyboard focus stay inside the editor and never reach the
 * dashboard/palette controls underneath, while sharing the host's state and
 * composition. Its own content applies safe-drawing/side-cutout and IME insets,
 * keeps the pointer-blocking full-screen surface, and owns system Back through
 * the dialog's dismiss request (discarding any pending AI draft before exit).
 *
 * The top bar carries Back, the gauge title, **Edit with AI** (kept inline
 * when it fits, otherwise an overflow menu item with the same label), the
 * **Advanced mode** / **Basic mode** toggle (labelled with the destination
 * mode, sharing the overflow when it cannot fit) and Done. The editor always
 * opens in **Basic mode** (ADR 0012): only the core sections show and the
 * advanced Binding/Response controls stay hidden; switching to Advanced
 * reveals the full section set and keeps a surviving section or lands on top.
 * A persistent live preview pane renders the one effective working gauge
 * document - placement channel override, placement Gauge response preset
 * override, group thresholds/fade and per-placement state colours folded in
 * for display/prefill, with the member's group payload carrying per-boundary
 * jitter to the engine - on the test signal with compact 48 dp Play/Pause,
 * Restart and Step controls: portrait pins the preview above the scrolling
 * chips/sections, wide landscape splits sections and preview, and IME-open/
 * short heights shrink the preview pane while keeping the controls full-width
 * and reserving its wrapped 48 dp rows plus a visible preview box so controls
 * never clip and fields/Apply keep a usable scrollable area. The preview
 * controls stay disabled until the page's controls-ready handshake and reset
 * to the playing state on each mount/reload. The preview reloads after each
 * accepted Apply/write and immediately when a Gauge response preset is applied;
 * invalid in-progress field text leaves the last valid preview.
 *
 * A validated Edit with AI reply returns here as a pending draft normalized to
 * the edited gauge's identity and name. It shows in the preview and fields
 * under an Apply/Discard banner while section Apply/write controls are paused:
 * Apply commits one buffered undoable edit-session action (or updates the
 * palette transient draft), Discard drops it, top-bar Done commits then exits,
 * and Back discards then exits without applying.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GaugeEditorSurface(
    gauge: GaugeInfo,
    /** True when the gauge's document is a factory gauge (issue #68). */
    readOnly: Boolean = false,
    /**
     * True when the surface edits the palette window's transient pre-place copy
     * (issue #72): the edits land in the caller's copy only, so the factory
     * note, group membership and Save-to-palette sections do not apply.
     */
    transient: Boolean = false,
    binding: String?,
    /** The placement's channel_override, if any, for effective doc/prefill/pending display. */
    channelOverride: String? = null,
    preset: String?,
    /** The placement's motion preset override, if any, for effective doc/prefill/pending display. */
    presetOverride: String? = null,
    /** The gauge document's live facts; null when it has no document. */
    facts: GaugeEdits.Facts?,
    /** The placement's group facts; null when the dash document cannot be read. */
    group: GroupEdits.Section?,
    channels: List<ChannelEntry>,
    /** True when this placement resolves to a Baseline item to reset to. */
    canReset: Boolean,
    /** A refused gauge edit, in the store's words. */
    message: String?,
    /** Save to palette's own result, shown beside its button. */
    paletteMessage: String?,
    /** The working gauge document served to the live preview; null when unreadable. */
    previewDocument: String?,
    onDismiss: () -> Unit,
    onPickChannel: () -> Unit,
    onPreset: (String) -> Unit,
    onApply: (min: Double, max: Double, units: String?) -> Unit,
    onApplyThresholds: (Thresholds.Values, jitter: Double?, fadeMs: Double?) -> Unit,
    onApplyGroupThresholds: (
        groupId: String,
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fadeMs: Double?,
    ) -> Unit,
    onCreateGroup: (
        name: String,
        channel: String,
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fadeMs: Double?,
    ) -> Unit,
    onJoinGroup: (String) -> Unit,
    onLeaveGroup: () -> Unit,
    /**
     * One state colour write; `null` removes the override so the default
     * state look (or the group fallback) applies again.
     */
    onStateColour: (token: String, colour: String?) -> Unit,
    onApplyTypography: (GaugeEdits.Typography) -> Unit,
    onApplyLabelTypography: (GaugeEdits.LabelTypography) -> Unit,
    /** One validated analog/behavior control write (one buffered undoable action). */
    onAnalogEdit: (AnalogEditRequest) -> Unit,
    /** One pictogram state's art; null removes the state's image (fallback). */
    onSetPictogramImage: (state: String, image: Backgrounds.PreparedImage?) -> Unit,
    /** The single palette entry this gauge document came from, when one does. */
    paletteOrigin: GaugeLibrary.Entry?,
    /** Saves the tuned document: [overwrite] is the entry id or null for new. */
    onSaveToPalette: (name: String, overwrite: String?) -> Unit,
    onReset: () -> Unit,
    /** Applies a pending AI draft; null means committed, else the refusal message. */
    onApplyPendingDocument: (documentJson: String, chosenName: String?) -> String?,
    /** False while a dialog (the channel picker) above the editor owns Back itself. */
    backHandlerEnabled: Boolean = true,
    /** Clears the caller-owned refusal message (e.g. after a Group form Cancel). */
    onClearMessage: () -> Unit = {},
) {
    var pendingJson by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingName by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingGaugeId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingError by rememberSaveable { mutableStateOf<String?>(null) }
    val pending = remember(pendingJson, pendingName, pendingGaugeId) {
        val json = pendingJson
        val id = pendingGaugeId
        if (json != null && id != null) {
            PendingGaugeDraft(json, id, pendingName.orEmpty())
        } else {
            null
        }
    }
    fun clearPending() {
        pendingJson = null
        pendingName = null
        pendingGaugeId = null
        pendingError = null
    }
    val baseWorkingDocument = pending?.documentJson ?: previewDocument
    val effectiveStateColours = previewStateColours(group)
    val effectiveWorking = remember(
        baseWorkingDocument,
        channelOverride,
        presetOverride,
        group?.group,
        effectiveStateColours,
    ) {
        GaugeEditorPreview.derive(
            workingDocumentJson = baseWorkingDocument,
            channelOverride = channelOverride,
            motionPresetOverride = presetOverride,
            group = group?.group,
            stateColours = effectiveStateColours,
        )
    }
    val effectiveDocument = effectiveWorking?.documentJson
    val previewGroupJson = effectiveWorking?.previewGroupJson
    val workingGauge = remember(pending?.documentJson, gauge) {
        pending?.documentJson?.let { text ->
            listOf(text).gaugeInfo().values.firstOrNull()
        } ?: gauge
    }
    val workingFacts = remember(pending?.documentJson, facts) {
        if (pending == null) {
            facts
        } else {
            val parsed = runCatching {
                Json.parseToJsonElement(pending.documentJson).jsonObject
            }.getOrNull()
            parsed?.let(GaugeEdits::facts) ?: facts
        }
    }
    // Analog subgroup expansion lives for this gauge-editor visit only; mode
    // and section switches keep it, closing the editor discards it. No gauge id
    // key: a factory-gauge fork changes the working id mid-visit.
    val analogCollapsibleState = remember { AnalogCollapsibleState() }
    analogCollapsibleState.bindVisit(workingGauge.id, readOnly)
    val workingBinding = remember(pending?.documentJson, binding, channelOverride, workingGauge.channel) {
        if (pending == null) {
            binding
        } else {
            channelOverride?.trim()?.takeIf { it.isNotEmpty() } ?: workingGauge.channel
        }
    }
    val workingPreset = if (pending != null) {
        presetOverride?.trim()?.takeIf { it.isNotEmpty() } ?: workingGauge.motionPreset
    } else {
        preset
    }
    // Every opening starts in Basic mode (ADR 0012); the choice lives for this
    // editor visit only and is never persisted.
    var mode by rememberSaveable { mutableStateOf(GaugeEditorMode.Basic) }
    val layout = remember(workingGauge, readOnly, transient, mode) {
        GaugeEditorSections.forGauge(
            gauge = workingGauge,
            readOnly = readOnly,
            transient = transient,
            mode = mode,
        )
    }
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val authoringLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val returned = AuthoringReturn.parseResult(
            ok = result.resultCode == Activity.RESULT_OK,
            gaugeJson = result.data?.getStringExtra(AuthoringReturn.EXTRA_GAUGE_JSON),
            chosenName = result.data?.getStringExtra(AuthoringReturn.EXTRA_CHOSEN_NAME),
        )
        if (returned != null) {
            val draft = PendingGaugeDrafts.fromAuthoringResult(gauge.id, returned)
            if (draft != null) {
                pendingJson = draft.documentJson
                pendingName = draft.name
                pendingGaugeId = draft.gaugeId
                pendingError = null
            } else {
                pendingError = "The revised gauge document could not be read."
            }
        }
    }
    fun launchEditWithAi() {
        val document = effectiveDocument ?: return
        runCatching {
            authoringLauncher.launch(
                AuthoringActivity.intent(
                    context = context,
                    targetKind = ConversationTargetKind.GAUGE,
                    entryName = workingGauge.name,
                    currentDesignJson = document,
                    returnToEditor = true,
                ),
            )
        }.onFailure {
            pendingError = "There is no authoring window to open: ${it.message}"
        }
    }
    fun applyPending(): String? {
        val draft = pending ?: return null
        val error = onApplyPendingDocument(draft.documentJson, draft.name)
        if (error == null) clearPending() else pendingError = error
        return error
    }
    fun discardAndExit() {
        focusManager.clearFocus()
        when (pendingExitPlan(pending, done = false)) {
            is PendingExitPlan.DiscardThenExit -> clearPending()
            PendingExitPlan.ExitImmediately -> Unit
            is PendingExitPlan.ApplyThenExit -> Unit
        }
        onDismiss()
    }
    fun commitAndExit() {
        focusManager.clearFocus()
        when (pendingExitPlan(pending, done = true)) {
            PendingExitPlan.ExitImmediately -> onDismiss()
            is PendingExitPlan.DiscardThenExit -> {
                clearPending()
                onDismiss()
            }
            is PendingExitPlan.ApplyThenExit -> {
                if (applyPending() == null) onDismiss()
            }
        }
    }
    BackHandler(enabled = backHandlerEnabled) { discardAndExit() }

    val listState = rememberLazyListState()
    val chipListState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val sectionState = rememberSaveableStateHolder()
    val hasMissingDocument = workingFacts == null
    fun jumpToSection(section: GaugeEditorSection) {
        val target = GaugeEditorSections.itemIndexForSection(
            sections = layout.sections,
            hasMissingDocument = hasMissingDocument,
            showFactoryNotice = layout.showFactoryNotice,
            section = section,
        ) ?: return
        scope.launch { listState.animateScrollToItem(target) }
    }
    val activeSection by remember(layout.sections, listState) {
        derivedStateOf {
            GaugeEditorSections.activeSection(
                sections = layout.sections,
                visibleItems = listState.layoutInfo.visibleItemsInfo.map { it.key to it.offset },
                viewportStartOffset = listState.layoutInfo.viewportStartOffset,
                atEnd = !listState.canScrollForward && listState.canScrollBackward,
            ) ?: layout.sections.firstOrNull()
        }
    }
    // Mode switches keep the current section when the new mode still shows
    // it, otherwise the list lands on the top item (ADR 0012).
    var landOnTop by remember { mutableStateOf(false) }
    // Group create/cancel changes the Group item's height and removes its
    // focused field; keep the list anchored on the Group section instead of
    // letting the LazyColumn/scroll correction jump to the top (Binding).
    var pendingGroupAnchor by remember { mutableStateOf(false) }
    fun requestGroupAnchor() {
        pendingGroupAnchor = true
    }
    LaunchedEffect(pendingGroupAnchor, group) {
        if (!pendingGroupAnchor) return@LaunchedEffect
        val target = groupSectionAnchorIndex(layout, hasMissingDocument)
        if (target == null) {
            pendingGroupAnchor = false
            return@LaunchedEffect
        }
        listState.scrollToItem(target)
        pendingGroupAnchor = false
    }
    fun toggleMode() {
        focusManager.clearFocus()
        val next = if (mode == GaugeEditorMode.Basic) {
            GaugeEditorMode.Advanced
        } else {
            GaugeEditorMode.Basic
        }
        val nextSections = GaugeEditorSections.forGauge(
            gauge = workingGauge,
            readOnly = readOnly,
            transient = transient,
            mode = next,
        ).sections
        val landing = modeSwitchLandingSection(activeSection, nextSections)
        mode = next
        landOnTop = landing != activeSection
    }
    LaunchedEffect(mode, layout.sections) {
        if (landOnTop) {
            listState.scrollToItem(0)
            landOnTop = false
        }
    }
    var minText by rememberSaveable(workingFacts) { mutableStateOf(numberText(workingFacts?.min)) }
    var maxText by rememberSaveable(workingFacts) { mutableStateOf(numberText(workingFacts?.max)) }
    var unitsText by rememberSaveable(workingFacts) { mutableStateOf(workingFacts?.units.orEmpty()) }
    var localError by rememberSaveable(workingFacts) { mutableStateOf<String?>(null) }
    var responseLocalError by rememberSaveable(workingGauge.id) { mutableStateOf<String?>(null) }
    var messageSectionName by rememberSaveable { mutableStateOf<String?>(null) }
    fun markMessageSection(section: GaugeEditorSection) {
        messageSectionName = section.name
    }
    fun messageFor(section: GaugeEditorSection): String? =
        GaugeEditorSections.messageForSection(
            message = message,
            origin = messageSectionName?.let { name ->
                GaugeEditorSection.entries.firstOrNull { it.name == name }
            },
            section = section,
        )
    LaunchedEffect(message) {
        if (message == null) messageSectionName = null
    }
    var paletteChoice by rememberSaveable { mutableStateOf(false) }
    var paletteNameOpen by rememberSaveable { mutableStateOf(false) }
    var resetConfirm by rememberSaveable { mutableStateOf(false) }
    var sectionMenuOpen by remember { mutableStateOf(false) }
    fun openPaletteSave() {
        // Drop editing focus before a dialog opens so dismissing it never
        // restores focus to an off-screen field and scrolls the list back.
        focusManager.clearFocus()
        if (paletteOrigin != null) {
            paletteChoice = true
        } else {
            paletteNameOpen = true
        }
    }
    fun openResetConfirm() {
        focusManager.clearFocus()
        resetConfirm = true
    }

    fun apply() {
        rangeInputProblem(minText, maxText)?.let {
            localError = it
            return
        }
        val min = EditTransform.parse(minText)!!
        val max = EditTransform.parse(maxText)!!
        localError = null
        onApply(min, max, unitsText.trim().ifBlank { null })
    }

    // A full-screen modal Dialog gives the surface its own modal window for
    // TalkBack and keyboard focus traversal while keeping it in this composition
    // (state sharing). Back is routed through onDismissRequest so it discards a
    // pending AI draft and exits exactly like the top-bar Back handler.
    CompositionLocalProvider(LocalAnalogCollapsibleState provides analogCollapsibleState) {
    Dialog(
        onDismissRequest = {
            if (backHandlerEnabled) discardAndExit()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
    Surface(
        modifier = Modifier
            .fillMaxSize()
            // Swallow pointer events that miss the editor's own controls so no
            // stray tap/drag leaks past the modal surface.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Final).changes.forEach { it.consume() }
                    }
                }
            },
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
        ) {
            val editorLayout = gaugeEditorLayoutFor(
                widthDp = maxWidth.value,
                heightDp = maxHeight.value,
                imeVisible = rememberImeVisible(),
                fontScale = LocalDensity.current.fontScale,
                sectionTitle = activeSection?.title
                    ?: layout.sections.firstOrNull()?.title
                    ?: "Sections",
            )
            val compactChrome = editorLayout.compactChrome
            val navMode = sectionNavModeFor(compactChrome)
            val sectionNavInPreview = editorLayout.sectionNavInPreview
            val writesPaused = pending != null
            val fillerHeight = editorBottomFillerHeightDp(
                maxHeightDp = maxHeight.value,
                screenHeightDp = LocalConfiguration.current.screenHeightDp.toFloat(),
            ).dp
            val previewControlLink = remember { PreviewControlLink() }
            var previewControlUi by remember { mutableStateOf(previewControlsAwaitingReady()) }
            LaunchedEffect(effectiveDocument, previewGroupJson) {
                previewControlUi = previewControlsAwaitingReady()
            }
            fun sendPreviewControl(transition: PreviewControlTransition?) {
                if (transition == null) return
                previewControlUi = transition.ui
                previewControlLink.send(transition.action)
            }
            val chipCues by remember(chipListState) {
                derivedStateOf {
                    sectionChipCues(
                        canScrollBackward = chipListState.canScrollBackward,
                        canScrollForward = chipListState.canScrollForward,
                    )
                }
            }
            LaunchedEffect(activeSection, layout.sections, navMode, sectionNavInPreview) {
                if (!sectionNavInPreview &&
                    navMode == SectionNavMode.Chips &&
                    layout.sections.isNotEmpty()
                ) {
                    val index = layout.sections.indexOf(activeSection)
                    if (index >= 0 && index < layout.sections.size) {
                        chipListState.animateScrollToItem(index)
                    }
                }
            }
            val sectionMenuButton: @Composable () -> Unit = {
                if (sectionNavInPreview && layout.sections.isNotEmpty()) {
                    Box {
                        TextButton(
                            onClick = { sectionMenuOpen = true },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .widthIn(max = GAUGE_EDITOR_SECTION_MENU_MAX_WIDTH_DP.dp),
                            contentPadding = PaddingValues(
                                horizontal = GAUGE_EDITOR_CONTROL_COMPACT_HORIZONTAL_PADDING_DP.dp,
                                vertical = 8.dp,
                            ),
                        ) {
                            Text(
                                activeSection?.title ?: "Sections",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                Icons.Filled.KeyboardArrowDown,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = sectionMenuOpen,
                            onDismissRequest = { sectionMenuOpen = false },
                        ) {
                            layout.sections.forEach { section ->
                                DropdownMenuItem(
                                    text = { Text(section.title) },
                                    onClick = {
                                        sectionMenuOpen = false
                                        jumpToSection(section)
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                }
            }
            val previewPane: @Composable (Modifier) -> Unit = { paneModifier ->
                GaugeEditorPreviewPane(
                    documentJson = effectiveDocument,
                    previewGroupJson = previewGroupJson,
                    modifier = paneModifier,
                    compact = editorLayout.compactPreview,
                    controlsMaxHeightDp = editorLayout.previewControlsHeightDp,
                    controlUi = previewControlUi,
                    onPlayPause = {
                        sendPreviewControl(
                            previewControlTap(
                                previewControlUi,
                                if (previewControlUi.playing) {
                                    PreviewControlAction.Pause
                                } else {
                                    PreviewControlAction.Play
                                },
                            ),
                        )
                    },
                    onRestart = {
                        sendPreviewControl(previewControlTap(previewControlUi, PreviewControlAction.Restart))
                    },
                    onStep = {
                        sendPreviewControl(previewControlTap(previewControlUi, PreviewControlAction.Step))
                    },
                    onControlsReset = { previewControlUi = previewControlsAwaitingReady() },
                    onControlsReady = { previewControlUi = previewControlsOnReady() },
                    sectionMenu = if (sectionNavInPreview) sectionMenuButton else null,
                    controlLink = previewControlLink,
                )
            }
            val chipsAndSections: @Composable (Modifier) -> Unit = { paneModifier ->
                Column(modifier = paneModifier.verticalDragScrollsList(listState)) {
                    if (!sectionNavInPreview &&
                        navMode == SectionNavMode.Chips &&
                        layout.sections.isNotEmpty()
                    ) {
                        // Non-covering overflow cues (G-06): the chip strip is
                        // weighted between two fixed side slots that only draw a
                        // chevron when the list can scroll in that direction, so a
                        // cue never paints over a chip label.
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier.width(28.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (chipCues.back) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                        contentDescription = "Previous sections",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            LazyRow(
                                state = chipListState,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                layout.sections.forEach { section ->
                                    item(key = "chip:${section.name}") {
                                        FilterChip(
                                            selected = activeSection == section,
                                            onClick = { jumpToSection(section) },
                                            label = { Text(section.chipTitle) },
                                        )
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier.width(28.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (chipCues.forward) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = "More sections",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                    if (layout.sections.isNotEmpty()) {
                        // The pinned current-section title bar lives outside the
                        // LazyColumn: Compose's stickyHeader mis-selects the header
                        // from a focused, pinned item and shows a stale title after
                        // section jumps; activeSection drives this bar directly.
                        GaugeEditorSectionHeader(
                            title = activeSection?.title
                                ?: layout.sections.firstOrNull()?.title
                                ?: "Sections",
                            active = true,
                        )
                    }
                    val listPlan = GaugeEditorSections.listItems(
                        sections = layout.sections,
                        hasMissingDocument = hasMissingDocument,
                        showFactoryNotice = layout.showFactoryNotice,
                        basicEmpty = layout.basicEmpty,
                    )
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentPadding = PaddingValues(bottom = 28.dp),
                    ) {
                        listPlan.forEach { entry ->
                            when (entry) {
                                GaugeEditorListItem.MissingDocument -> item(key = entry.key) {
                                    MissingDocumentNotice()
                                }

                                GaugeEditorListItem.FactoryNotice -> item(key = entry.key) {
                                    FactoryGaugeNotice()
                                }

                                GaugeEditorListItem.BasicEmptyNote -> item(key = entry.key) {
                                    BasicEmptyBody(
                                        paletteActions = layout.paletteActions,
                                        paletteOrigin = paletteOrigin,
                                        paletteMessage = paletteMessage,
                                        paletteEnabled = !writesPaused && workingFacts != null,
                                        canReset = canReset,
                                        resetEnabled = !writesPaused,
                                        onRequestSave = ::openPaletteSave,
                                        onReset = ::openResetConfirm,
                                    )
                                }

                                is GaugeEditorListItem.Content -> item(key = entry.key) {
                                    val section = entry.section
                                    sectionState.SaveableStateProvider(section.name) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 20.dp)
                                                .padding(top = 12.dp, bottom = 20.dp),
                                        ) {
                                            when (section) {
                                                GaugeEditorSection.Binding -> {
                                                    Surface(
                                                        onClick = {
                                                            if (!writesPaused) {
                                                                markMessageSection(GaugeEditorSection.Binding)
                                                                focusManager.clearFocus()
                                                                onPickChannel()
                                                            }
                                                        },
                                                        enabled = !writesPaused,
                                                        modifier = Modifier.fillMaxWidth(),
                                                        shape = MaterialTheme.shapes.medium,
                                                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                                    ) {
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .heightIn(min = 56.dp)
                                                                .padding(horizontal = 14.dp, vertical = 8.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                        ) {
                                                            Column(modifier = Modifier.weight(1f)) {
                                                                Text(
                                                                    "Channel",
                                                                    style = MaterialTheme.typography.labelMedium,
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                )
                                                                Text(
                                                                    workingBinding ?: "Unbound",
                                                                    style = MaterialTheme.typography.bodyLarge,
                                                                )
                                                            }
                                                            Text(
                                                                "Choose",
                                                                style = MaterialTheme.typography.labelLarge,
                                                                color = MaterialTheme.colorScheme.primary,
                                                            )
                                                        }
                                                    }

                                                    if (workingFacts != null) {
                                                        Spacer(Modifier.height(12.dp))
                                                        LabelWithInfo(
                                                            label = "Display range",
                                                            detail = "The scale every placement of this " +
                                                                "gauge is drawn against.",
                                                        )
                                                        Spacer(Modifier.height(4.dp))
                                                        AdaptiveFieldPair(
                                                            first = { fieldModifier ->
                                                                NumericField(
                                                                    value = minText,
                                                                    onValueChange = {
                                                                        minText = it
                                                                        localError = null
                                                                    },
                                                                    label = "Min",
                                                                    modifier = fieldModifier,
                                                                    isError = localError != null,
                                                                    allowNegative = true,
                                                                )
                                                            },
                                                            second = { fieldModifier ->
                                                                NumericField(
                                                                    value = maxText,
                                                                    onValueChange = {
                                                                        maxText = it
                                                                        localError = null
                                                                    },
                                                                    label = "Max",
                                                                    modifier = fieldModifier,
                                                                    isError = localError != null,
                                                                    allowNegative = true,
                                                                )
                                                            },
                                                        )

                                                        Spacer(Modifier.height(8.dp))
                                                        OutlinedTextField(
                                                            value = unitsText,
                                                            onValueChange = {
                                                                unitsText = it
                                                                localError = null
                                                            },
                                                            modifier = Modifier.fillMaxWidth(),
                                                            singleLine = true,
                                                            label = { Text("Units") },
                                                            placeholder = { Text("e.g. rpm") },
                                                            supportingText = {
                                                                Text("Blank leaves the face without a suffix.")
                                                            },
                                                        )

                                                        Spacer(Modifier.height(8.dp))
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            horizontalArrangement = Arrangement.End,
                                                        ) {
                                                            Button(
                                                                onClick = {
                                                                    markMessageSection(GaugeEditorSection.Binding)
                                                                    apply()
                                                                },
                                                                enabled = !writesPaused,
                                                                modifier = Modifier.heightIn(min = 48.dp),
                                                            ) {
                                                                Text("Apply range and units")
                                                            }
                                                        }

                                                        // Value transform is an Advanced control (ADR 0012).
                                                        if (mode == GaugeEditorMode.Advanced) {
                                                            BindingValueTransformControls(
                                                                gaugeId = workingGauge.id,
                                                                behavior = workingFacts.analog.behavior,
                                                                enabled = !writesPaused,
                                                                onInvalid = { localError = it },
                                                                onEdit = { request ->
                                                                    markMessageSection(GaugeEditorSection.Binding)
                                                                    onAnalogEdit(request)
                                                                },
                                                            )
                                                        }

                                                        EditorMessage(
                                                            text = localError ?: messageFor(GaugeEditorSection.Binding),
                                                        )
                                                    }
                                                }

                                                GaugeEditorSection.GaugeResponse -> {
                                                    FlowRow(
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        MOTION_PRESETS.forEach { choice ->
                                                            FilterChip(
                                                                selected = choice.id == workingPreset,
                                                                onClick = {
                                                                    markMessageSection(GaugeEditorSection.GaugeResponse)
                                                                    onPreset(choice.id)
                                                                },
                                                                enabled = !writesPaused,
                                                                label = { Text(choice.label) },
                                                            )
                                                        }
                                                    }
                                                    val detail = MOTION_PRESETS
                                                        .firstOrNull { it.id == workingPreset }?.detail
                                                    if (workingPreset != null && detail == null) {
                                                        Spacer(Modifier.height(8.dp))
                                                        Text(
                                                            "Custom preset: $workingPreset",
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    } else if (detail != null) {
                                                        Spacer(Modifier.height(8.dp))
                                                        Text(
                                                            detail,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                    // Motion primitives are Advanced controls (ADR 0012).
                                                    if (mode == GaugeEditorMode.Advanced) {
                                                        workingFacts?.let { facts ->
                                                            GaugeResponsePrimitivesControls(
                                                                gaugeId = workingGauge.id,
                                                                motion = facts.analog.motion,
                                                                enabled = !writesPaused,
                                                                onInvalid = { responseLocalError = it },
                                                                onEdit = { request ->
                                                                    markMessageSection(GaugeEditorSection.GaugeResponse)
                                                                    onAnalogEdit(request)
                                                                },
                                                            )
                                                        }
                                                    }
                                                    EditorMessage(
                                                        text = responseLocalError ?: messageFor(GaugeEditorSection.GaugeResponse),
                                                    )
                                                }

                                                GaugeEditorSection.Thresholds -> ThresholdsSection(
                                                    facts = workingFacts,
                                                    group = group?.group,
                                                    message = messageFor(GaugeEditorSection.Thresholds),
                                                    writesPaused = writesPaused,
                                                    onApplyThresholds = { thresholds, jitter, fade ->
                                                        markMessageSection(GaugeEditorSection.Thresholds)
                                                        onApplyThresholds(thresholds, jitter, fade)
                                                    },
                                                    onApplyGroupThresholds = { groupId, thresholds, jitter, fade ->
                                                        markMessageSection(GaugeEditorSection.Thresholds)
                                                        onApplyGroupThresholds(groupId, thresholds, jitter, fade)
                                                    },
                                                )

                                                GaugeEditorSection.Group -> GroupSection(
                                                    gaugeName = workingGauge.name,
                                                    binding = workingBinding,
                                                    facts = workingFacts,
                                                    group = group,
                                                    channels = channels,
                                                    message = messageFor(GaugeEditorSection.Group),
                                                    writesPaused = writesPaused,
                                                    onCreateGroup = { name, channel, thresholds, jitter, fade ->
                                                        markMessageSection(GaugeEditorSection.Group)
                                                        requestGroupAnchor()
                                                        onCreateGroup(name, channel, thresholds, jitter, fade)
                                                    },
                                                    onJoinGroup = { groupId ->
                                                        markMessageSection(GaugeEditorSection.Group)
                                                        requestGroupAnchor()
                                                        onJoinGroup(groupId)
                                                    },
                                                    onLeaveGroup = {
                                                        markMessageSection(GaugeEditorSection.Group)
                                                        requestGroupAnchor()
                                                        onLeaveGroup()
                                                    },
                                                    onClearMessage = {
                                                        onClearMessage()
                                                        markMessageSection(GaugeEditorSection.Group)
                                                    },
                                                    onGroupLayoutChange = ::requestGroupAnchor,
                                                )

                                                GaugeEditorSection.StateColours -> StateColoursSection(
                                                    group = group,
                                                    facts = workingFacts,
                                                    palette = workingFacts?.palette.orEmpty(),
                                                    message = messageFor(GaugeEditorSection.StateColours),
                                                    writesPaused = writesPaused,
                                                    onStateColour = { token, colour ->
                                                        markMessageSection(GaugeEditorSection.StateColours)
                                                        onStateColour(token, colour)
                                                    },
                                                )

                                                GaugeEditorSection.Geometry,
                                                GaugeEditorSection.FaceAndBezel,
                                                GaugeEditorSection.ScaleAndTicks,
                                                GaugeEditorSection.LabelsAndText,
                                                GaugeEditorSection.ZonesAndMarkers,
                                                GaugeEditorSection.NeedleAndIndicator -> {
                                                    val facts = workingFacts
                                                    if (facts != null) {
                                                        AnalogSectionHost(
                                                            section = section,
                                                            gaugeId = workingGauge.id,
                                                            facts = facts,
                                                            message = messageFor(section),
                                                            writesPaused = writesPaused,
                                                            onEdit = { request ->
                                                                markMessageSection(section)
                                                                onAnalogEdit(request)
                                                            },
                                                        )
                                                    }
                                                }

                                                GaugeEditorSection.Typography -> TypographySection(
                                                    facts = workingFacts,
                                                    message = messageFor(GaugeEditorSection.Typography),
                                                    writesPaused = writesPaused,
                                                    onApply = { typography ->
                                                        markMessageSection(GaugeEditorSection.Typography)
                                                        onApplyTypography(typography)
                                                    },
                                                )

                                                GaugeEditorSection.LabelTypography -> LabelTypographySection(
                                                    facts = workingFacts,
                                                    message = messageFor(GaugeEditorSection.LabelTypography),
                                                    writesPaused = writesPaused,
                                                    onApply = { label ->
                                                        markMessageSection(GaugeEditorSection.LabelTypography)
                                                        onApplyLabelTypography(label)
                                                    },
                                                )

                                                GaugeEditorSection.PictogramArt -> PictogramArtSection(
                                                    facts = workingFacts,
                                                    message = messageFor(GaugeEditorSection.PictogramArt),
                                                    writesPaused = writesPaused,
                                                    onSetImage = { state, image ->
                                                        markMessageSection(GaugeEditorSection.PictogramArt)
                                                        onSetPictogramImage(state, image)
                                                    },
                                                )

                                                GaugeEditorSection.Palette -> {
                                                    PaletteActions(
                                                        paletteOrigin = paletteOrigin,
                                                        paletteMessage = paletteMessage,
                                                        paletteEnabled = !writesPaused && workingFacts != null,
                                                        canReset = canReset,
                                                        resetEnabled = !writesPaused,
                                                        onSave = ::openPaletteSave,
                                                        onReset = ::openResetConfirm,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                GaugeEditorListItem.BottomFiller -> item(key = entry.key) {
                                    Spacer(
                                        Modifier
                                            .fillMaxWidth()
                                            .height(fillerHeight),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Column(modifier = Modifier.fillMaxSize()) {
                GaugeEditorTopBar(
                    gaugeName = workingGauge.name,
                    transient = transient,
                    readOnly = readOnly,
                    canReset = canReset,
                    showFactoryNotice = layout.showFactoryNotice,
                    compact = compactChrome,
                    editWithAiInOverflow = editorLayout.editWithAiInOverflow,
                    editWithAiEnabled = effectiveDocument != null,
                    mode = mode,
                    onToggleMode = { toggleMode() },
                    onBack = { discardAndExit() },
                    onEditWithAi = { launchEditWithAi() },
                    onDone = { commitAndExit() },
                )
                pending?.let { draft ->
                    PendingDraftBanner(
                        name = draft.name,
                        message = pendingError,
                        onApply = { applyPending() },
                        onDiscard = { clearPending() },
                    )
                }
                if (pending == null && pendingError != null) {
                    Text(
                        pendingError.orEmpty(),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                when (editorLayout.arrangement) {
                    GaugeEditorArrangement.Split -> Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        chipsAndSections(
                            Modifier
                                .weight(1f - editorLayout.previewWeight)
                                .fillMaxHeight(),
                        )
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.outlineVariant),
                        )
                        previewPane(
                            Modifier
                                .weight(editorLayout.previewWeight)
                                .fillMaxHeight()
                                .padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                        )
                    }

                    GaugeEditorArrangement.Stacked -> Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        previewPane(
                            Modifier
                                .fillMaxWidth()
                                .height(editorLayout.previewHeightDp.dp)
                                .padding(horizontal = 12.dp)
                                .padding(top = 4.dp, bottom = 4.dp),
                        )
                        chipsAndSections(
                            Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                    }
                }
            }
        }
    }

    // Save to palette: a gauge saved from a library entry offers Replace, Save
    // as new or Cancel; every other gauge goes straight to the name dialog.
    if (paletteChoice) {
        val origin = paletteOrigin
        AlertDialog(
            onDismissRequest = { paletteChoice = false },
            title = { Text("Save to palette") },
            text = {
                DialogTextColumn {
                    Text(
                        "Replace the palette entry \"${origin?.name.orEmpty()}\", or save " +
                            "this tuning as a new entry?",
                    )
                }
            },
            confirmButton = {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(onClick = { paletteChoice = false }) { Text("Cancel") }
                    TextButton(
                        onClick = {
                            paletteChoice = false
                            paletteNameOpen = true
                        },
                    ) { Text("Save as new") }
                    TextButton(
                        onClick = {
                            paletteChoice = false
                            onSaveToPalette(origin?.name.orEmpty(), origin?.id)
                        },
                    ) { Text("Replace") }
                }
            },
        )
    }
    if (paletteNameOpen) {
        GaugeNameDialog(
            title = "Save to palette",
            confirmLabel = "Save",
            current = paletteOrigin?.name ?: workingGauge.name,
            onDismiss = {
                paletteNameOpen = false
            },
            onConfirm = { name ->
                paletteNameOpen = false
                onSaveToPalette(name, null)
            },
        )
    }
    if (resetConfirm) {
        AlertDialog(
            onDismissRequest = { resetConfirm = false },
            title = { Text("Reset to Baseline?") },
            text = {
                DialogTextColumn {
                    Text(RESET_PLACEMENT_DIALOG_COPY)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        resetConfirm = false
                        onReset()
                    },
                ) { Text("Reset") }
            },
            dismissButton = {
                TextButton(onClick = { resetConfirm = false }) { Text("Cancel") }
            },
        )
    }
        }
    }
    }
}

internal const val RANGE_NEEDS_BOTH = "A range needs both a minimum and a maximum."
internal const val RANGE_MIN_NOT_NUMBER = "The minimum must be a number."
internal const val RANGE_MAX_NOT_NUMBER = "The maximum must be a number."
internal const val RANGE_BOTH_NOT_NUMBERS = "The minimum and maximum must be numbers."

/** Reset dialog fact: placement-level reset, not the shared gauge document. */
internal const val RESET_PLACEMENT_DIALOG_COPY =
    "This placement returns to the Baseline's layout, channel binding and placement overrides. " +
        "Shared gauge tuning edits stay."

/** Shown if Reset is invoked on a placement that has no Baseline item. */
internal const val RESET_PLACEMENT_UNAVAILABLE =
    "This placement has no Baseline item to reset to."

/**
 * The scrolling list's trailing filler: sized from the larger of the current
 * viewport and the stable screen height, so an open IME (which shrinks the
 * dialog's max height) cannot shorten the list and clamp the scroll back from
 * the Palette section to an earlier section.
 */
internal fun editorBottomFillerHeightDp(maxHeightDp: Float, screenHeightDp: Float): Float =
    maxOf(maxHeightDp, screenHeightDp) * 0.75f

/** Blank inputs need both fields; non-blank unparsable inputs get a numeric error. */
internal fun rangeInputProblem(minText: String, maxText: String): String? {
    if (minText.isBlank() || maxText.isBlank()) return RANGE_NEEDS_BOTH
    val min = EditTransform.parse(minText)
    val max = EditTransform.parse(maxText)
    return when {
        min == null && max == null -> RANGE_BOTH_NOT_NUMBERS
        min == null -> RANGE_MIN_NOT_NUMBER
        max == null -> RANGE_MAX_NOT_NUMBER
        else -> null
    }
}

/** The LazyColumn index of the Group section, the anchor for group form/write changes. */
internal fun groupSectionAnchorIndex(
    layout: GaugeEditorLayout,
    hasMissingDocument: Boolean,
): Int? = GaugeEditorSections.itemIndexForSection(
    sections = layout.sections,
    hasMissingDocument = hasMissingDocument,
    showFactoryNotice = layout.showFactoryNotice,
    section = GaugeEditorSection.Group,
)

/**
 * Lets a vertical drag that starts on a pinned strip (chips row, section
 * title bar) scroll the section list below it. Horizontal drags stay with the
 * chip strip, taps stay with its chips, and drags a child already consumed
 * (the list itself, a scrollable control group) are left alone.
 */
private fun Modifier.verticalDragScrollsList(state: LazyListState): Modifier =
    pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pointerId = down.id
            var totalY = 0f
            var totalX = 0f
            var dragging = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                if (!change.pressed) break
                val delta = change.positionChange()
                if (!dragging) {
                    if (change.isConsumed) break
                    totalY += delta.y
                    totalX += delta.x
                    if (abs(totalY) > viewConfiguration.touchSlop && abs(totalY) > abs(totalX)) {
                        dragging = true
                        state.dispatchRawDelta(-totalY)
                        change.consume()
                    }
                } else {
                    state.dispatchRawDelta(-delta.y)
                    change.consume()
                }
            }
        }
    }

@Composable
private fun PaletteActions(
    paletteOrigin: GaugeLibrary.Entry?,
    paletteMessage: String?,
    paletteEnabled: Boolean,
    canReset: Boolean,
    resetEnabled: Boolean,
    onSave: () -> Unit,
    onReset: () -> Unit,
) {
    CaptionWithInfo(
        text = "Saves this tuned gauge to Your gauges.",
        title = "Save to palette",
        detail = "Stores thresholds, art, typography and " +
            "colours as a palette entry, ready to add to " +
            "any dashboard.",
    )
    Spacer(Modifier.height(4.dp))
    Button(
        onClick = onSave,
        enabled = paletteEnabled,
        modifier = Modifier.heightIn(min = 48.dp),
    ) { Text("Save to palette") }
    paletteMessage?.let {
        Spacer(Modifier.height(4.dp))
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (canReset) {
        Spacer(Modifier.height(12.dp))
        TextButton(
            onClick = onReset,
            enabled = resetEnabled,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text("Reset this placement to the Baseline")
        }
    }
}

/**
 * Basic mode for a gauge type with no core sections (a label): one concise
 * note and the Palette actions when available, with no section chips or title
 * bar (ADR 0012).
 */
@Composable
private fun BasicEmptyBody(
    paletteActions: Boolean,
    paletteOrigin: GaugeLibrary.Entry?,
    paletteMessage: String?,
    paletteEnabled: Boolean,
    canReset: Boolean,
    resetEnabled: Boolean,
    onRequestSave: () -> Unit,
    onReset: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 12.dp, bottom = 20.dp),
    ) {
        Text(
            "No basic settings for this gauge. Look and feel is in Advanced.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (paletteActions) {
            Spacer(Modifier.height(16.dp))
            PaletteActions(
                paletteOrigin = paletteOrigin,
                paletteMessage = paletteMessage,
                paletteEnabled = paletteEnabled,
                canReset = canReset,
                resetEnabled = resetEnabled,
                onSave = onRequestSave,
                onReset = onReset,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GaugeEditorTopBar(
    gaugeName: String,
    transient: Boolean,
    readOnly: Boolean,
    canReset: Boolean,
    showFactoryNotice: Boolean,
    compact: Boolean,
    editWithAiInOverflow: Boolean,
    editWithAiEnabled: Boolean,
    mode: GaugeEditorMode,
    onToggleMode: () -> Unit,
    onBack: () -> Unit,
    onEditWithAi: () -> Unit,
    onDone: () -> Unit,
) {
    var overflowOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                modifier = Modifier.size(22.dp),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp),
        ) {
            Text(
                gaugeName,
                style = if (compact) {
                    MaterialTheme.typography.titleLarge
                } else {
                    MaterialTheme.typography.headlineSmall
                },
                maxLines = if (compact) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!compact) {
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        transient -> "Copy only — applies when placed."
                        readOnly -> "Factory gauge"
                        canReset -> "Saves to the dashboard · Baseline unchanged."
                        else -> "Saves to the dashboard."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (showFactoryNotice) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (editWithAiInOverflow) {
            Box {
                IconButton(
                    onClick = { overflowOpen = true },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = "Gauge editor actions",
                    )
                }
                DropdownMenu(
                    expanded = overflowOpen,
                    onDismissRequest = { overflowOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Edit with AI") },
                        leadingIcon = {
                            Icon(
                                painterResource(R.drawable.ic_auto_awesome),
                                contentDescription = null,
                            )
                        },
                        enabled = editWithAiEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                        onClick = {
                            overflowOpen = false
                            onEditWithAi()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(gaugeEditorModeActionLabel(mode)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        onClick = {
                            overflowOpen = false
                            onToggleMode()
                        },
                    )
                }
            }
        } else {
            TextButton(
                onClick = onEditWithAi,
                enabled = editWithAiEnabled,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_auto_awesome),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("Edit with AI")
            }
            TextButton(
                onClick = onToggleMode,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(gaugeEditorModeActionLabel(mode))
            }
        }
        TextButton(
            onClick = onDone,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text("Done")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PendingDraftBanner(
    name: String,
    message: String?,
    onApply: () -> Unit,
    onDiscard: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                "AI revision${if (name.isNotBlank()) " \"$name\"" else ""} ready — apply or discard.",
                style = MaterialTheme.typography.bodyMedium,
            )
            message?.let { error ->
                Spacer(Modifier.height(4.dp))
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(4.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    onClick = onDiscard,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Discard") }
                Button(
                    onClick = onApply,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Apply") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GaugeEditorPreviewPane(
    documentJson: String?,
    previewGroupJson: String?,
    modifier: Modifier,
    compact: Boolean,
    controlsMaxHeightDp: Float,
    controlUi: PreviewControlUi,
    onPlayPause: () -> Unit,
    onRestart: () -> Unit,
    onStep: () -> Unit,
    onControlsReset: () -> Unit,
    onControlsReady: () -> Unit,
    sectionMenu: (@Composable () -> Unit)?,
    controlLink: PreviewControlLink,
) {
    val controls: @Composable () -> Unit = {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(
                if (compact) {
                    GAUGE_EDITOR_CONTROL_COMPACT_SPACING_DP.dp
                } else {
                    GAUGE_EDITOR_CONTROL_SPACING_DP.dp
                },
            ),
            verticalArrangement = Arrangement.spacedBy(GAUGE_EDITOR_CONTROL_ROW_GAP_DP.dp),
        ) {
            PreviewControlButton(
                label = controlUi.playPauseLabel,
                iconRes = if (controlUi.playing) R.drawable.ic_pause else R.drawable.ic_play,
                enabled = controlUi.ready,
                compact = compact,
                onClick = onPlayPause,
            )
            PreviewControlButton(
                label = "Restart",
                iconRes = R.drawable.ic_refresh,
                enabled = controlUi.ready,
                compact = compact,
                onClick = onRestart,
            )
            PreviewControlButton(
                label = "Step",
                iconRes = R.drawable.ic_step,
                enabled = controlUi.ready,
                compact = compact,
                onClick = onStep,
            )
            sectionMenu?.invoke()
        }
    }
    val previewBox: @Composable (Modifier) -> Unit = { boxModifier ->
        Surface(
            modifier = boxModifier,
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
        ) {
            if (documentJson == null) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "No readable gauge document.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                PreviewGaugeSurface(
                    gaugeJson = documentJson,
                    modifier = Modifier.fillMaxSize(),
                    reloadOnChange = true,
                    testSignalControls = true,
                    groupOverrides = true,
                    previewGroupJson = previewGroupJson,
                    controlLink = controlLink,
                    onControlsReset = onControlsReset,
                    onControlsReady = onControlsReady,
                )
            }
        }
    }
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (compact) 4.dp else 8.dp),
        ) {
            previewBox(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
            Spacer(Modifier.height(if (compact) 2.dp else 6.dp))
            // The model reserves the wrapped rows; the scroll is a safety net
            // so a measured row that grows at extreme font scales never clips.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = controlsMaxHeightDp.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                controls()
            }
        }
    }
}

@Composable
private fun PreviewControlButton(
    label: String,
    iconRes: Int,
    enabled: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(
            horizontal = if (compact) {
                GAUGE_EDITOR_CONTROL_COMPACT_HORIZONTAL_PADDING_DP.dp
            } else {
                GAUGE_EDITOR_CONTROL_HORIZONTAL_PADDING_DP.dp
            },
            vertical = 8.dp,
        ),
    ) {
        Icon(
            painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(label, maxLines = 1)
    }
}
