package dev.gyattodash.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.gyattodash.decoder.AttributeSubset
import dev.gyattodash.decoder.GroupEdits

/** Which z-order commands can change the current selection's effective order. */
internal data class ZOrderEnablement(
    val bringForward: Boolean = false,
    val sendBackward: Boolean = false,
    val bringToFront: Boolean = false,
    val sendToBack: Boolean = false,
)

/** Everything the Edit bubble pages draw; derived by DashboardScreen each composition. */
internal data class EditBubbleUi(
    val page: EditBubblePage = EditBubblePage.Root,
    val selectionCount: Int = 0,
    val anchorKey: String? = null,
    val anchorName: String? = null,
    val note: String? = null,
    val canReset: Boolean = false,
    val gridOn: Boolean = false,
    val canAlign: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val dirty: Boolean = false,
    val savedFlash: Boolean = false,
    val layoutTarget: String = "landscape",
    val snapOn: Boolean = true,
    /** Every selected placement is locked (the Lock action offers Unlock). */
    val locked: Boolean = false,
    val anchorLocked: Boolean = false,
    val canPastePlacement: Boolean = false,
    /** How many copied gauges the placement clipboard holds (root Paste row). */
    val placementClipboardCount: Int = 0,
    val canAlignToAnchor: Boolean = false,
    val canDistribute: Boolean = false,
    val canMatchSize: Boolean = false,
    val selectionLocked: Boolean = false,
    val canPasteAttributes: Boolean = false,
    val canResetOverrides: Boolean = false,
    val zOrder: ZOrderEnablement = ZOrderEnablement(),
    val groupState: GroupEdits.SelectionState? = null,
    val transformRect: LayoutRect? = null,
    val aspectMode: AspectMode = AspectMode.Locked,
)

/** The Edit bubble's action callbacks; each routes to one DashboardState action. */
internal class EditBubbleActions(
    val onLayoutTarget: (String) -> Unit = {},
    val onDone: () -> Unit = {},
    val onUndo: () -> Unit = {},
    val onRedo: () -> Unit = {},
    val onSave: () -> Unit = {},
    val onToggleGrid: () -> Unit = {},
    val onAlign: (AlignCommand) -> Unit = {},
    val onBackground: () -> Unit = {},
    val onResetAll: () -> Unit = {},
    val onAddGauge: () -> Unit = {},
    val onBack: () -> Unit = {},
    /** Root's selection entry opens its pure target page (Gauge actions or Selection). */
    val onOpenSelectionPage: (EditBubblePage) -> Unit = {},
    val onToggleSnap: () -> Unit = {},
    val onCopy: () -> Unit = {},
    val onPaste: () -> Unit = {},
    val onDuplicate: () -> Unit = {},
    val onDelete: () -> Unit = {},
    val onAttributes: () -> Unit = {},
    val onTransform: () -> Unit = {},
    val onCopyAttributes: () -> Unit = {},
    val onPasteAttributes: () -> Unit = {},
    val onPasteSpecial: () -> Unit = {},
    val onBringForward: () -> Unit = {},
    val onSendBackward: () -> Unit = {},
    val onBringToFront: () -> Unit = {},
    val onSendToBack: () -> Unit = {},
    val onToggleLock: () -> Unit = {},
    val onResetOverrides: () -> Unit = {},
    val onAlignToAnchor: (AnchorAlignCommand) -> Unit = {},
    val onDistribute: (Boolean) -> Unit = {},
    val onMatchSize: (MatchSize) -> Unit = {},
    val onGroup: () -> Unit = {},
    val onUngroup: () -> Unit = {},
    val onApplyTransform: (LayoutRect) -> String? = { null },
    val onResetLayout: () -> Unit = {},
    val onAspectMode: (AspectMode) -> Unit = {},
    val onPasteSubset: (AttributeSubset) -> Unit = {},
)

/**
 * Root's selection-page entry model (Spec #150): hidden with nothing selected;
 * one selected gauge opens Gauge actions labelled "Gauge actions", while two or
 * more open Selection labelled "Selection · N selected".
 */
internal data class RootSelectionEntryModel(
    val visible: Boolean,
    val label: String,
    val targetPage: EditBubblePage?,
)

/** Pure Root selection-page entry decision for [selectionCount] selected gauges. */
internal fun rootSelectionEntry(selectionCount: Int): RootSelectionEntryModel {
    if (selectionCount <= 0) {
        return RootSelectionEntryModel(visible = false, label = "", targetPage = null)
    }
    val label = if (selectionCount == 1) {
        "Gauge actions"
    } else {
        "Selection · $selectionCount selected"
    }
    return RootSelectionEntryModel(
        visible = true,
        label = label,
        targetPage = EditSelection.pageForSelection(selectionCount),
    )
}

/** The actions the pinned Edit bubble header can pin (Spec #150). */
internal enum class BubbleHeaderAction {
    Back,
    Undo,
    Redo,
}

/**
 * The pinned single-row header plan for one [EditBubblePage]: its single-line
 * title, which actions are visible, and the Undo/Redo enabled states. Undo and
 * Redo are pinned on every page; Back is present on every subpage; Root shows
 * the title plus Undo/Redo only. The scrolling body never repeats them.
 */
internal data class EditBubbleHeaderModel(
    val title: String,
    val actions: List<BubbleHeaderAction>,
    val canUndo: Boolean,
    val canRedo: Boolean,
) {
    val showsBack: Boolean get() = BubbleHeaderAction.Back in actions
    val showsUndo: Boolean get() = BubbleHeaderAction.Undo in actions
    val showsRedo: Boolean get() = BubbleHeaderAction.Redo in actions
}

/** Pure pinned-header model for [page] and [ui], used by the panel's header row. */
internal fun editBubbleHeaderModel(
    page: EditBubblePage,
    ui: EditBubbleUi,
): EditBubbleHeaderModel {
    val title = when (page) {
        EditBubblePage.Root -> editBubbleRootTitle(ui.anchorName)
        EditBubblePage.GaugeActions -> ui.anchorName?.let { "Editing $it" } ?: "Gauge actions"
        EditBubblePage.Selection -> "${ui.selectionCount} selected · anchor ${ui.anchorName ?: "gauge"}"
        EditBubblePage.Transform -> "Transform ${ui.anchorName ?: "gauge"}"
        EditBubblePage.PasteSpecial -> "Paste special"
    }
    val actions = listOfNotNull(
        if (page != EditBubblePage.Root) BubbleHeaderAction.Back else null,
        BubbleHeaderAction.Undo,
        BubbleHeaderAction.Redo,
    )
    return EditBubbleHeaderModel(
        title = title,
        actions = actions,
        canUndo = ui.canUndo,
        canRedo = ui.canRedo,
    )
}

@Composable
private fun BubbleSectionHeader(
    title: String,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = BUBBLE_TOUCH_TARGET_DP.dp)
            .clip(MaterialTheme.shapes.medium)
            .clickable(
                onClickLabel = if (expanded) "Collapse $title" else "Expand $title",
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            }
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Icon(
            if (expanded) {
                Icons.Filled.KeyboardArrowUp
            } else {
                Icons.Filled.KeyboardArrowDown
            },
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .size(20.dp)
                .clearAndSetSemantics {},
        )
    }
}

/**
 * One collapsible section on a selection-driven page: a 48 dp header with a
 * chevron and expanded/collapsed state semantics, and an animated body whose
 * actions stay grouped with the panel's compact gap.
 */
@Composable
private fun CollapsibleBubbleSection(
    page: EditBubblePage,
    section: BubbleSectionId,
    sectionState: BubbleSectionState,
    onToggleSection: (EditBubblePage, BubbleSectionId) -> Unit,
    content: @Composable () -> Unit,
) {
    val expanded = sectionState.isExpanded(page, section)
    BubbleSectionHeader(
        title = section.title,
        expanded = expanded,
        onClick = { onToggleSection(page, section) },
    )
    AnimatedVisibility(
        visible = expanded,
        enter = fadeIn(tween(durationMillis = 160)) + expandVertically(
            animationSpec = tween(durationMillis = 180),
        ),
        exit = fadeOut(tween(durationMillis = 100)) + shrinkVertically(
            animationSpec = tween(durationMillis = 140),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(BUBBLE_PANEL_GAP_DP.dp),
        ) {
            content()
        }
    }
}

@Composable
internal fun BubbleCaption(text: String) {
    Text(
        text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun BubbleMenuItem(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) },
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp),
    )
}

@Composable
private fun LockAction(ui: EditBubbleUi, actions: EditBubbleActions, modifier: Modifier) {
    BubbleAction(
        label = if (ui.locked) "Unlock" else "Lock",
        active = ui.locked,
        onClick = actions.onToggleLock,
        modifier = modifier,
    ) { BubbleIcon(Icons.Filled.Lock) }
}

@Composable
private fun SnapAction(ui: EditBubbleUi, actions: EditBubbleActions, modifier: Modifier) {
    BubbleAction(
        label = if (ui.snapOn) "Snap on" else "Snap off",
        active = ui.snapOn,
        onClick = actions.onToggleSnap,
        modifier = modifier,
    ) { BubbleIcon(painterResource(R.drawable.ic_grid)) }
}

@Composable
private fun ZOrderActions(
    ui: EditBubbleUi,
    actions: EditBubbleActions,
    modifier: Modifier = Modifier,
) {
    BubbleActionPair(
        first = { actionModifier ->
            BubbleAction(
                label = "Bring forward",
                enabled = ui.zOrder.bringForward,
                onClick = actions.onBringForward,
                modifier = actionModifier,
            ) { BubbleIcon(Icons.Filled.KeyboardArrowUp) }
        },
        second = { actionModifier ->
            BubbleAction(
                label = "Send backward",
                enabled = ui.zOrder.sendBackward,
                onClick = actions.onSendBackward,
                modifier = actionModifier,
            ) { BubbleIcon(Icons.Filled.KeyboardArrowDown) }
        },
    )
    BubbleActionPair(
        first = { actionModifier ->
            BubbleAction(
                label = "Bring to front",
                enabled = ui.zOrder.bringToFront,
                onClick = actions.onBringToFront,
                modifier = actionModifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_upload)) }
        },
        second = { actionModifier ->
            BubbleAction(
                label = "Send to back",
                enabled = ui.zOrder.sendToBack,
                onClick = actions.onSendToBack,
                modifier = actionModifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_download)) }
        },
    )
}

@Composable
private fun CopyPasteSectionContent(
    ui: EditBubbleUi,
    actions: EditBubbleActions,
) {
    // The section is "Copy & paste"; the separate Attributes button on the
    // Gauge actions page still opens the gauge editor (E-05, GLOSSARY term).
    BubbleActionPair(
        first = { actionModifier ->
            BubbleAction(
                label = "Copy attributes",
                onClick = actions.onCopyAttributes,
                modifier = actionModifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_content_copy)) }
        },
        second = { actionModifier ->
            BubbleAction(
                label = "Paste attributes",
                enabled = ui.canPasteAttributes,
                onClick = actions.onPasteAttributes,
                modifier = actionModifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_content_copy)) }
        },
    )
    BubbleAction(
        label = "Paste special…",
        enabled = ui.canPasteAttributes,
        onClick = actions.onPasteSpecial,
        modifier = Modifier.fillMaxWidth(),
    ) { BubbleIcon(painterResource(R.drawable.ic_auto_awesome)) }
}

@Composable
private fun ClipboardSectionContent(ui: EditBubbleUi, actions: EditBubbleActions) {
    BubbleActionPair(
        first = { actionModifier ->
            BubbleAction(
                label = "Copy",
                onClick = actions.onCopy,
                modifier = actionModifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_content_copy)) }
        },
        second = { actionModifier ->
            BubbleAction(
                label = "Paste",
                enabled = ui.canPastePlacement,
                onClick = actions.onPaste,
                modifier = actionModifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_content_copy)) }
        },
    )
    BubbleActionPair(
        first = { actionModifier ->
            BubbleAction(
                label = "Duplicate",
                onClick = actions.onDuplicate,
                modifier = actionModifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_add)) }
        },
        second = { actionModifier ->
            BubbleAction(
                label = "Delete",
                tone = BubbleTone.Destructive,
                onClick = actions.onDelete,
                modifier = actionModifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_delete)) }
        },
    )
}

@Composable
private fun ArrangeSectionContent(ui: EditBubbleUi, actions: EditBubbleActions) {
    ZOrderActions(ui, actions)
}

@Composable
private fun PlacementSectionContent(
    ui: EditBubbleUi,
    actions: EditBubbleActions,
    showResetOverrides: Boolean,
) {
    BubbleActionPair(
        first = { actionModifier -> LockAction(ui, actions, actionModifier) },
        second = { actionModifier -> SnapAction(ui, actions, actionModifier) },
    )
    if (showResetOverrides) {
        BubbleAction(
            label = "Reset overrides",
            enabled = ui.canResetOverrides,
            onClick = actions.onResetOverrides,
            modifier = Modifier.fillMaxWidth(),
        ) { BubbleIcon(painterResource(R.drawable.ic_reset)) }
    }
}

@Composable
private fun AlignGroupSectionContent(
    ui: EditBubbleUi,
    actions: EditBubbleActions,
    alignOpen: Boolean,
    alignExpanded: Boolean,
    onAlignOpenChange: (Boolean) -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        BubbleAction(
            label = "Align",
            enabled = ui.canAlignToAnchor,
            active = alignOpen,
            onClick = { onAlignOpenChange(true) },
            tone = BubbleTone.Tonal,
            modifier = Modifier.fillMaxWidth(),
        ) { BubbleIcon(painterResource(R.drawable.ic_align)) }
        DropdownMenu(
            expanded = alignOpen && ui.canAlignToAnchor && alignExpanded,
            onDismissRequest = { onAlignOpenChange(false) },
        ) {
            AnchorAlignCommand.entries.forEach { command ->
                BubbleMenuItem(
                    label = anchorAlignLabel(command),
                    enabled = ui.canAlignToAnchor,
                    onClick = {
                        actions.onAlignToAnchor(command)
                        onAlignOpenChange(false)
                    },
                )
            }
            HorizontalDivider()
            BubbleMenuItem(
                label = "Distribute horizontally",
                enabled = ui.canDistribute,
                onClick = {
                    actions.onDistribute(true)
                    onAlignOpenChange(false)
                },
            )
            BubbleMenuItem(
                label = "Distribute vertically",
                enabled = ui.canDistribute,
                onClick = {
                    actions.onDistribute(false)
                    onAlignOpenChange(false)
                },
            )
            HorizontalDivider()
            MatchSize.entries.forEach { match ->
                BubbleMenuItem(
                    label = matchSizeLabel(match),
                    enabled = ui.canMatchSize,
                    onClick = {
                        actions.onMatchSize(match)
                        onAlignOpenChange(false)
                    },
                )
            }
        }
    }
    BubbleActionPair(
        first = { actionModifier ->
            BubbleAction(
                label = "Group",
                enabled = ui.groupState?.canGroup == true,
                onClick = actions.onGroup,
                modifier = actionModifier,
            ) { BubbleIcon(painterResource(R.drawable.ic_dashboard)) }
        },
        second = { actionModifier ->
            BubbleAction(
                label = "Ungroup",
                enabled = ui.groupState?.canUngroup == true,
                onClick = actions.onUngroup,
                modifier = actionModifier,
            ) { BubbleIcon(Icons.Filled.Clear) }
        },
    )
    if (ui.selectionLocked) BubbleCaption(LOCKED_SELECTION_CAPTION)
    groupCaption(ui.groupState)?.let { BubbleCaption(it) }
}

@Composable
internal fun GaugeActionsBubblePage(
    ui: EditBubbleUi,
    actions: EditBubbleActions,
    sectionState: BubbleSectionState,
    onToggleSection: (EditBubblePage, BubbleSectionId) -> Unit,
) {
    CollapsibleBubbleSection(
        page = EditBubblePage.GaugeActions,
        section = BubbleSectionId.Gauge,
        sectionState = sectionState,
        onToggleSection = onToggleSection,
    ) {
        BubbleActionPair(
            first = { actionModifier ->
                BubbleAction(
                    label = "Attributes",
                    onClick = actions.onAttributes,
                    modifier = actionModifier,
                ) { BubbleIcon(painterResource(R.drawable.ic_tune)) }
            },
            second = { actionModifier ->
                BubbleAction(
                    label = "Transform",
                    onClick = actions.onTransform,
                    modifier = actionModifier,
                ) { BubbleIcon(painterResource(R.drawable.ic_aspect)) }
            },
        )
    }

    CollapsibleBubbleSection(
        page = EditBubblePage.GaugeActions,
        section = BubbleSectionId.CopyPaste,
        sectionState = sectionState,
        onToggleSection = onToggleSection,
    ) {
        CopyPasteSectionContent(ui, actions)
    }

    CollapsibleBubbleSection(
        page = EditBubblePage.GaugeActions,
        section = BubbleSectionId.Clipboard,
        sectionState = sectionState,
        onToggleSection = onToggleSection,
    ) {
        ClipboardSectionContent(ui, actions)
    }

    CollapsibleBubbleSection(
        page = EditBubblePage.GaugeActions,
        section = BubbleSectionId.Arrange,
        sectionState = sectionState,
        onToggleSection = onToggleSection,
    ) {
        ArrangeSectionContent(ui, actions)
    }

    CollapsibleBubbleSection(
        page = EditBubblePage.GaugeActions,
        section = BubbleSectionId.Placement,
        sectionState = sectionState,
        onToggleSection = onToggleSection,
    ) {
        PlacementSectionContent(ui, actions, showResetOverrides = true)
    }
}

@Composable
internal fun SelectionBubblePage(
    ui: EditBubbleUi,
    actions: EditBubbleActions,
    sectionState: BubbleSectionState,
    onToggleSection: (EditBubblePage, BubbleSectionId) -> Unit,
) {
    val alignExpanded = sectionState.isExpanded(
        EditBubblePage.Selection,
        BubbleSectionId.AlignGroup,
    )
    var alignOpen by remember { mutableStateOf(false) }
    LaunchedEffect(ui.selectionCount, ui.canAlignToAnchor) {
        if (!ui.canAlignToAnchor) alignOpen = false
    }
    LaunchedEffect(alignExpanded) {
        if (!alignExpanded) alignOpen = false
    }

    CollapsibleBubbleSection(
        page = EditBubblePage.Selection,
        section = BubbleSectionId.AlignGroup,
        sectionState = sectionState,
        onToggleSection = onToggleSection,
    ) {
        AlignGroupSectionContent(
            ui = ui,
            actions = actions,
            alignOpen = alignOpen,
            alignExpanded = alignExpanded,
            onAlignOpenChange = { alignOpen = it },
        )
    }

    CollapsibleBubbleSection(
        page = EditBubblePage.Selection,
        section = BubbleSectionId.Clipboard,
        sectionState = sectionState,
        onToggleSection = onToggleSection,
    ) {
        ClipboardSectionContent(ui, actions)
    }

    CollapsibleBubbleSection(
        page = EditBubblePage.Selection,
        section = BubbleSectionId.CopyPaste,
        sectionState = sectionState,
        onToggleSection = onToggleSection,
    ) {
        CopyPasteSectionContent(ui, actions)
    }

    CollapsibleBubbleSection(
        page = EditBubblePage.Selection,
        section = BubbleSectionId.Arrange,
        sectionState = sectionState,
        onToggleSection = onToggleSection,
    ) {
        ArrangeSectionContent(ui, actions)
    }

    CollapsibleBubbleSection(
        page = EditBubblePage.Selection,
        section = BubbleSectionId.Placement,
        sectionState = sectionState,
        onToggleSection = onToggleSection,
    ) {
        PlacementSectionContent(ui, actions, showResetOverrides = false)
    }
}

@Composable
internal fun PasteSpecialBubblePage(ui: EditBubbleUi, actions: EditBubbleActions) {
    BubbleCaption(
        if (ui.selectionCount == 1) {
            "Choose what to paste into this gauge."
        } else {
            "Choose what to paste into ${ui.selectionCount} gauges."
        },
    )
    val choices = listOf(
        Triple(AttributeSubset.Look, "Look", R.drawable.ic_auto_awesome),
        Triple(AttributeSubset.Motion, "Motion", R.drawable.ic_refresh),
        Triple(AttributeSubset.Data, "Data", R.drawable.ic_tune),
        Triple(AttributeSubset.All, "All", R.drawable.ic_content_copy),
    )
    choices.forEach { (subset, label, icon) ->
        BubbleAction(
            label = label,
            onClick = { actions.onPasteSubset(subset) },
            modifier = Modifier.fillMaxWidth(),
        ) { BubbleIcon(painterResource(icon)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransformBubblePage(ui: EditBubbleUi, actions: EditBubbleActions) {
    val current = ui.transformRect
    val editable = current != null && !ui.anchorLocked
    val xField = remember { TransformFieldState() }
    val yField = remember { TransformFieldState() }
    val wField = remember { TransformFieldState() }
    val hField = remember { TransformFieldState() }
    var error by remember { mutableStateOf<String?>(null) }
    var applied by remember { mutableStateOf(false) }

    LaunchedEffect(ui.anchorKey) {
        applied = false
        error = null
    }
    LaunchedEffect(ui.anchorKey, current) {
        val percent = current?.let { EditGeometry.toPercent(it) }
        xField.reset(percent?.let { EditTransform.formatDisplay(it.x) } ?: "")
        yField.reset(percent?.let { EditTransform.formatDisplay(it.y) } ?: "")
        wField.reset(percent?.let { EditTransform.formatDisplay(it.w) } ?: "")
        hField.reset(percent?.let { EditTransform.formatDisplay(it.h) } ?: "")
        error = null
    }

    val twoColumn = LocalBubbleTwoColumn.current
    val onEdit: (TransformFieldState, String) -> Unit = { field, value ->
        field.edit(value)
        error = null
        applied = false
    }
    if (twoColumn) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(BUBBLE_ACTION_GAP_DP.dp),
        ) {
            PercentField("X %", xField.text, editable, Modifier.weight(1f)) { onEdit(xField, it) }
            PercentField("Y %", yField.text, editable, Modifier.weight(1f)) { onEdit(yField, it) }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(BUBBLE_ACTION_GAP_DP.dp),
        ) {
            PercentField("W %", wField.text, editable, Modifier.weight(1f)) { onEdit(wField, it) }
            PercentField("H %", hField.text, editable, Modifier.weight(1f)) { onEdit(hField, it) }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(BUBBLE_ACTION_GAP_DP.dp)) {
            PercentField("X %", xField.text, editable, Modifier.fillMaxWidth()) { onEdit(xField, it) }
            PercentField("Y %", yField.text, editable, Modifier.fillMaxWidth()) { onEdit(yField, it) }
            PercentField("W %", wField.text, editable, Modifier.fillMaxWidth()) { onEdit(wField, it) }
            PercentField("H %", hField.text, editable, Modifier.fillMaxWidth()) { onEdit(hField, it) }
        }
    }
    error?.let { message ->
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
    if (error == null && applied) {
        Text(
            "Applied",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
    Button(
        onClick = {
            val rect = current ?: return@Button
            // Untouched fields pass blank so the exact stored value survives
            // even though the display text is compact (E-06).
            when (
                val outcome = EditTransform.apply(
                    current = rect,
                    xText = xField.submitted(),
                    yText = yField.submitted(),
                    wText = wField.submitted(),
                    hText = hField.submitted(),
                    snap = ui.snapOn,
                )
            ) {
                is TransformOutcome.Refused -> {
                    error = outcome.message
                    applied = false
                }
                is TransformOutcome.Rect -> {
                    val refusal = actions.onApplyTransform(outcome.rect)
                    error = refusal
                    applied = refusal == null
                }
            }
        },
        enabled = editable,
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Apply") }

    OutlinedButton(
        onClick = actions.onResetLayout,
        enabled = editable,
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Reset position & size") }

    if (ui.anchorLocked) {
        BubbleCaption(LOCKED_TRANSFORM_CAPTION)
    }

    Text(
        "Aspect mode",
        modifier = Modifier.padding(start = 4.dp, top = 2.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(BUBBLE_ACTION_GAP_DP.dp),
        verticalArrangement = Arrangement.spacedBy(BUBBLE_ACTION_GAP_DP.dp),
    ) {
        AspectMode.entries.forEach { mode ->
            FilterChip(
                selected = ui.aspectMode == mode,
                onClick = { actions.onAspectMode(mode) },
                label = { Text(aspectModeTitle(mode)) },
            )
        }
    }

    SnapAction(ui, actions, Modifier.fillMaxWidth())
}

/**
 * One Transform page field's draft: its text and whether the user edited it.
 * [submitted] blanks an untouched field so Apply keeps the exact stored value
 * (E-06) while an edited field (even cleared) sends its typed text.
 */
private class TransformFieldState {
    var text by mutableStateOf("")
    var dirty by mutableStateOf(false)

    fun reset(value: String) {
        text = value
        dirty = false
    }

    fun edit(value: String) {
        text = value
        dirty = true
    }

    fun submitted(): String = if (dirty) text else ""
}

@Composable
private fun PercentField(
    label: String,
    value: String,
    enabled: Boolean,
    modifier: Modifier,
    onChange: (String) -> Unit,
) {
    var fieldValue by remember { mutableStateOf(TextFieldValue(value)) }
    var hadFocus by remember { mutableStateOf(false) }
    LaunchedEffect(value) {
        if (fieldValue.text != value) fieldValue = TextFieldValue(value)
    }
    OutlinedTextField(
        value = fieldValue,
        onValueChange = {
            fieldValue = it
            onChange(it.text)
        },
        modifier = modifier.onFocusChanged { state ->
            if (state.isFocused && !hadFocus) {
                // Select the whole value on focus so typing replaces the
                // prefilled number instead of appending to it (E-06).
                fieldValue = fieldValue.copy(
                    selection = TextRange(0, fieldValue.text.length),
                )
            }
            hadFocus = state.isFocused
        },
        enabled = enabled,
        singleLine = true,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}

internal fun anchorAlignLabel(command: AnchorAlignCommand): String = when (command) {
    AnchorAlignCommand.Left -> "Align left"
    AnchorAlignCommand.Right -> "Align right"
    AnchorAlignCommand.Top -> "Align top"
    AnchorAlignCommand.Bottom -> "Align bottom"
    AnchorAlignCommand.CenterVertically -> "Center vertically"
    AnchorAlignCommand.CenterHorizontally -> "Center horizontally"
}

internal fun matchSizeLabel(match: MatchSize): String = when (match) {
    MatchSize.Width -> "Match width"
    MatchSize.Height -> "Match height"
    MatchSize.Size -> "Match size"
}

internal fun aspectModeTitle(mode: AspectMode): String = when (mode) {
    AspectMode.Locked -> "Locked"
    AspectMode.Free -> "Free"
    AspectMode.Width -> "Width"
    AspectMode.Height -> "Height"
}

internal fun groupCaption(state: GroupEdits.SelectionState?): String? = when {
    state == null -> null
    !state.canGroup -> state.hint
    state.anchorGroupId != null -> "Joins “${state.anchorGroupId}”"
    else -> null
}

/** Why Root's frame Align control is disabled, or null when it is enabled (E-04). */
internal fun rootAlignHint(ui: EditBubbleUi): String? = when {
    ui.canAlign -> null
    ui.anchorLocked -> LOCKED_TRANSFORM_CAPTION
    ui.selectionCount == 0 -> "Select a gauge to align."
    else -> null
}

/** Why Root's Reset to baseline control is disabled, or null when it is enabled (E-04). */
internal fun rootResetHint(ui: EditBubbleUi): String? =
    if (ui.canReset) null else "Nothing to reset."
