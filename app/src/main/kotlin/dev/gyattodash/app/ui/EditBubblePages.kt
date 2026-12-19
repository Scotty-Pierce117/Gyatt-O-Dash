package dev.gyattodash.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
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

@Composable
private fun BubblePageHeader(
    title: String,
    onBack: () -> Unit,
    note: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 4.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            note?.let { message ->
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BubbleSection(title: String) {
    Text(
        title,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun BubbleCaption(text: String) {
    Text(
        text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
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
    ) {
        BubbleIcon(
            painterResource(
                if (ui.locked) R.drawable.ic_lock_open else R.drawable.ic_lock,
            ),
        )
    }
}

@Composable
private fun SnapAction(ui: EditBubbleUi, actions: EditBubbleActions, modifier: Modifier) {
    BubbleAction(
        label = if (ui.snapOn) "Snap on" else "Snap off",
        active = ui.snapOn,
        onClick = actions.onToggleSnap,
        modifier = modifier,
    ) { BubbleIcon(painterResource(R.drawable.ic_snap)) }
}

@Composable
private fun ZOrderActions(
    ui: EditBubbleUi,
    actions: EditBubbleActions,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        BubbleAction(
            label = "Bring forward",
            enabled = ui.zOrder.bringForward,
            onClick = actions.onBringForward,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_forward)) }
        BubbleAction(
            label = "Send backward",
            enabled = ui.zOrder.sendBackward,
            onClick = actions.onSendBackward,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_backward)) }
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        BubbleAction(
            label = "Bring to front",
            enabled = ui.zOrder.bringToFront,
            onClick = actions.onBringToFront,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_to_front)) }
        BubbleAction(
            label = "Send to back",
            enabled = ui.zOrder.sendToBack,
            onClick = actions.onSendToBack,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_to_back)) }
    }
}

@Composable
internal fun GaugeActionsBubblePage(ui: EditBubbleUi, actions: EditBubbleActions) {
    BubblePageHeader(
        title = ui.anchorName?.let { "Editing $it" } ?: "Gauge actions",
        onBack = actions.onBack,
        note = ui.note,
    )

    BubbleSection("Gauge")
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        BubbleAction(
            label = "Attributes",
            onClick = actions.onAttributes,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_tune)) }
        BubbleAction(
            label = "Transform",
            onClick = actions.onTransform,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_aspect)) }
    }

    BubbleSection("Attributes")
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        BubbleAction(
            label = "Copy attributes",
            onClick = actions.onCopyAttributes,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_content_copy)) }
        BubbleAction(
            label = "Paste attributes",
            enabled = ui.canPasteAttributes,
            onClick = actions.onPasteAttributes,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_paste)) }
    }
    BubbleAction(
        label = "Paste special…",
        enabled = ui.canPasteAttributes,
        onClick = actions.onPasteSpecial,
        modifier = Modifier.fillMaxWidth(),
    ) { BubbleIcon(painterResource(R.drawable.ic_auto_awesome)) }

    BubbleSection("Clipboard")
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        BubbleAction(
            label = "Copy",
            onClick = actions.onCopy,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_content_copy)) }
        BubbleAction(
            label = "Paste",
            enabled = ui.canPastePlacement,
            onClick = actions.onPaste,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_paste)) }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        BubbleAction(
            label = "Duplicate",
            onClick = actions.onDuplicate,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_duplicate)) }
        BubbleAction(
            label = "Delete",
            tone = BubbleTone.Destructive,
            onClick = actions.onDelete,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_delete)) }
    }

    BubbleSection("Arrange")
    ZOrderActions(ui, actions)

    BubbleSection("Placement")
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        LockAction(ui, actions, Modifier.weight(1f))
        SnapAction(ui, actions, Modifier.weight(1f))
    }
    BubbleAction(
        label = "Reset overrides",
        enabled = ui.canResetOverrides,
        onClick = actions.onResetOverrides,
        modifier = Modifier.fillMaxWidth(),
    ) { BubbleIcon(painterResource(R.drawable.ic_reset)) }
}

@Composable
internal fun SelectionBubblePage(ui: EditBubbleUi, actions: EditBubbleActions) {
    BubblePageHeader(
        title = "${ui.selectionCount} selected · anchor ${ui.anchorName ?: "gauge"}",
        onBack = actions.onBack,
        note = ui.note,
    )

    BubbleSection("Align & group")
    var alignOpen by remember { mutableStateOf(false) }
    LaunchedEffect(ui.selectionCount) {
        if (ui.selectionCount < 2) alignOpen = false
    }
    Box(modifier = Modifier.fillMaxWidth()) {
        BubbleAction(
            label = "Align",
            enabled = ui.selectionCount >= 2,
            active = alignOpen,
            onClick = { alignOpen = true },
            tone = BubbleTone.Tonal,
            modifier = Modifier.fillMaxWidth(),
        ) { BubbleIcon(painterResource(R.drawable.ic_align)) }
        DropdownMenu(
            expanded = alignOpen && ui.selectionCount >= 2,
            onDismissRequest = { alignOpen = false },
        ) {
            AnchorAlignCommand.entries.forEach { command ->
                BubbleMenuItem(
                    label = anchorAlignLabel(command),
                    enabled = ui.selectionCount >= 2,
                    onClick = {
                        actions.onAlignToAnchor(command)
                        alignOpen = false
                    },
                )
            }
            HorizontalDivider()
            BubbleMenuItem(
                label = "Distribute horizontally",
                enabled = ui.selectionCount >= 3,
                onClick = {
                    actions.onDistribute(true)
                    alignOpen = false
                },
            )
            BubbleMenuItem(
                label = "Distribute vertically",
                enabled = ui.selectionCount >= 3,
                onClick = {
                    actions.onDistribute(false)
                    alignOpen = false
                },
            )
            HorizontalDivider()
            MatchSize.entries.forEach { match ->
                BubbleMenuItem(
                    label = matchSizeLabel(match),
                    enabled = ui.selectionCount >= 2,
                    onClick = {
                        actions.onMatchSize(match)
                        alignOpen = false
                    },
                )
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        BubbleAction(
            label = "Group",
            enabled = ui.groupState?.canGroup == true,
            onClick = actions.onGroup,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_group)) }
        BubbleAction(
            label = "Ungroup",
            enabled = ui.groupState?.canUngroup == true,
            onClick = actions.onUngroup,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_ungroup)) }
    }
    groupCaption(ui.groupState)?.let { BubbleCaption(it) }

    BubbleSection("Clipboard")
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        BubbleAction(
            label = "Copy",
            onClick = actions.onCopy,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_content_copy)) }
        BubbleAction(
            label = "Paste",
            enabled = ui.canPastePlacement,
            onClick = actions.onPaste,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_paste)) }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        BubbleAction(
            label = "Duplicate",
            onClick = actions.onDuplicate,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_duplicate)) }
        BubbleAction(
            label = "Delete",
            tone = BubbleTone.Destructive,
            onClick = actions.onDelete,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_delete)) }
    }

    BubbleSection("Attributes")
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        BubbleAction(
            label = "Copy attributes",
            onClick = actions.onCopyAttributes,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_content_copy)) }
        BubbleAction(
            label = "Paste attributes",
            enabled = ui.canPasteAttributes,
            onClick = actions.onPasteAttributes,
            modifier = Modifier.weight(1f),
        ) { BubbleIcon(painterResource(R.drawable.ic_paste)) }
    }
    BubbleAction(
        label = "Paste special…",
        enabled = ui.canPasteAttributes,
        onClick = actions.onPasteSpecial,
        modifier = Modifier.fillMaxWidth(),
    ) { BubbleIcon(painterResource(R.drawable.ic_auto_awesome)) }

    BubbleSection("Arrange")
    ZOrderActions(ui, actions)

    BubbleSection("Placement")
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        LockAction(ui, actions, Modifier.weight(1f))
        SnapAction(ui, actions, Modifier.weight(1f))
    }
}

@Composable
internal fun PasteSpecialBubblePage(ui: EditBubbleUi, actions: EditBubbleActions) {
    BubblePageHeader(title = "Paste special", onBack = actions.onBack, note = ui.note)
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

@Composable
internal fun TransformBubblePage(ui: EditBubbleUi, actions: EditBubbleActions) {
    BubblePageHeader(
        title = "Transform ${ui.anchorName ?: "gauge"}",
        onBack = actions.onBack,
        note = ui.note,
    )
    val current = ui.transformRect
    var xText by remember { mutableStateOf("") }
    var yText by remember { mutableStateOf("") }
    var wText by remember { mutableStateOf("") }
    var hText by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(ui.anchorKey, current) {
        if (current != null) {
            val percent = EditGeometry.toPercent(current)
            xText = EditTransform.format(percent.x)
            yText = EditTransform.format(percent.y)
            wText = EditTransform.format(percent.w)
            hText = EditTransform.format(percent.h)
            message = null
        } else {
            xText = ""
            yText = ""
            wText = ""
            hText = ""
            message = null
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        PercentField("X %", xText, current != null, Modifier.weight(1f)) {
            xText = it
            message = null
        }
        PercentField("Y %", yText, current != null, Modifier.weight(1f)) {
            yText = it
            message = null
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        PercentField("W %", wText, current != null, Modifier.weight(1f)) {
            wText = it
            message = null
        }
        PercentField("H %", hText, current != null, Modifier.weight(1f)) {
            hText = it
            message = null
        }
    }
    message?.let { error ->
        Text(
            error,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
    Button(
        onClick = {
            val rect = current ?: return@Button
            when (
                val outcome = EditTransform.apply(
                    current = rect,
                    xText = xText,
                    yText = yText,
                    wText = wText,
                    hText = hText,
                    snap = ui.snapOn,
                )
            ) {
                is TransformOutcome.Refused -> message = outcome.message
                is TransformOutcome.Rect -> message = actions.onApplyTransform(outcome.rect)
            }
        },
        enabled = current != null,
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Apply") }

    OutlinedButton(
        onClick = actions.onResetLayout,
        enabled = current != null,
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Reset position & size") }

    if (ui.anchorLocked) {
        BubbleCaption("Locked placement — unlock to drag or resize.")
    }

    Text(
        "Aspect mode",
        modifier = Modifier.padding(start = 4.dp, top = 2.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        AspectMode.entries.take(2).forEach { mode ->
            FilterChip(
                selected = ui.aspectMode == mode,
                onClick = { actions.onAspectMode(mode) },
                label = { Text(aspectModeTitle(mode)) },
                modifier = Modifier.weight(1f),
            )
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        AspectMode.entries.drop(2).forEach { mode ->
            FilterChip(
                selected = ui.aspectMode == mode,
                onClick = { actions.onAspectMode(mode) },
                label = { Text(aspectModeTitle(mode)) },
                modifier = Modifier.weight(1f),
            )
        }
    }

    SnapAction(ui, actions, Modifier.fillMaxWidth())
}

@Composable
private fun PercentField(
    label: String,
    value: String,
    enabled: Boolean,
    modifier: Modifier,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier,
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
