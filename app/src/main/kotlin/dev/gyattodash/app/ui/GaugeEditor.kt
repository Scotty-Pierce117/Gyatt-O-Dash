package dev.gyattodash.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.Backgrounds
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.StateColours
import dev.gyattodash.decoder.Thresholds
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** The authored facts the editor needs, read once from the bundle's gauges. */
internal data class GaugeInfo(
    val id: String,
    val name: String,
    val channel: String?,
    val units: String?,
    val motionPreset: String?,
    /** The renderer id; the family decides which editor sections exist. */
    val rendererId: String? = null,
) {
    /** The readout family (`digital-readout`) has editable typography (issue #60, stage 3). */
    val isReadout: Boolean get() = rendererId == "digital-readout"

    /** A `label` authors its own text + typography and binds nothing (issue #64). */
    val isLabel: Boolean get() = rendererId == "label"

    /** A `pictogram` is the five-state threshold-art instrument (issue #64). */
    val isPictogram: Boolean get() = rendererId == "pictogram"
}

private val gaugeJson = Json { ignoreUnknownKeys = true }

internal fun Bundle.gaugeInfo(): Map<String, GaugeInfo> = gaugesJson.gaugeInfo()

/**
 * The gauge documents' authored facts, keyed by id. Callers hand the session's
 * whole buffer as well as the bundle's committed documents (issue #65): the
 * bundle cannot know a gauge the buffer just added, and the editor must.
 */
internal fun List<String>.gaugeInfo(): Map<String, GaugeInfo> = mapNotNull { text ->
    val root = runCatching { gaugeJson.parseToJsonElement(text).jsonObject }.getOrNull()
        ?: return@mapNotNull null
    val id = root.string("id") ?: return@mapNotNull null
    val data = root["data"] as? JsonObject
    GaugeInfo(
        id = id,
        name = root.string("name") ?: id,
        channel = data?.string("channel"),
        units = data?.string("units"),
        motionPreset = (root["motion"] as? JsonObject)?.string("preset"),
        rendererId = (root["renderer"] as? JsonObject)?.string("id"),
    )
}.associateBy { it.id }

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

/** The six presets gauge-core ships, with the specs written out for the editor. */
internal data class MotionPresetChoice(
    val id: String,
    val label: String,
    val detail: String,
)

internal val MOTION_PRESETS = listOf(
    MotionPresetChoice("instant", "Instant", "snaps to each sample"),
    MotionPresetChoice("responsive", "Responsive", "EMA τ45 ms"),
    MotionPresetChoice("smooth", "Smooth", "EMA τ160 ms"),
    MotionPresetChoice("analog", "Analog", "spring 300 / 0.9 / fall 0.7"),
    MotionPresetChoice("heavy", "Heavy", "spring 90 / 1.0 / fall 0.8"),
    MotionPresetChoice("racing", "Racing", "spring 900 / 0.55 / fall 0.5"),
)

/**
 * The gauge editor (issues #37, #45, #60, #87): one full-height Material 3
 * sheet for the facts an instance's gauge is authored by.
 *
 * It replaces the tap-tap properties sheet that used to answer the second tap:
 * holding a gauge's **body** in edit mode opens it, the platform long-press's
 * own confirmation (a `LONG_PRESS` haptic) marking the open. A tap still only
 * selects, and a hold on a **corner handle** still cycles the resize aspect
 * mode — the two long-presses are distinct hit targets, so neither steals the
 * other's press.
 *
 * The header and jump-chip row stay fixed; the body is a LazyColumn with a
 * sticky header per section. Section drafts live in `rememberSaveable` inside
 * a per-section saveable-state holder, so scrolling, jumping or a recreation
 * never loses in-progress field text. [GaugeEditorSections] decides the
 * ordered sections for the renderer family, factory copy, transient copy and
 * group membership; the same layout drives section visibility and the
 * read-only thresholds view so the tested model is authoritative:
 * - **Binding**: the channel picker, display range and units;
 * - **Gauge response**: the six motion presets;
 * - **Thresholds**: a standalone gauge's four boundaries, zone jitter and fade,
 *   or a group member's read-only view;
 * - **Group**: create around this gauge, join, leave, open the group editor;
 * - **State colours**: the five states (base palette or member overrides);
 * - **Typography** / **Label typography**: the readout's or label's fields;
 * - **Pictogram art**: the pictogram's per-state images;
 * - **Palette**: Save to palette and Reset this placement to the Baseline.
 *
 * Every write goes through the store's atomic document path: the channel is the
 * instance's `channel_override` in the dash document, the range/units, a
 * standalone gauge's thresholds and the readout typography are the gauge
 * document's facts, and groups, membership and member colours are dash-document
 * facts. All of them are binding facts, so the host rebuilds the gauge they
 * change.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun GaugeEditorSheet(
    gauge: GaugeInfo,
    /** True when the gauge's document is a factory gauge (issue #68). */
    readOnly: Boolean = false,
    /**
     * True when the sheet edits the palette window's transient pre-place copy
     * (issue #72): the edits land in the caller's copy only, so the factory
     * note, group membership and Save-to-palette sections do not apply.
     */
    transient: Boolean = false,
    binding: String?,
    preset: String?,
    /** The gauge document's live facts; null when it has no document. */
    facts: GaugeEdits.Facts?,
    /** The placement's group facts; null when the dash document cannot be read. */
    group: GroupEdits.Section?,
    channels: List<ChannelEntry>,
    /** False on a from-scratch dashboard: it has no Baseline to reset to. */
    canReset: Boolean,
    /** A refused gauge edit, in the store's words. */
    message: String?,
    /** Save to palette's own result, shown beside its button. */
    paletteMessage: String?,
    onDismiss: () -> Unit,
    onPickChannel: () -> Unit,
    onPreset: (String) -> Unit,
    onApply: (min: Double, max: Double, units: String?) -> Unit,
    onApplyThresholds: (Thresholds.Values, jitter: Double?, fadeMs: Double?) -> Unit,
    onCreateGroup: (
        name: String,
        channel: String,
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fadeMs: Double?,
    ) -> Unit,
    onJoinGroup: (String) -> Unit,
    onLeaveGroup: () -> Unit,
    onEditGroup: () -> Unit,
    /**
     * One state colour write; `null` removes the override so the default
     * state look (or the group fallback) applies again.
     */
    onStateColour: (token: String, colour: String?) -> Unit,
    onApplyTypography: (GaugeEdits.Typography) -> Unit,
    onApplyLabelTypography: (GaugeEdits.LabelTypography) -> Unit,
    /** One pictogram state's art; null removes the state's image (fallback). */
    onSetPictogramImage: (state: String, image: Backgrounds.PreparedImage?) -> Unit,
    /** The single palette entry this gauge document came from, when one does. */
    paletteOrigin: GaugeLibrary.Entry?,
    /** Saves the tuned document: [overwrite] is the entry id or null for new. */
    onSaveToPalette: (name: String, overwrite: String?) -> Unit,
    onReset: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberAnimatedSheetDismiss(sheetState, onDismiss)
    val layout = remember(gauge, readOnly, transient, group) {
        GaugeEditorSections.forGauge(
            gauge = gauge,
            readOnly = readOnly,
            transient = transient,
            groupMember = group?.group != null,
        )
    }
    val listState = rememberLazyListState()
    val chipListState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val sectionState = rememberSaveableStateHolder()
    val leadingItems = (if (layout.showFactoryNotice) 1 else 0) + (if (facts == null) 1 else 0)
    val activeSection by remember(layout.sections, listState) {
        derivedStateOf {
            GaugeEditorSections.activeSection(
                sections = layout.sections,
                visibleItems = listState.layoutInfo.visibleItemsInfo.map { it.key to it.offset },
                viewportStartOffset = listState.layoutInfo.viewportStartOffset,
                // A clamped scroll at the bottom (not a list that fits the
                // viewport entirely without scrolling): the trailing section
                // wins even when its header cannot reach the top (G-05).
                atEnd = !listState.canScrollForward && listState.canScrollBackward,
            ) ?: layout.sections.firstOrNull()
        }
    }
    // The drafts are seeded from the document and re-seeded whenever it moves:
    // a refused write leaves `facts` where it was, so the field the user typed
    // keeps their value while the message below explains why it did not land.
    var minText by rememberSaveable(facts) { mutableStateOf(numberText(facts?.min)) }
    var maxText by rememberSaveable(facts) { mutableStateOf(numberText(facts?.max)) }
    var unitsText by rememberSaveable(facts) { mutableStateOf(facts?.units.orEmpty()) }
    var localError by rememberSaveable(facts) { mutableStateOf<String?>(null) }
    // The host's refusal message is scoped to the section whose action caused
    // it (G-07): one refused write appears once, next to the control that
    // triggered it, instead of duplicated across every section.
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
    // Save to palette: choose Replace / Save as new / Cancel when the gauge
    // came from an entry (issue #65); otherwise the name dialog is the whole
    // flow.
    var paletteChoice by rememberSaveable { mutableStateOf(false) }
    var paletteNameOpen by rememberSaveable { mutableStateOf(false) }
    var resetConfirm by rememberSaveable { mutableStateOf(false) }

    fun apply() {
        val min = parseNumber(minText)
        val max = parseNumber(maxText)
        if (min == null || max == null) {
            localError = "A range needs both a minimum and a maximum."
            return
        }
        localError = null
        onApply(min, max, unitsText.trim().ifBlank { null })
    }

    AppBottomSheet(
        onDismissRequest = dismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        showCloseButton = false,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(),
        ) {
            // With the keyboard in landscape the sheet is compact (AppBottomSheet
            // consumes the IME inset before this box is measured): collapse the
            // header to one row and swap the jump-chip strip for a Section
            // dropdown so every section stays reachable and the focused section
            // keeps a usable scroll body.
            val compactSheet = compactSurfaceFor(
                widthDp = maxWidth.value,
                heightDp = maxHeight.value,
                imeVisible = rememberImeVisible(),
            )
            val navMode = sectionNavModeFor(compactSheet)
            val fillerHeight = maxHeight * 0.75f
            var sectionMenuOpen by remember { mutableStateOf(false) }
            val moreChips by remember(chipListState) {
                derivedStateOf { chipListState.canScrollForward }
            }
            LaunchedEffect(activeSection, layout.sections, navMode) {
                if (navMode == SectionNavMode.Chips && layout.sections.isNotEmpty()) {
                    val index = layout.sections.indexOf(activeSection)
                    if (index >= 0 && index < layout.sections.size) {
                        chipListState.animateScrollToItem(index)
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = if (compactSheet) 0.dp else 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            gauge.name,
                            style = if (compactSheet) {
                                MaterialTheme.typography.titleLarge
                            } else {
                                MaterialTheme.typography.headlineSmall
                            },
                            maxLines = if (compactSheet) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!compactSheet) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                when {
                                    transient -> "Copy only — applies when placed."
                                    readOnly -> "Factory gauge"
                                    canReset -> "Saves to the dashboard · Baseline unchanged."
                                    else -> "Saves to the dashboard."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (layout.showFactoryNotice) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (navMode == SectionNavMode.CompactMenu && layout.sections.isNotEmpty()) {
                        Box {
                            TextButton(
                                onClick = { sectionMenuOpen = true },
                                modifier = Modifier.widthIn(max = 160.dp),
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
                                layout.sections.forEachIndexed { index, section ->
                                    DropdownMenuItem(
                                        text = { Text(section.title) },
                                        onClick = {
                                            sectionMenuOpen = false
                                            val headerIndex = leadingItems + index * 2
                                            scope.launch {
                                                listState.animateScrollToItem(headerIndex)
                                            }
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                            }
                        }
                    }
                    TextButton(onClick = dismiss) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Done")
                    }
                }

                if (navMode == SectionNavMode.Chips && layout.sections.isNotEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        LazyRow(
                            state = chipListState,
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            layout.sections.forEachIndexed { index, section ->
                                item(key = "chip:${section.name}") {
                                    FilterChip(
                                        selected = activeSection == section,
                                        onClick = {
                                            val headerIndex = leadingItems + index * 2
                                            scope.launch {
                                                listState.animateScrollToItem(headerIndex)
                                            }
                                        },
                                        label = { Text(section.chipTitle) },
                                    )
                                }
                            }
                        }
                        if (moreChips) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .padding(horizontal = 2.dp),
                            ) {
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

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 28.dp),
                ) {
                    if (facts == null) {
                        item(key = "missing-document") {
                            MissingDocumentNotice()
                        }
                    }
                    if (layout.showFactoryNotice) {
                        // A factory-placed gauge opens read-only (issue #68
                        // re-scope): the seed file stays pristine, and the first
                        // edit attempt forks the gauge into the user's library and
                        // switches this editor to the copy.
                        item(key = "factory-notice") {
                            FactoryGaugeNotice()
                        }
                    }

                    layout.sections.forEach { section ->
                        stickyHeader(key = "header:${section.name}") {
                            GaugeEditorSectionHeader(
                                title = section.title,
                                active = activeSection == section,
                            )
                        }
                        item(key = "content:${section.name}") {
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
                                                markMessageSection(GaugeEditorSection.Binding)
                                                onPickChannel()
                                            },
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
                                                        binding ?: "Unbound",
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

                                        if (facts != null) {
                                            Spacer(Modifier.height(12.dp))
                                            LabelWithInfo(
                                                label = "Display range",
                                                detail = "The scale every placement of this " +
                                                    "gauge is drawn against.",
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            AdaptiveFieldPair(
                                                first = { fieldModifier ->
                                                    OutlinedTextField(
                                                        value = minText,
                                                        onValueChange = {
                                                            minText = it
                                                            localError = null
                                                        },
                                                        modifier = fieldModifier,
                                                        singleLine = true,
                                                        isError = localError != null,
                                                        label = { Text("Min") },
                                                        keyboardOptions = KeyboardOptions(
                                                            keyboardType = KeyboardType.Decimal,
                                                        ),
                                                    )
                                                },
                                                second = { fieldModifier ->
                                                    OutlinedTextField(
                                                        value = maxText,
                                                        onValueChange = {
                                                            maxText = it
                                                            localError = null
                                                        },
                                                        modifier = fieldModifier,
                                                        singleLine = true,
                                                        isError = localError != null,
                                                        label = { Text("Max") },
                                                        keyboardOptions = KeyboardOptions(
                                                            keyboardType = KeyboardType.Decimal,
                                                        ),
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

                                            EditorMessage(
                                                text = localError ?: messageFor(GaugeEditorSection.Binding),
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
                                                ) {
                                                    Text("Apply range and units")
                                                }
                                            }
                                        }
                                    }

                                    GaugeEditorSection.GaugeResponse -> {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            MOTION_PRESETS.forEach { choice ->
                                                FilterChip(
                                                    selected = choice.id == preset,
                                                    onClick = {
                                                        markMessageSection(GaugeEditorSection.GaugeResponse)
                                                        onPreset(choice.id)
                                                    },
                                                    label = { Text(choice.label) },
                                                )
                                            }
                                        }
                                        val detail = MOTION_PRESETS
                                            .firstOrNull { it.id == preset }?.detail
                                        if (preset != null && detail == null) {
                                            Spacer(Modifier.height(8.dp))
                                            Text(
                                                "Custom preset: $preset",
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
                                        EditorMessage(
                                            text = messageFor(GaugeEditorSection.GaugeResponse),
                                        )
                                    }

                                    GaugeEditorSection.Thresholds -> ThresholdsSection(
                                        facts = facts,
                                        group = group?.group,
                                        readOnly = layout.thresholdsReadOnly,
                                        message = messageFor(GaugeEditorSection.Thresholds),
                                        onApplyThresholds = { thresholds, jitter, fade ->
                                            markMessageSection(GaugeEditorSection.Thresholds)
                                            onApplyThresholds(thresholds, jitter, fade)
                                        },
                                    )

                                    GaugeEditorSection.Group -> GroupSection(
                                        gaugeName = gauge.name,
                                        binding = binding,
                                        facts = facts,
                                        group = group,
                                        channels = channels,
                                        message = messageFor(GaugeEditorSection.Group),
                                        onCreateGroup = { name, channel, thresholds, jitter, fade ->
                                            markMessageSection(GaugeEditorSection.Group)
                                            onCreateGroup(name, channel, thresholds, jitter, fade)
                                        },
                                        onJoinGroup = { groupId ->
                                            markMessageSection(GaugeEditorSection.Group)
                                            onJoinGroup(groupId)
                                        },
                                        onLeaveGroup = {
                                            markMessageSection(GaugeEditorSection.Group)
                                            onLeaveGroup()
                                        },
                                        onEditGroup = {
                                            markMessageSection(GaugeEditorSection.Group)
                                            onEditGroup()
                                        },
                                    )

                                    GaugeEditorSection.StateColours -> StateColoursSection(
                                        group = group,
                                        facts = facts,
                                        palette = facts?.palette.orEmpty(),
                                        message = messageFor(GaugeEditorSection.StateColours),
                                        onStateColour = { token, colour ->
                                            markMessageSection(GaugeEditorSection.StateColours)
                                            onStateColour(token, colour)
                                        },
                                    )

                                    GaugeEditorSection.Typography -> TypographySection(
                                        facts = facts,
                                        message = messageFor(GaugeEditorSection.Typography),
                                        onApply = { typography ->
                                            markMessageSection(GaugeEditorSection.Typography)
                                            onApplyTypography(typography)
                                        },
                                    )

                                    GaugeEditorSection.LabelTypography -> LabelTypographySection(
                                        facts = facts,
                                        message = messageFor(GaugeEditorSection.LabelTypography),
                                        onApply = { label ->
                                            markMessageSection(GaugeEditorSection.LabelTypography)
                                            onApplyLabelTypography(label)
                                        },
                                    )

                                    GaugeEditorSection.PictogramArt -> PictogramArtSection(
                                        facts = facts,
                                        message = messageFor(GaugeEditorSection.PictogramArt),
                                        onSetImage = { state, image ->
                                            markMessageSection(GaugeEditorSection.PictogramArt)
                                            onSetPictogramImage(state, image)
                                        },
                                    )

                                    GaugeEditorSection.Palette -> {
                                        CaptionWithInfo(
                                            text = "Saves this tuned gauge to Your gauges.",
                                            title = "Save to palette",
                                            detail = "Stores thresholds, art, typography and " +
                                                "colours as a palette entry, ready to add to " +
                                                "any dashboard.",
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Button(
                                            onClick = {
                                                if (paletteOrigin != null) {
                                                    paletteChoice = true
                                                } else {
                                                    paletteNameOpen = true
                                                }
                                            },
                                            enabled = facts != null,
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
                                            TextButton(onClick = { resetConfirm = true }) {
                                                Text("Reset this placement to the Baseline")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // Bottom filler so even a short trailing section (Palette)
                    // can align its sticky header with the top of the viewport
                    // when its jump chip is tapped (G-05).
                    item(key = "bottom-filler") {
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
            current = paletteOrigin?.name ?: gauge.name,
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
                    Text(
                        "This placement returns to the Baseline's layout, channel binding " +
                            "and appearance. Other placements keep their edits.",
                    )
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

/** The single sheet-level notice when the gauge document is missing or unreadable (G-20). */
@Composable
private fun MissingDocumentNotice() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 12.dp, bottom = 4.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Text(
            "This gauge has no readable document in this dashboard, so its editable " +
                "settings are unavailable. Re-import the dash to repair it.",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** A read-only factory gauge's banner: concise rule plus the fork consequence behind InfoHint. */
@Composable
private fun FactoryGaugeNotice() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 12.dp, bottom = 12.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "First edit saves a copy to Your gauges.",
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
            InfoHint(
                title = "Factory gauge",
                detail = "Factory entries ship read-only and are never modified. " +
                    "After the first edit, this placement points at your copy in " +
                    "Your gauges and later edits touch only that copy.",
            )
        }
    }
}

/** A small section label with its full explanation behind an InfoHint. */
@Composable
private fun LabelWithInfo(
    label: String,
    detail: String,
    title: String = label,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        InfoHint(detail = detail, title = title)
    }
}

/** A concise caption with the fuller explanation behind a trailing InfoHint. */
@Composable
private fun CaptionWithInfo(
    text: String,
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = color,
        )
        InfoHint(detail = detail, title = title)
    }
}

/**
 * Two fields side by side in equal weighted columns when the row is wide and
 * the font scale is moderate; stacked full-width otherwise (G-09/G-14). A
 * narrow window therefore keeps full-width fields instead of a half-empty row.
 */
@Composable
private fun AdaptiveFieldPair(
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val twoColumns = denseFieldColumns(
            availableWidthDp = maxWidth.value,
            fontScale = LocalDensity.current.fontScale,
        ) >= 2
        if (twoColumns) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                first(Modifier.weight(1f))
                second(Modifier.weight(1f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
                first(Modifier.fillMaxWidth())
                second(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun BoundaryField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier,
        singleLine = true,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}

/** Four boundary fields as an adaptive two-column grid (weighted) or one full-width column. */
@Composable
private fun BoundaryFieldGrid(
    fields: List<Triple<String, String, (String) -> Unit>>,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val twoColumns = denseFieldColumns(
            availableWidthDp = maxWidth.value,
            fontScale = LocalDensity.current.fontScale,
        ) >= 2
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (twoColumns) {
                fields.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pair.forEach { (label, value, onChange) ->
                            BoundaryField(label, value, onChange, Modifier.weight(1f))
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            } else {
                fields.forEach { (label, value, onChange) ->
                    BoundaryField(label, value, onChange, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun GaugeEditorSectionHeader(title: String, active: Boolean) {
    val container by animateColorAsState(
        targetValue = if (active) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "editorSectionHeaderContainer",
    )
    val content by animateColorAsState(
        targetValue = if (active) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = tween(durationMillis = 200),
        label = "editorSectionHeaderContent",
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = container,
        contentColor = content,
        tonalElevation = 1.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                title,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            HorizontalDivider()
        }
    }
}

/**
 * Validation/refusal feedback that expands in and fades out without moving the
 * sticky section layout abruptly. Keeps the last text while leaving so an exit
 * never collapses to an empty line the same frame.
 */
@Composable
private fun EditorMessage(
    text: String?,
    color: Color = MaterialTheme.colorScheme.error,
    modifier: Modifier = Modifier,
) {
    var lastText by remember { mutableStateOf<String?>(null) }
    if (text != null) lastText = text
    AnimatedVisibility(
        visible = text != null,
        modifier = modifier,
        enter = fadeIn(tween(durationMillis = 160)) + expandVertically(
            animationSpec = tween(durationMillis = 180),
        ),
        exit = fadeOut(tween(durationMillis = 100)) + shrinkVertically(
            animationSpec = tween(durationMillis = 140),
        ),
    ) {
        lastText?.let { message ->
            Text(
                message,
                modifier = Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = color,
            )
        }
    }
}

/**
 * The group's own surface (issue #60): a member's editor links here instead of
 * duplicating an editable copy of the shared thresholds. The group owns the
 * thresholds and jitter; the fade is written to every member's zone motion
 * because the model has no group fade slot.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun GroupEditorSheet(
    group: GroupEdits.Facts,
    message: String?,
    onDismiss: () -> Unit,
    onApply: (Thresholds.Values, jitter: Map<String, Double?>, fadeMs: Double?) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberAnimatedSheetDismiss(sheetState, onDismiss)
    var lowCritText by rememberSaveable(group) { mutableStateOf(numberText(group.thresholds.lowCrit)) }
    var lowWarnText by rememberSaveable(group) { mutableStateOf(numberText(group.thresholds.lowWarn)) }
    var warnText by rememberSaveable(group) { mutableStateOf(numberText(group.thresholds.warn)) }
    var critText by rememberSaveable(group) { mutableStateOf(numberText(group.thresholds.crit)) }
    var jitterLowCrit by rememberSaveable(group) { mutableStateOf(numberText(group.jitter["low_crit"])) }
    var jitterLowWarn by rememberSaveable(group) { mutableStateOf(numberText(group.jitter["low_warn"])) }
    var jitterWarn by rememberSaveable(group) { mutableStateOf(numberText(group.jitter["warn"])) }
    var jitterCrit by rememberSaveable(group) { mutableStateOf(numberText(group.jitter["crit"])) }
    var fadeText by rememberSaveable(group) { mutableStateOf(numberText(group.fadeMs)) }
    var localError by rememberSaveable(group) { mutableStateOf<String?>(null) }

    fun apply() {
        val thresholds = Thresholds.Values(
            lowCrit = parseNumber(lowCritText),
            lowWarn = parseNumber(lowWarnText),
            warn = parseNumber(warnText),
            crit = parseNumber(critText),
        )
        if (listOf(lowCritText, lowWarnText, warnText, critText).any { it.isNotBlank() } &&
            listOf(lowCritText, lowWarnText, warnText, critText).any {
                it.isNotBlank() && parseNumber(it) == null
            }
        ) {
            localError = "Every non-blank threshold must be a number."
            return
        }
        val jitter = mapOf(
            "low_crit" to parseNumber(jitterLowCrit),
            "low_warn" to parseNumber(jitterLowWarn),
            "warn" to parseNumber(jitterWarn),
            "crit" to parseNumber(jitterCrit),
        )
        if (listOf(jitterLowCrit, jitterLowWarn, jitterWarn, jitterCrit)
                .any { it.isNotBlank() && parseNumber(it) == null }
        ) {
            localError = "Every non-blank jitter must be a number."
            return
        }
        val fade = parseNumber(fadeText)
        if (fadeText.isNotBlank() && fade == null) {
            localError = "The fade must be a number of milliseconds."
            return
        }
        var problem = Thresholds.problem(thresholds) ?: Thresholds.fadeProblem(fade)
        if (problem == null) {
            for (boundary in Thresholds.BOUNDARIES) {
                problem = Thresholds.marginProblem(jitter[boundary], "${stateLabel(boundary)} jitter")
                if (problem != null) break
            }
        }
        localError = problem
        if (localError != null) return
        onApply(thresholds, jitter, fade)
    }

    AppBottomSheet(
        onDismissRequest = dismiss,
        sheetState = sheetState,
        showCloseButton = false,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(),
        ) {
            // Same compact-header treatment as GaugeEditorSheet (issue #116 M2):
            // a short landscape sheet with the keyboard open hides the subtitle
            // and moves the actions to the end of the scroll body, so the fields
            // keep usable height above the IME (G-03).
            val compactSheet = compactSurfaceFor(
                widthDp = maxWidth.value,
                heightDp = maxHeight.value,
                imeVisible = rememberImeVisible(),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = if (compactSheet) 0.dp else 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Group · ${group.id}",
                                modifier = Modifier.weight(1f),
                                style = if (compactSheet) {
                                    MaterialTheme.typography.titleLarge
                                } else {
                                    MaterialTheme.typography.headlineSmall
                                },
                                maxLines = if (compactSheet) 1 else 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            InfoHint(
                                title = "Group",
                                detail = "Full group id: ${group.id}. The group owns " +
                                    "thresholds and jitter for its members. Members keep " +
                                    "their own state colours; the fade applies to every " +
                                    "member's zone motion.",
                            )
                        }
                        if (!compactSheet) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "Channel ${group.channel} · ${group.memberCount} " +
                                    if (group.memberCount == 1) "member" else "members",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    TextButton(onClick = dismiss) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Close")
                    }
                }
                HorizontalDivider()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp)
                        .padding(
                            top = if (compactSheet) 8.dp else 16.dp,
                            bottom = if (compactSheet) 12.dp else 16.dp,
                        ),
                ) {
                    Text("Thresholds", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    ThresholdFields(
                        lowCrit = lowCritText,
                        lowWarn = lowWarnText,
                        warn = warnText,
                        crit = critText,
                        onChange = { boundary, text ->
                            when (boundary) {
                                "low_crit" -> lowCritText = text
                                "low_warn" -> lowWarnText = text
                                "warn" -> warnText = text
                                "crit" -> critText = text
                            }
                            localError = null
                        },
                        onError = { localError = it },
                    )

                    Spacer(Modifier.height(if (compactSheet) 8.dp else 20.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(if (compactSheet) 8.dp else 16.dp))
                    LabelWithInfo(
                        label = "Jitter (per boundary, channel units)",
                        detail = "Each boundary has its own hysteresis margin in the group; " +
                            "a standalone gauge has one zone-wide jitter instead.",
                    )
                    Spacer(Modifier.height(6.dp))
                    BoundaryFieldGrid(
                        fields = listOf(
                            Triple("Low critical", jitterLowCrit, { text: String ->
                                jitterLowCrit = text
                                localError = null
                            }),
                            Triple("Low warning", jitterLowWarn, { text: String ->
                                jitterLowWarn = text
                                localError = null
                            }),
                            Triple("Warning", jitterWarn, { text: String ->
                                jitterWarn = text
                                localError = null
                            }),
                            Triple("Critical", jitterCrit, { text: String ->
                                jitterCrit = text
                                localError = null
                            }),
                        ),
                    )

                    Spacer(Modifier.height(if (compactSheet) 8.dp else 16.dp))
                    OutlinedTextField(
                        value = fadeText,
                        onValueChange = {
                            fadeText = it
                            localError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Fade (ms)") },
                        supportingText = { Text("0 = instant; blank clears the override.") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )

                    EditorMessage(text = localError ?: message)
                    if (compactSheet) {
                        Spacer(Modifier.height(12.dp))
                        GroupEditorActionRow(onBack = dismiss, onApply = { apply() })
                    }
                }
                if (!compactSheet) {
                    HorizontalDivider()
                    GroupEditorActionRow(
                        onBack = dismiss,
                        onApply = { apply() },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupEditorActionRow(
    onBack: () -> Unit,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TextButton(onClick = onBack) { Text("Back to gauge") }
        Button(onClick = onApply) { Text("Apply group") }
    }
}

// -- thresholds ----------------------------------------------------------------

@Composable
private fun ThresholdsSection(
    facts: GaugeEdits.Facts?,
    group: GroupEdits.Facts?,
    /** True for a group member; the sheet's section model owns this decision. */
    readOnly: Boolean,
    message: String?,
    onApplyThresholds: (Thresholds.Values, Double?, Double?) -> Unit,
) {
    if (readOnly) {
        if (group == null) {
            Text(
                "This gauge's group thresholds are unavailable.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            return
        }
        CaptionWithInfo(
            text = "From group \"${group.id}\".",
            title = "Group thresholds",
            detail = "The group owns these thresholds, jitter and fade for every " +
                "member; edit them in the group so all members stay in step.",
        )
        Spacer(Modifier.height(4.dp))
        ValeRow("Low critical", numberText(group.thresholds.lowCrit))
        ValeRow("Low warning", numberText(group.thresholds.lowWarn))
        ValeRow("Warning", numberText(group.thresholds.warn))
        ValeRow("Critical", numberText(group.thresholds.crit))
        ValeRow("Jitter", jitterText(group.jitter))
        ValeRow("Fade", group.fadeMs?.let { "${numberText(it)} ms" } ?: "Instant")
        return
    }
    if (facts == null) return

    Text(
        "Low to high; blanks allowed.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))
    var lowCrit by rememberSaveable(facts) { mutableStateOf(numberText(facts.thresholds.lowCrit)) }
    var lowWarn by rememberSaveable(facts) { mutableStateOf(numberText(facts.thresholds.lowWarn)) }
    var warn by rememberSaveable(facts) { mutableStateOf(numberText(facts.thresholds.warn)) }
    var crit by rememberSaveable(facts) { mutableStateOf(numberText(facts.thresholds.crit)) }
    var jitter by rememberSaveable(facts) { mutableStateOf(numberText(facts.zoneJitter)) }
    var fade by rememberSaveable(facts) { mutableStateOf(numberText(facts.zoneFadeMs)) }
    var localError by rememberSaveable(facts) { mutableStateOf<String?>(null) }

    fun apply() {
        val texts = listOf(lowCrit, lowWarn, warn, crit)
        if (texts.any { it.isNotBlank() && parseNumber(it) == null }) {
            localError = "Every non-blank threshold must be a number."
            return
        }
        val values = Thresholds.Values(
            lowCrit = parseNumber(lowCrit),
            lowWarn = parseNumber(lowWarn),
            warn = parseNumber(warn),
            crit = parseNumber(crit),
        )
        val jitterValue = parseNumber(jitter)
        if (jitter.isNotBlank() && jitterValue == null) {
            localError = "Jitter must be a number of channel units."
            return
        }
        val fadeValue = parseNumber(fade)
        if (fade.isNotBlank() && fadeValue == null) {
            localError = "The fade must be a number of milliseconds."
            return
        }
        localError = Thresholds.problem(values)
            ?: Thresholds.marginProblem(jitterValue, "Jitter")
            ?: Thresholds.fadeProblem(fadeValue)
        if (localError != null) return
        onApplyThresholds(values, jitterValue, fadeValue)
    }

    ThresholdFields(
        lowCrit = lowCrit,
        lowWarn = lowWarn,
        warn = warn,
        crit = crit,
        onChange = { boundary, text ->
            when (boundary) {
                "low_crit" -> lowCrit = text
                "low_warn" -> lowWarn = text
                "warn" -> warn = text
                "crit" -> crit = text
            }
            localError = null
        },
        onError = { localError = null },
    )
    Spacer(Modifier.height(8.dp))
    AdaptiveFieldPair(
        first = { fieldModifier ->
            OutlinedTextField(
                value = jitter,
                onValueChange = {
                    jitter = it
                    localError = null
                },
                modifier = fieldModifier,
                singleLine = true,
                label = { Text("Jitter") },
                supportingText = { Text("Zone-wide") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
        second = { fieldModifier ->
            OutlinedTextField(
                value = fade,
                onValueChange = {
                    fade = it
                    localError = null
                },
                modifier = fieldModifier,
                singleLine = true,
                label = { Text("Fade (ms)") },
                supportingText = { Text("0 = instant") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
    )
    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Button(onClick = { apply() }) { Text("Apply thresholds") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThresholdFields(
    lowCrit: String,
    lowWarn: String,
    warn: String,
    crit: String,
    onChange: (boundary: String, text: String) -> Unit,
    onError: (String?) -> Unit,
) {
    BoundaryFieldGrid(
        fields = listOf(
            Triple("Low critical", lowCrit, { text: String ->
                onChange("low_crit", text)
                onError(null)
            }),
            Triple("Low warning", lowWarn, { text: String ->
                onChange("low_warn", text)
                onError(null)
            }),
            Triple("Warning", warn, { text: String ->
                onChange("warn", text)
                onError(null)
            }),
            Triple("Critical", crit, { text: String ->
                onChange("crit", text)
                onError(null)
            }),
        ),
    )
}

// -- groups --------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupSection(
    gaugeName: String,
    binding: String?,
    facts: GaugeEdits.Facts?,
    group: GroupEdits.Section?,
    channels: List<ChannelEntry>,
    message: String?,
    onCreateGroup: (
        String,
        String,
        Thresholds.Values,
        Map<String, Double?>,
        Double?,
    ) -> Unit,
    onJoinGroup: (String) -> Unit,
    onLeaveGroup: () -> Unit,
    onEditGroup: () -> Unit,
) {
    if (group == null) {
        Text(
            "This dashboard's document could not be read, so its groups are not available.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        return
    }

    val member = group.group
    if (member != null) {
        CaptionWithInfo(
            text = "Member of \"${member.id}\".",
            title = "Group membership",
            detail = "A group owns one channel binding and one threshold set shared " +
                "by all its members.",
        )
        Spacer(Modifier.height(4.dp))
        ValeRow("Channel", member.channel)
        ValeRow("Members", member.memberCount.toString())
        EditorMessage(text = message)
        Spacer(Modifier.height(8.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Button(onClick = onEditGroup) { Text("Edit group") }
            TextButton(onClick = onLeaveGroup) { Text("Leave group") }
        }
        return
    }

    group.dangling?.let { dangling ->
        Text(
            "Stale group reference \"$dangling\" — it does not list this gauge.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(4.dp))
        TextButton(onClick = onLeaveGroup) { Text("Clear the stale group reference") }
    }

    var creating by rememberSaveable { mutableStateOf(false) }
    val nameFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    if (!creating) {
        Button(
            onClick = { creating = true },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Create a group around this gauge") }
        Spacer(Modifier.height(12.dp))
        Text(
            "Or join an existing group",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (group.groups.isEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                "This dashboard has no groups yet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            group.groups.forEach { candidate ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(candidate.id, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${candidate.channel} · ${candidate.memberCount} " +
                                if (candidate.memberCount == 1) "member" else "members",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { onJoinGroup(candidate.id) }) { Text("Join") }
                }
            }
        }
        EditorMessage(text = message)
        return
    }

    // The create form, inline: name, channel (the searchable picker reused),
    // thresholds, per-boundary jitter and fade. Defaults are this gauge's own
    // facts, so "around this gauge" starts from what it already shows.
    var name by rememberSaveable(facts) { mutableStateOf("") }
    var channel by rememberSaveable(facts, binding) { mutableStateOf(binding ?: "") }
    var picking by rememberSaveable { mutableStateOf(false) }
    var lowCrit by rememberSaveable(facts) { mutableStateOf(numberText(facts?.thresholds?.lowCrit)) }
    var lowWarn by rememberSaveable(facts) { mutableStateOf(numberText(facts?.thresholds?.lowWarn)) }
    var warn by rememberSaveable(facts) { mutableStateOf(numberText(facts?.thresholds?.warn)) }
    var crit by rememberSaveable(facts) { mutableStateOf(numberText(facts?.thresholds?.crit)) }
    var jitterCrit by rememberSaveable(facts) { mutableStateOf("") }
    var jitterLowCrit by rememberSaveable(facts) { mutableStateOf("") }
    var jitterLowWarn by rememberSaveable(facts) { mutableStateOf("") }
    var jitterWarn by rememberSaveable(facts) { mutableStateOf("") }
    var fade by rememberSaveable(facts) { mutableStateOf(numberText(facts?.zoneFadeMs)) }
    var localError by rememberSaveable(facts) { mutableStateOf<String?>(null) }

    LaunchedEffect(creating) {
        if (creating) runCatching { nameFocus.requestFocus() }
    }

    fun create() {
        val texts = listOf(lowCrit, lowWarn, warn, crit)
        if (texts.any { it.isNotBlank() && parseNumber(it) == null }) {
            localError = "Every non-blank threshold must be a number."
            return
        }
        val values = Thresholds.Values(
            lowCrit = parseNumber(lowCrit),
            lowWarn = parseNumber(lowWarn),
            warn = parseNumber(warn),
            crit = parseNumber(crit),
        )
        val jitter = mapOf(
            "low_crit" to parseNumber(jitterLowCrit),
            "low_warn" to parseNumber(jitterLowWarn),
            "warn" to parseNumber(jitterWarn),
            "crit" to parseNumber(jitterCrit),
        )
        if (listOf(jitterLowCrit, jitterLowWarn, jitterWarn, jitterCrit)
                .any { it.isNotBlank() && parseNumber(it) == null }
        ) {
            localError = "Every non-blank jitter must be a number."
            return
        }
        val fadeValue = parseNumber(fade)
        if (fade.isNotBlank() && fadeValue == null) {
            localError = "The fade must be a number of milliseconds."
            return
        }
        localError = Thresholds.problem(values) ?: Thresholds.fadeProblem(fadeValue)
        if (localError != null) return
        onCreateGroup(name, channel, values, jitter, fadeValue)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Create a group around $gaugeName",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
        )
        TextButton(
            onClick = {
                creating = false
                focusManager.clearFocus()
            },
        ) { Text("Cancel") }
    }
    Spacer(Modifier.height(4.dp))
    OutlinedTextField(
        value = name,
        onValueChange = {
            name = it
            localError = null
        },
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(nameFocus),
        singleLine = true,
        label = { Text("Name") },
        placeholder = { Text("e.g. Coolant alarm") },
        supportingText = { Text("Stored as the group's id, e.g. coolant-alarm.") },
    )
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { picking = true }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "Channel",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(channel.ifBlank { "Unbound" }, style = MaterialTheme.typography.bodyLarge)
        }
        Text(
            "Choose",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    if (picking) {
        ChannelPicker(
            gaugeName = "Group channel",
            channels = channels,
            current = channel,
            deviceNote = if (channels.isEmpty()) NO_CHANNEL_CATALOGUE_NOTE else null,
            deviceNoteDetail = if (channels.isEmpty()) CHANNEL_CATALOGUE_EMPTY_DETAIL else null,
            onDismiss = { picking = false },
            onPick = {
                channel = it.name
                picking = false
            },
        )
    }
    Spacer(Modifier.height(8.dp))
    ThresholdFields(
        lowCrit = lowCrit,
        lowWarn = lowWarn,
        warn = warn,
        crit = crit,
        onChange = { boundary, text ->
            when (boundary) {
                "low_crit" -> lowCrit = text
                "low_warn" -> lowWarn = text
                "warn" -> warn = text
                "crit" -> crit = text
            }
            localError = null
        },
        onError = { localError = null },
    )
    Spacer(Modifier.height(8.dp))
    LabelWithInfo(
        label = "Jitter (per boundary, channel units)",
        detail = "Each boundary has its own hysteresis margin in the group; " +
            "a standalone gauge has one zone-wide jitter instead.",
    )
    Spacer(Modifier.height(4.dp))
    BoundaryFieldGrid(
        fields = listOf(
            Triple("Low critical", jitterLowCrit, { text: String ->
                jitterLowCrit = text
                localError = null
            }),
            Triple("Low warning", jitterLowWarn, { text: String ->
                jitterLowWarn = text
                localError = null
            }),
            Triple("Warning", jitterWarn, { text: String ->
                jitterWarn = text
                localError = null
            }),
            Triple("Critical", jitterCrit, { text: String ->
                jitterCrit = text
                localError = null
            }),
        ),
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = fade,
        onValueChange = {
            fade = it
            localError = null
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Fade (ms)") },
        supportingText = { Text("Cross-fade shared by every member.") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TextButton(
            onClick = {
                creating = false
                focusManager.clearFocus()
            },
        ) { Text("Cancel") }
        Button(onClick = { create() }) { Text("Create group") }
    }
}

// -- state colours -------------------------------------------------------------

@Composable
private fun StateColoursSection(
    group: GroupEdits.Section?,
    facts: GaugeEdits.Facts?,
    palette: Map<String, String>,
    message: String?,
    onStateColour: (String, String?) -> Unit,
) {
    if (group == null) {
        Text(
            "This dashboard's document could not be read, so its colours are not available.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        return
    }
    // A standalone gauge's base palette lives in its gauge document; a group
    // member's colours live on the placement. Without a document only the
    // member overrides remain editable (the sheet-level notice explains why).
    if (facts == null && group.group == null) return
    if (group.group != null) {
        CaptionWithInfo(
            text = "Per-placement colours.",
            title = "State colours",
            detail = "Each group member paints its own five states; the group owns " +
                "thresholds, not the look.",
        )
    } else {
        Text(
            "Gauge base palette — shared by every placement.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Spacer(Modifier.height(8.dp))
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    for (token in StateColours.TOKENS) {
        val current = group?.stateColours?.get(token) ?: palette[token]
        StateColourRow(
            token = token,
            colour = current,
            onClick = { picking = token },
        )
    }
    EditorMessage(text = message)
    val token = picking
    if (token != null) {
        val current = group?.stateColours?.get(token) ?: palette[token]
            ?: DEFAULT_STATE_COLOURS[token] ?: "#ffffff"
        ColourPickerDialog(
            token = token,
            initial = current,
            onDismiss = { picking = null },
            onPick = { colour ->
                picking = null
                onStateColour(token, colour)
            },
        )
    }
}

private val DEFAULT_STATE_COLOURS = mapOf(
    "low_crit" to "#8b5cf6",
    "low_warn" to "#38bdf8",
    "warn" to "#f59e0b",
    "crit" to "#ef4444",
)

/** A small palette offered before the hex field; any CSS colour is accepted. */
private val COLOUR_SWATCHES = listOf(
    "#ef4444", "#f59e0b", "#eab308", "#84cc16",
    "#22c55e", "#14b8a6", "#38bdf8", "#3b82f6",
    "#8b5cf6", "#d946ef", "#ec4899", "#f8fafc",
    "#94a3b8", "#334155", "#10161d", "#000000",
)

@Composable
private fun StateColourRow(token: String, colour: String?, onClick: () -> Unit) {
    val swatchColour by animateColorAsState(
        targetValue = parseColour(colour) ?: MaterialTheme.colorScheme.surfaceVariant,
        animationSpec = tween(durationMillis = 200),
        label = "stateColourSwatch",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .background(swatchColour, CircleShape)
                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(stateLabel(token), style = MaterialTheme.typography.bodyLarge)
            Text(
                colour ?: "Default",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            "Change",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColourPickerDialog(
    token: String,
    initial: String,
    onDismiss: () -> Unit,
    onPick: (String?) -> Unit,
) {
    var hex by rememberSaveable(token) { mutableStateOf(initial) }
    var error by rememberSaveable(token) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${stateLabel(token)} colour") },
        text = {
            DialogTextColumn {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    COLOUR_SWATCHES.forEach { swatch ->
                        val selected = swatch.equals(hex.trim(), ignoreCase = true)
                        val scale by animateFloatAsState(
                            targetValue = if (selected) 1.08f else 1f,
                            animationSpec = tween(durationMillis = 160),
                            label = "colourSwatchScale",
                        )
                        val borderColour by animateColorAsState(
                            targetValue = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                            animationSpec = tween(durationMillis = 180),
                            label = "colourSwatchBorder",
                        )
                        val borderWidth by animateDpAsState(
                            targetValue = if (selected) 3.dp else 1.dp,
                            animationSpec = tween(durationMillis = 180),
                            label = "colourSwatchBorderWidth",
                        )
                        val swatchColour = parseColour(swatch) ?: Color.Gray
                        val checkTint = if (swatchColour.luminance() > 0.5f) {
                            Color.Black
                        } else {
                            Color.White
                        }
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clickable {
                                    hex = swatch
                                    error = null
                                }
                                .semantics {
                                    this.selected = selected
                                    contentDescription = "Colour $swatch"
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                    }
                                    .background(swatchColour, RoundedCornerShape(6.dp))
                                    .border(
                                        borderWidth,
                                        borderColour,
                                        RoundedCornerShape(6.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = checkTint,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = hex,
                    onValueChange = {
                        hex = it
                        error = StateColours.problem(token, it)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = error != null,
                    label = { Text("Colour") },
                    supportingText = { error?.let { message -> Text(message) } },
                )
                TextButton(
                    onClick = { onPick(null) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Reset to default") }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val problem = StateColours.problem(token, hex)
                    if (problem != null) {
                        error = problem
                    } else {
                        onPick(hex.trim())
                    }
                },
            ) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The six-digit/three-digit hex forms Compose can preview; others draw grey. */
private fun parseColour(value: String?): Color? {
    val text = value?.trim() ?: return null
    if (!text.startsWith("#")) return null
    val hex = text.substring(1)
    return when (hex.length) {
        3, 4 -> runCatching {
            Color(
                red = "${hex[0]}${hex[0]}".toInt(16),
                green = "${hex[1]}${hex[1]}".toInt(16),
                blue = "${hex[2]}${hex[2]}".toInt(16),
            )
        }.getOrNull()
        6, 8 -> runCatching { Color(("ff" + hex.take(6)).toLong(16)) }.getOrNull()
        else -> null
    }
}

internal fun stateLabel(token: String): String = when (token) {
    "low_crit" -> "Low critical"
    "low_warn" -> "Low warning"
    "normal" -> "Normal"
    "warn" -> "Warning"
    "crit" -> "Critical"
    else -> token
}

// -- typography (the readout family) --------------------------------------------

/**
 * The readout's typography (issue #60, stage 3): exactly the fields the model
 * has — `style.readout.font` (family, weight, italic, tracking), `readout.size`,
 * `readout.align`, `readout.unit_inline`, and `data.digits` (the model keeps
 * the digit count on the data binding, not on the readout's style).
 *
 * Every control is an **override**: a blank text field or the "Default" chip
 * removes the field, and the family default returns through the cascade. The
 * readout's other style fields (`tabular`, `plate`, `plate_radius`) are not
 * part of this section and are left exactly as they were authored.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TypographySection(
    facts: GaugeEdits.Facts?,
    message: String?,
    onApply: (GaugeEdits.Typography) -> Unit,
) {
    if (facts == null) return
    CaptionWithInfo(
        text = "Blank or Default clears an override.",
        title = "Typography overrides",
        detail = "Each field overrides the readout family's value; clearing restores " +
            "the family's value through the cascade. Weight is 100–900, size is a " +
            "fraction of the short edge, tracking is in ems and digits are 0–6 " +
            "(blank reads as 0). Font family is a system font or one embedded in " +
            "this gauge's assets.",
    )

    val typography = facts.typography
    var family by rememberSaveable(facts) { mutableStateOf(typography.family.orEmpty()) }
    var weight by rememberSaveable(facts) { mutableStateOf(typography.weight?.toString().orEmpty()) }
    var italic by rememberSaveable(facts) { mutableStateOf(typography.italic) }
    var tracking by rememberSaveable(facts) { mutableStateOf(numberText(typography.tracking)) }
    var size by rememberSaveable(facts) { mutableStateOf(numberText(typography.size)) }
    var align by rememberSaveable(facts) { mutableStateOf(typography.align) }
    var digits by rememberSaveable(facts) { mutableStateOf(typography.digits?.toString().orEmpty()) }
    var inlineUnits by rememberSaveable(facts) { mutableStateOf(typography.unitInline) }
    var localError by rememberSaveable(facts) { mutableStateOf<String?>(null) }

    fun apply() {
        val weightValue = weight.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (weight.isNotBlank() && weightValue == null) {
            localError = "The weight is a whole CSS weight from 100 to 900."
            return
        }
        val trackingValue = tracking.trim().takeIf { it.isNotEmpty() }?.let { parseNumber(it) }
        if (tracking.isNotBlank() && trackingValue == null) {
            localError = "Tracking must be a number of ems."
            return
        }
        val sizeValue = size.trim().takeIf { it.isNotEmpty() }?.let { parseNumber(it) }
        if (size.isNotBlank() && sizeValue == null) {
            localError = "The size must be a decimal fraction of the short edge."
            return
        }
        val digitsValue = digits.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (digits.isNotBlank() && digitsValue == null) {
            localError = "Digits must be a whole number from 0 to 6."
            return
        }
        val next = GaugeEdits.Typography(
            family = family.trim().ifBlank { null },
            weight = weightValue,
            italic = italic,
            tracking = trackingValue,
            size = sizeValue,
            align = align,
            digits = digitsValue,
            unitInline = inlineUnits,
        )
        localError = GaugeEdits.typographyProblem(next)
        if (localError != null) return
        onApply(next)
    }

    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = family,
        onValueChange = {
            family = it
            localError = null
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Font family") },
        placeholder = { Text("IBM Plex Mono") },
        supportingText = { Text("System or embedded font") },
    )
    Spacer(Modifier.height(8.dp))
    AdaptiveFieldPair(
        spacing = 12.dp,
        first = { fieldModifier ->
            OutlinedTextField(
                value = weight,
                onValueChange = {
                    weight = it
                    localError = null
                },
                modifier = fieldModifier,
                singleLine = true,
                label = { Text("Weight") },
                placeholder = { Text("600") },
                supportingText = { Text("100–900") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        second = { fieldModifier ->
            OutlinedTextField(
                value = size,
                onValueChange = {
                    size = it
                    localError = null
                },
                modifier = fieldModifier,
                singleLine = true,
                label = { Text("Size") },
                placeholder = { Text("0.42") },
                supportingText = { Text("Share of short edge") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
    )
    Spacer(Modifier.height(8.dp))
    AdaptiveFieldPair(
        spacing = 12.dp,
        first = { fieldModifier ->
            OutlinedTextField(
                value = tracking,
                onValueChange = {
                    tracking = it
                    localError = null
                },
                modifier = fieldModifier,
                singleLine = true,
                label = { Text("Tracking") },
                placeholder = { Text("0") },
                supportingText = { Text("Ems") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
        second = { fieldModifier ->
            OutlinedTextField(
                value = digits,
                onValueChange = {
                    digits = it
                    localError = null
                },
                modifier = fieldModifier,
                singleLine = true,
                label = { Text("Digits") },
                placeholder = { Text("1") },
                supportingText = { Text("0–6 decimals") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
    )

    Spacer(Modifier.height(12.dp))
    TypographyChoice(
        label = "Italic",
        options = listOf<Pair<String, Boolean?>>(
            "Default" to null,
            "Italic" to true,
            "Upright" to false,
        ),
        selected = italic,
        onSelect = {
            italic = it
            localError = null
        },
    )
    Spacer(Modifier.height(8.dp))
    TypographyChoice(
        label = "Alignment",
        options = listOf<Pair<String, String?>>("Default" to null) +
            GaugeEdits.ALIGNMENTS.map { value ->
                value.replaceFirstChar { it.uppercase() } to value as String?
            },
        selected = align,
        onSelect = {
            align = it
            localError = null
        },
    )
    Spacer(Modifier.height(8.dp))
    TypographyChoice(
        label = "Units",
        options = listOf<Pair<String, Boolean?>>(
            "Default" to null,
            "Inline" to true,
            "Below" to false,
        ),
        selected = inlineUnits,
        onSelect = {
            inlineUnits = it
            localError = null
        },
    )

    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Button(onClick = { apply() }) { Text("Apply typography") }
    }
}

// -- label text + typography (issue #64) --------------------------------------

/**
 * The `label` family's Typography section: the authored text first, then the
 * same FontRef/size/alignment fields the readout's section uses, all bound to
 * `style.label`. Blank text is refused on confirm with the model's own warning
 * wording ("a label draws its authored text, and the text is empty — nothing
 * is rendered") and nothing is written; every other field is an override that
 * a blank field or "Default" removes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LabelTypographySection(
    facts: GaugeEdits.Facts?,
    message: String?,
    onApply: (GaugeEdits.LabelTypography) -> Unit,
) {
    if (facts == null) return
    CaptionWithInfo(
        text = "Authored caption drawn on the page.",
        title = "Label typography",
        detail = "Distinct from the gauge's name, and it cannot be blank. Weight is " +
            "100–900, size is a fraction of the short edge and tracking is in ems. " +
            "Blanking a type field or choosing Default removes that override; font " +
            "family is a system font or one embedded in this gauge's assets.",
    )

    val label = facts.label
    var text by rememberSaveable(facts) { mutableStateOf(label.text) }
    var family by rememberSaveable(facts) { mutableStateOf(label.family.orEmpty()) }
    var weight by rememberSaveable(facts) { mutableStateOf(label.weight?.toString().orEmpty()) }
    var italic by rememberSaveable(facts) { mutableStateOf(label.italic) }
    var tracking by rememberSaveable(facts) { mutableStateOf(numberText(label.tracking)) }
    var size by rememberSaveable(facts) { mutableStateOf(numberText(label.size)) }
    var align by rememberSaveable(facts) { mutableStateOf(label.align) }
    var localError by rememberSaveable(facts) { mutableStateOf<String?>(null) }

    fun apply() {
        val weightValue = weight.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (weight.isNotBlank() && weightValue == null) {
            localError = "The weight is a whole CSS weight from 100 to 900."
            return
        }
        val trackingValue = tracking.trim().takeIf { it.isNotEmpty() }?.let { parseNumber(it) }
        if (tracking.isNotBlank() && trackingValue == null) {
            localError = "Tracking must be a number of ems."
            return
        }
        val sizeValue = size.trim().takeIf { it.isNotEmpty() }?.let { parseNumber(it) }
        if (size.isNotBlank() && sizeValue == null) {
            localError = "The size must be a decimal fraction of the short edge."
            return
        }
        val next = GaugeEdits.LabelTypography(
            text = text,
            family = family.trim().ifBlank { null },
            weight = weightValue,
            italic = italic,
            tracking = trackingValue,
            size = sizeValue,
            align = align,
        )
        localError = GaugeEdits.labelProblem(next)
        if (localError != null) return
        onApply(next)
    }

    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            localError = null
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Text") },
        placeholder = { Text("e.g. Coolant °F") },
        supportingText = { Text("Cannot be blank.") },
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = family,
        onValueChange = {
            family = it
            localError = null
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Font family") },
        placeholder = { Text("IBM Plex Sans") },
        supportingText = { Text("System or embedded font") },
    )
    Spacer(Modifier.height(8.dp))
    AdaptiveFieldPair(
        spacing = 12.dp,
        first = { fieldModifier ->
            OutlinedTextField(
                value = weight,
                onValueChange = {
                    weight = it
                    localError = null
                },
                modifier = fieldModifier,
                singleLine = true,
                label = { Text("Weight") },
                placeholder = { Text("600") },
                supportingText = { Text("100–900") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        second = { fieldModifier ->
            OutlinedTextField(
                value = size,
                onValueChange = {
                    size = it
                    localError = null
                },
                modifier = fieldModifier,
                singleLine = true,
                label = { Text("Size") },
                placeholder = { Text("0.42") },
                supportingText = { Text("Share of short edge") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = tracking,
        onValueChange = {
            tracking = it
            localError = null
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Tracking") },
        placeholder = { Text("0") },
        supportingText = { Text("Letter spacing, ems") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
    Spacer(Modifier.height(12.dp))
    TypographyChoice(
        label = "Italic",
        options = listOf<Pair<String, Boolean?>>(
            "Default" to null,
            "Italic" to true,
            "Upright" to false,
        ),
        selected = italic,
        onSelect = {
            italic = it
            localError = null
        },
    )
    Spacer(Modifier.height(8.dp))
    TypographyChoice(
        label = "Alignment",
        options = listOf<Pair<String, String?>>("Default" to null) +
            GaugeEdits.ALIGNMENTS.map { value ->
                value.replaceFirstChar { it.uppercase() } to value as String?
            },
        selected = align,
        onSelect = {
            align = it
            localError = null
        },
    )

    EditorMessage(text = localError ?: message)
    Spacer(Modifier.height(8.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Button(onClick = { apply() }) { Text("Apply typography") }
    }
}

// -- pictogram art (issue #64) ------------------------------------------------

/** The documented state fallback shown on each pictogram art row. */
internal fun pictogramFallbackHint(state: String): String = when (state) {
    "normal" -> "Unset: falls back to the on-art dimmed by style.lamp.off_dim."
    else -> "Unset: falls back to the on-art (warn → crit → low warn → low crit)."
}

/**
 * The `pictogram` family's five per-state artwork rows. Each pick goes through
 * the shared image seam ([preparePickedImage]) — raw cap, photo downscale/EXIF
 * to PNG, budgets and SVG safety in `Backgrounds` — and writes that state's
 * asset id into the gauge document. Removing a row's art restores the engine
 * fallback shown on the row. Thresholds remain the existing section above,
 * read-only for a group member as the groups contract requires.
 */
@Composable
private fun PictogramArtSection(
    facts: GaugeEdits.Facts?,
    message: String?,
    onSetImage: (state: String, image: Backgrounds.PreparedImage?) -> Unit,
) {
    if (facts == null) {
        return
    }
    CaptionWithInfo(
        text = "One image per state.",
        title = "Pictogram art",
        detail = "PNG, JPEG, GIF, HEIC, WEBP or SVG. Photos are stored as PNG and " +
            "downscaled to ~2048 px. Files warn above 256 KiB and are refused above " +
            "2 MiB; SVG safety rules apply.",
    )

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingState by rememberSaveable { mutableStateOf<String?>(null) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val state = pendingState ?: return@rememberLauncherForActivityResult
        pendingState = null
        scope.launch {
            error = null
            when (val picked = preparePickedImage(context, uri)) {
                is PickedImage.Refused -> error = picked.message
                is PickedImage.Prepared -> {
                    notice = picked.image.warning
                    onSetImage(state, picked.image)
                }
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    for (state in GaugeEdits.PICTOGRAM_STATES) {
        val imageId = facts.pictogramImages[state]
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stateLabel(state),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    InfoHint(
                        title = "${stateLabel(state)} art",
                        detail = pictogramFallbackHint(state) +
                            (imageId?.let { "\nArt set: $it" } ?: ""),
                    )
                }
                Text(
                    if (imageId != null) "Art set" else "No art set",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = {
                    error = null
                    pendingState = state
                    picker.launch(arrayOf("image/*", "image/svg+xml"))
                }) {
                    Text(if (imageId == null) "Choose…" else "Replace…")
                }
                if (imageId != null) {
                    TextButton(onClick = {
                        error = null
                        notice = null
                        onSetImage(state, null)
                    }) {
                        Text("Remove")
                    }
                }
            }
        }
    }

    EditorMessage(
        text = notice,
        color = MaterialTheme.colorScheme.tertiary,
    )
    EditorMessage(text = error ?: message)
}

/**
 * One tri-state override row: the model's fields are optional booleans and a
 * three-valued alignment, so "Default" is a real choice that removes the
 * override, next to the concrete values.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> TypographyChoice(
    label: String,
    options: List<Pair<String, T?>>,
    selected: T?,
    onSelect: (T?) -> Unit,
) {
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(4.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (name, value) ->
            FilterChip(
                selected = selected == value,
                onClick = { onSelect(value) },
                label = { Text(name) },
            )
        }
    }
}

@Composable
private fun ValeRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
    ) {
        Text(
            label,
            modifier = Modifier.weight(0.4f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            value.ifBlank { "—" },
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
        )
    }
}

/** Read-only group jitter with human boundary names, never the raw JSON tokens. */
internal fun jitterText(jitter: Map<String, Double?>): String =
    Thresholds.BOUNDARIES
        .mapNotNull { boundary -> jitter[boundary]?.let { "${stateLabel(boundary)} ${numberText(it)}" } }
        .joinToString(", ")
        .ifBlank { "1% of range" }

/**
 * Parses numeric field text, accepting both decimal marks (G-21).
 *
 * Keyboard strategy: numeric fields keep `KeyboardType.Decimal` (the closest
 * standard numeric keypad and the only one with a decimal separator); most
 * device IMEs also expose `-` there, and where an IME omits it a negative
 * value can still be pasted. Normalising `,` to `.` here means a locale IME
 * that types a comma works too, and finite values only are accepted.
 */
internal fun parseNumber(text: String): Double? = EditTransform.parse(text)

/** A stored number as the field shows it: 0.0 reads as "0", not "0.0". */
internal fun numberText(value: Double?): String = when {
    value == null -> ""
    value == value.toLong().toDouble() -> value.toLong().toString()
    else -> value.toString()
}
