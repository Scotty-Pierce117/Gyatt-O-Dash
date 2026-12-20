package dev.gyattodash.app

import android.widget.Toast
import dev.gyattodash.decoder.AttributeSubset
import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.PlacementLocks
import dev.gyattodash.decoder.ZOrderCommand
import kotlinx.serialization.json.JsonObject

/**
 * The gauge-editing overhaul's action families ahead of the composable:
 * selection/clipboard/attributes/z-order/align-match-distribute/group/lock/
 * transform handlers, their undo/redo selection snapshots, and pure wiring
 * helpers. Kept as DashboardState extensions so [DashboardScreen.kt] stays a
 * manageable composable file without duplicating state.
 */

/**
 * Runs one edit-session action and records the pre-action selection snapshot
 * when the session's action serial actually advanced, keeping [selectionHistory]
 * aligned one-for-one with the edit session's own undo/redo log.
 */
internal inline fun <T> DashboardState.recordEditAction(block: () -> T): T {
    val before = currentSelectionSnapshot()
    val serialBefore = sessionSerial
    try {
        return block()
    } finally {
        if (sessionSerial != serialBefore) selectionHistory.record(before)
    }
}

internal fun DashboardState.toast(message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

internal fun DashboardState.clearClipboards() {
    placementClipboard = emptyList()
    attributeClipboard = null
}

internal fun DashboardState.selectedInstancesNow(): List<PlacedInstance> =
    session.selectedKeys.mapNotNull { key -> placed.firstOrNull { it.key == key } }

internal fun DashboardState.syncAspect() {
    aspect = if (session.selectedKeys.size == 1) {
        aspect.select(session.selectedKeys.firstOrNull())
    } else {
        aspect.select(null)
    }
}

internal fun DashboardState.replaceSelection(keys: List<String>) {
    session = session.copy(selectedKeys = keys).normalized()
    syncAspect()
}

/**
 * Selects every freshly created copy after Paste or Duplicate: all copies
 * only (the originals drop out), in copy order so the first copy is the
 * anchor, and opens the matching Edit bubble page (Selection for two or more,
 * Gauge actions for one) even when the action started from Root or an empty
 * page. The bubble is expanded so the new selection's page is visible.
 */
internal fun DashboardState.selectCopiedRefs(pageId: String, refs: List<String>) {
    val copied = EditMultiSelect.afterCopies(pageId, refs, multiSelectMode) ?: return
    session = session.copy(
        selectedKeys = copied.selectedKeys,
        bubblePage = copied.bubble.page,
        editorOpen = false,
        groupEditorOpen = false,
        pickerOpen = false,
    ).normalized()
    multiSelectMode = copied.multiSelectMode
    syncAspect()
    bubbleExpanded = copied.bubble.expanded
}

/**
 * Applies a pure gauge-selection transition, following the Edit bubble's
 * page rule for the new count without ever expanding or collapsing the bubble.
 */
private fun DashboardState.applyGaugeSelection(next: SelectionModeState) {
    val bubble = EditMultiSelect.bubbleForSelection(
        expanded = bubbleExpanded,
        page = session.bubblePage,
        selectedCount = next.selectedKeys.size,
    )
    session = session.copy(
        selectedKeys = next.selectedKeys,
        bubblePage = bubble.page,
    ).normalized()
    multiSelectMode = next.multiSelectMode
    syncAspect()
}

internal fun DashboardState.tapGauge(instance: PlacedInstance) {
    applyGaugeSelection(
        EditMultiSelect.tap(session.selectedKeys, multiSelectMode, instance.key),
    )
}

internal fun DashboardState.holdGauge(instance: PlacedInstance) {
    editorMessage = null
    paletteSaveMessage = null
    session = session.copy(
        editorOpen = false,
        groupEditorOpen = false,
        pickerOpen = false,
    )
    applyGaugeSelection(
        EditMultiSelect.hold(session.selectedKeys, multiSelectMode, instance.key),
    )
}

internal fun DashboardState.dragStartGauge(instance: PlacedInstance) {
    applyGaugeSelection(
        EditMultiSelect.dragStart(session.selectedKeys, multiSelectMode, instance.key),
    )
}

internal fun DashboardState.onEmptyTap() {
    val next = EditMultiSelect.emptyTap()
    val bubble = EditMultiSelect.bubbleAfterEmptyTap(bubbleExpanded)
    session = session.copy(
        selectedKeys = next.selectedKeys,
        bubblePage = bubble.page,
    ).normalized()
    multiSelectMode = next.multiSelectMode
    aspect = aspect.select(null)
}

/**
 * Back's multi-select mode exit: clears the selection, ends the mode and stays
 * in edit; bubble expansion is already collapsed by Back's earlier steps.
 */
internal fun DashboardState.exitMultiSelectMode() {
    val next = EditMultiSelect.exitMultiSelect()
    val bubble = EditMultiSelect.bubbleAfterEmptyTap(bubbleExpanded)
    session = session.copy(
        selectedKeys = next.selectedKeys,
        bubblePage = bubble.page,
    ).normalized()
    multiSelectMode = next.multiSelectMode
    aspect = aspect.select(null)
}

internal fun DashboardState.gaugeInteraction() {
    // Gauge touches never expand or collapse the Edit bubble (Spec #140);
    // the handle is the explicit expand/collapse control.
}

internal fun DashboardState.cycleAspect() {
    val key = session.selectedKeys.firstOrNull() ?: return
    aspect = aspect.select(key).cycle()
}

internal fun DashboardState.setAspectMode(mode: AspectMode) {
    val key = session.selectedKeys.firstOrNull() ?: return
    aspect = aspect.select(key).copy(mode = mode)
}

/**
 * Handle tap/drag: expanding opens the selection-driven page (Gauge actions
 * for one selected gauge, Selection for two or more, Root when nothing is
 * selected); collapsing resets the page to Root while keeping the selection.
 * Opening or collapsing via the handle keeps multi-select mode active.
 */
internal fun DashboardState.changeBubbleExpanded(expanded: Boolean) {
    val bubble = EditMultiSelect.bubbleAfterHandle(expanded, session.selectedKeys.size)
    session = session.copy(bubblePage = bubble.page).normalized()
    bubbleExpanded = bubble.expanded
    syncAspect()
}

internal fun DashboardState.collapseBubble() {
    val bubble = EditMultiSelect.bubbleAfterHandle(expanded = false, session.selectedKeys.size)
    session = session.copy(bubblePage = bubble.page).normalized()
    bubbleExpanded = bubble.expanded
}

internal fun DashboardState.bubbleBack() {
    val next = EditSelection.parentOf(session.bubblePage, session.selectedKeys.size)
    session = session.copy(bubblePage = next).normalized()
}

internal fun DashboardState.setBubblePage(page: EditBubblePage) {
    session = session.copy(bubblePage = page).normalized()
}

internal fun DashboardState.currentSelectionSnapshot(): EditSelectionSnapshot =
    EditSelectionSnapshot(session.selectedKeys, session.bubblePage)

internal fun DashboardState.applySelectionSnapshot(
    snapshot: EditSelectionSnapshot,
    restoredDashJson: String = dashJson,
) {
    val next = restoreEditSelection(
        snapshot,
        DocumentStore.placementKeysIn(restoredDashJson),
    )
    session = session.copy(
        selectedKeys = next.selectedKeys,
        bubblePage = next.bubblePage,
    ).normalized()
    multiSelectMode = EditMultiSelect.retained(session.selectedKeys, multiSelectMode).multiSelectMode
    syncAspect()
}

internal fun DashboardState.reconcileSelectionWithDash() {
    val valid = EditSelection.retainValid(
        session.selectedKeys,
        DocumentStore.placementKeysIn(dashJson),
    )
    session = if (valid != session.selectedKeys) {
        session.copy(selectedKeys = valid).normalized()
    } else {
        session.normalized()
    }
    multiSelectMode = EditMultiSelect.retained(session.selectedKeys, multiSelectMode).multiSelectMode
    syncAspect()
}

internal fun DashboardState.copySelected() {
    val instances = selectedInstancesNow()
    if (instances.isEmpty()) {
        toast("Select a gauge to copy.")
        return
    }
    val pageId = instances.first().pageId
    val refs = instances.map { it.gaugeRef }
    val entries = runCatching { store.copySelection(entry.id, pageId, refs) }
        .getOrNull()
        .orEmpty()
    if (entries.isEmpty()) {
        toast("Nothing to copy.")
        return
    }
    placementClipboard = entries
    toast(if (entries.size == 1) "Copied gauge" else "Copied ${entries.size} gauges")
}

internal fun DashboardState.pasteSelected() {
    val clipboard = placementClipboard
    if (clipboard.isEmpty()) {
        toast("Copy a gauge first.")
        return
    }
    fun pasteToPage(pageId: String?) {
        if (pageId == null) {
            toast("This dashboard has no page to paste onto.")
            return
        }
        val before = currentSelectionSnapshot()
        val serialBefore = sessionSerial
        when (val outcome = store.pasteInstances(entry.id, pageId, clipboard)) {
            is DocumentStore.CopyInstancesOutcome.Refused -> toast(outcome.message)
            is DocumentStore.CopyInstancesOutcome.Copied -> {
                applySession(outcome.state, pushGauges = true)
                paletteVersion += 1
                outcome.paletteProblem?.let { toast(it) }
                selectCopiedRefs(pageId, outcome.refs)
                if (sessionSerial != serialBefore) selectionHistory.record(before)
                toast(if (outcome.refs.size == 1) "Pasted gauge" else "Pasted ${outcome.refs.size} gauges")
            }
        }
    }
    val selectedPageId = selectedInstancesNow().firstOrNull()?.pageId
        ?: session.selectedKeys.firstOrNull()?.let(PlacementLocks::pageId)
    if (selectedPageId != null) {
        pasteToPage(selectedPageId)
        return
    }
    val doc = dashDoc
    val view = webViewRef.value
    if (view == null) {
        pasteToPage(resolvePastePageId(null, doc, currentPage))
        return
    }
    view.evaluateJavascript(PAGE_INDEX_PROBE) { raw ->
        val index = raw?.trim('"')?.toIntOrNull() ?: currentPage
        pasteToPage(resolvePastePageId(null, doc, index))
    }
}

internal fun DashboardState.duplicateSelected() {
    recordEditAction {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) {
            toast("Select a gauge to duplicate.")
            return@recordEditAction
        }
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        when (val outcome = store.duplicateInstances(entry.id, pageId, refs)) {
            is DocumentStore.CopyInstancesOutcome.Refused -> toast(outcome.message)
            is DocumentStore.CopyInstancesOutcome.Copied -> {
                applySession(outcome.state, pushGauges = true)
                paletteVersion += 1
                outcome.paletteProblem?.let { toast(it) }
                selectCopiedRefs(pageId, outcome.refs)
                toast(if (outcome.refs.size == 1) "Duplicated gauge" else "Duplicated ${outcome.refs.size} gauges")
            }
        }
    }
}

internal fun DashboardState.deleteSelected() {
    recordEditAction {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) return@recordEditAction
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        when (val outcome = store.deleteInstances(entry.id, pageId, refs)) {
            is DocumentStore.DeleteInstancesOutcome.Refused -> toast(outcome.message)
            is DocumentStore.DeleteInstancesOutcome.Deleted -> {
                applySession(outcome.state, pushGauges = true)
                session = session.copy(
                    selectedKeys = emptyList(),
                    editorOpen = false,
                    groupEditorOpen = false,
                    pickerOpen = false,
                    bubblePage = EditBubblePage.Root,
                ).normalized()
                multiSelectMode = EditMultiSelect.retained(session.selectedKeys, multiSelectMode).multiSelectMode
                aspect = aspect.select(null)
                toast(if (outcome.refs.size == 1) "Deleted gauge" else "Deleted ${outcome.refs.size} gauges")
            }
        }
    }
}

internal fun DashboardState.openAttributes() {
    editorMessage = null
    paletteSaveMessage = null
    session = session.copy(
        editorOpen = true,
        groupEditorOpen = false,
        pickerOpen = false,
    ).normalized()
}

internal fun DashboardState.copyAttributes() {
    val anchor = selectedInstancesNow().firstOrNull()
    if (anchor == null) {
        toast("Select a gauge to copy attributes from.")
        return
    }
    val document = runCatching { store.gaugeDocument(entry.id, anchor.gaugeRef) }.getOrNull()
    if (document == null) {
        toast("This gauge's document could not be read.")
        return
    }
    attributeClipboard = document
    toast("Copied attributes")
}

/**
 * Apply the attribute clipboard to every selected gauge as one action.
 * Factory targets are forked first through the existing fork path, so the
 * paste never writes a factory document and selection keys follow the
 * copies. True when the action ran (even if nothing changed).
 */
internal fun DashboardState.pasteAttributes(subset: AttributeSubset): Boolean =
    recordEditAction {
        val source = attributeClipboard
        if (source == null) {
            toast("Copy attributes first.")
            return@recordEditAction false
        }
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) {
            toast("Select a gauge first.")
            return@recordEditAction false
        }
        val byOld = LinkedHashMap<String, String>()
        var forked = false
        var refusal: String? = null
        var changed = 0
        var pasted = false
        // One batched session action covers any factory forks plus the paste,
        // so Undo reverses the whole attribute paste.
        store.batchEditSession(entry.id) {
            for (instance in instances) {
                val old = instance.gaugeRef
                if (old in byOld) continue
                val factory = runCatching { store.isFactoryGauge(old) }.getOrDefault(false)
                if (!factory) {
                    byOld[old] = old
                    continue
                }
                val outcome = runCatching { store.forkFactoryGauge(entry.id, old) }.getOrElse {
                    FactoryForkOutcome.Refused(it.message ?: "The gauge could not be copied.")
                }
                when (outcome) {
                    is FactoryForkOutcome.Refused -> {
                        refusal = outcome.message
                        break
                    }
                    is FactoryForkOutcome.Forked -> {
                        byOld[old] = outcome.gaugeId
                        forked = true
                    }
                }
            }
            if (refusal == null) {
                val targetIds = instances.map { byOld[it.gaugeRef] ?: it.gaugeRef }.distinct()
                val paste = store.pasteGaugeAttributes(entry.id, targetIds, source, subset)
                if (paste != null) {
                    changed = paste.changed
                    pasted = true
                }
            }
        }
        if (forked) {
            var keys = session.selectedKeys
            for (instance in instances) {
                val next = byOld[instance.gaugeRef]
                if (next != null && next != instance.gaugeRef) {
                    keys = EditSelection.replaceRef(keys, instance.gaugeRef, next)
                }
            }
            session = session.copy(selectedKeys = keys).normalized()
            syncAspect()
            paletteVersion += 1
        }
        if (forked || pasted) {
            applySession(store.editSessionState(entry.id), pushGauges = true)
        }
        if (refusal != null) {
            editorMessage = refusal
            toast(refusal)
            return@recordEditAction false
        }
        if (!pasted) {
            toast("Open this dashboard's edit surface before pasting attributes.")
            return@recordEditAction false
        }
        val word = when (subset) {
            AttributeSubset.All -> "attributes"
            AttributeSubset.Look -> "look"
            AttributeSubset.Motion -> "motion"
            AttributeSubset.Data -> "data"
        }
        if (changed > 0) {
            val targetWord = if (changed == 1) "gauge" else "gauges"
            toast("Pasted $word into $changed $targetWord")
        } else {
            toast("Those attributes already match")
        }
        true
    }

internal fun DashboardState.pasteSubset(subset: AttributeSubset) {
    if (pasteAttributes(subset)) {
        val parent = EditSelection.parentOf(session.bubblePage, session.selectedKeys.size)
        session = session.copy(bubblePage = parent).normalized()
    }
}

internal fun DashboardState.resetOverridesSelected() {
    recordEditAction {
        val anchor = selectedInstancesNow().firstOrNull() ?: return@recordEditAction
        val state = store.clearInstanceOverrides(entry.id, anchor.pageId, anchor.gaugeRef)
        if (state == null) {
            toast("No instance overrides to reset.")
            return@recordEditAction
        }
        pending = pending.without(anchor.pageId, anchor.gaugeRef)
        applySession(state)
        toast("Instance overrides reset")
    }
}

internal fun DashboardState.applyMultiLayouts(rects: Map<String, LayoutRect>, message: String) {
    val commands = EditLayoutCommands.of(session.selectedKeys, lockedKeys)
    if (commands.selectionLocked) {
        toast(LOCKED_SELECTION_CAPTION)
        return
    }
    recordEditAction {
        if (rects.isEmpty()) return@recordEditAction
        val instances = selectedInstancesNow()
        val pageId = instances.firstOrNull()?.pageId ?: return@recordEditAction
        val changed = rects.any { (ref, rect) ->
            instances.firstOrNull { it.gaugeRef == ref }?.layout != rect
        }
        if (!changed) {
            toast("No change")
            return@recordEditAction
        }
        val state = store.applyLayouts(
            entry.id,
            pageId,
            rects.mapValues { (_, rect) -> rect.toLayoutJson() },
        )
        if (state == null) {
            toast("The layout could not be updated.")
            return@recordEditAction
        }
        applySession(state)
        placed = placed.map { instance ->
            val next = rects[instance.gaugeRef]
            if (instance.pageId == pageId && next != null) instance.withLayout(next) else instance
        }
        layoutPreview = layoutPreviewsFor(pageId, rects)
        toast(message)
    }
}

internal fun DashboardState.alignToAnchorSelected(command: AnchorAlignCommand) {
    val instances = selectedInstancesNow()
    if (instances.size < 2) return
    val commands = EditLayoutCommands.of(session.selectedKeys, lockedKeys)
    if (!commands.canAlignToAnchor) {
        if (commands.selectionLocked) toast(LOCKED_SELECTION_CAPTION)
        return
    }
    val anchor = instances.first()
    val rects = LinkedHashMap<String, LayoutRect>()
    for (index in 1 until instances.size) {
        val instance = instances[index]
        val next = EditGeometry.alignToAnchor(anchor.layout, instance.layout, command)
        if (next != instance.layout) rects[instance.gaugeRef] = next
    }
    if (rects.isEmpty()) {
        toast("Already aligned.")
        return
    }
    applyMultiLayouts(rects, "Aligned ${instances.size} gauges")
}

internal fun DashboardState.distributeSelected(horizontal: Boolean) {
    val instances = selectedInstancesNow()
    if (instances.size < 3) {
        toast("Select at least three gauges to distribute.")
        return
    }
    val commands = EditLayoutCommands.of(session.selectedKeys, lockedKeys)
    if (!commands.canDistribute) {
        if (commands.selectionLocked) toast(LOCKED_SELECTION_CAPTION)
        return
    }
    val next = EditGeometry.distribute(instances.map { it.layout }, horizontal)
    val rects = LinkedHashMap<String, LayoutRect>()
    instances.forEachIndexed { index, instance ->
        if (next[index] != instance.layout) rects[instance.gaugeRef] = next[index]
    }
    if (rects.isEmpty()) {
        toast("Already evenly spaced.")
        return
    }
    applyMultiLayouts(
        rects,
        if (horizontal) "Distributed horizontally" else "Distributed vertically",
    )
}

internal fun DashboardState.matchSizeSelected(match: MatchSize) {
    val instances = selectedInstancesNow()
    if (instances.size < 2) return
    val commands = EditLayoutCommands.of(session.selectedKeys, lockedKeys)
    if (!commands.canMatchSize) {
        if (commands.selectionLocked) toast(LOCKED_SELECTION_CAPTION)
        return
    }
    val anchor = instances.first()
    val rects = LinkedHashMap<String, LayoutRect>()
    for (index in 1 until instances.size) {
        val instance = instances[index]
        val next = EditGeometry.matchSize(anchor.layout, instance.layout, match)
        if (next != instance.layout) rects[instance.gaugeRef] = next
    }
    if (rects.isEmpty()) {
        toast("Already matched.")
        return
    }
    applyMultiLayouts(rects, "Matched ${instances.size} gauges")
}

internal fun DashboardState.groupSelectedNow() {
    recordEditAction {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) return@recordEditAction
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        val anchorRef = instances.first().gaugeRef
        when (val outcome = store.groupSelected(entry.id, pageId, refs, anchorRef)) {
            is DocumentStore.GroupSelectedOutcome.Refused -> toast(outcome.message)
            is DocumentStore.GroupSelectedOutcome.Grouped -> {
                applySession(outcome.state)
                groupVersion += 1
                toast("Grouped in “${outcome.groupId}”")
            }
        }
    }
}

internal fun DashboardState.ungroupSelectedNow() {
    recordEditAction {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) return@recordEditAction
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        val state = store.ungroupSelected(entry.id, pageId, refs)
        if (state == null) {
            toast("Nothing to ungroup.")
            return@recordEditAction
        }
        applySession(state)
        groupVersion += 1
        toast("Ungrouped")
    }
}

internal fun DashboardState.reorderSelected(command: ZOrderCommand) {
    recordEditAction {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) return@recordEditAction
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        val state = store.reorderInstances(entry.id, pageId, refs, command)
        if (state == null) {
            toast("Already at the edge.")
            return@recordEditAction
        }
        applySession(state)
        placed = placedWithZFromDash(placed, state.dashJson, pageId)
        val message = when (command) {
            ZOrderCommand.BringForward -> "Brought forward"
            ZOrderCommand.SendBackward -> "Sent backward"
            ZOrderCommand.BringToFront -> "Brought to front"
            ZOrderCommand.SendToBack -> "Sent to back"
        }
        toast(message)
    }
}

internal fun DashboardState.toggleLockSelected() {
    recordEditAction {
        val instances = selectedInstancesNow()
        if (instances.isEmpty()) return@recordEditAction
        val pageId = instances.first().pageId
        val refs = instances.map { it.gaugeRef }
        val allLocked = EditSelection.allLocked(session.selectedKeys, lockedKeys)
        val nextLocked = !allLocked
        val state = store.setLocked(entry.id, pageId, refs, nextLocked)
        if (state == null) {
            toast(if (nextLocked) "Already locked" else "Already unlocked")
            return@recordEditAction
        }
        applySession(state)
        toast(
            if (nextLocked) {
                if (refs.size == 1) "Gauge locked" else "${refs.size} gauges locked"
            } else {
                if (refs.size == 1) "Gauge unlocked" else "${refs.size} gauges unlocked"
            },
        )
    }
}

internal fun DashboardState.toggleSnap() {
    snapEnabled = !snapEnabled
    toast(if (snapEnabled) "Snap on" else "Snap off")
}

internal fun DashboardState.applyTransformSelected(rect: LayoutRect): String? =
    recordEditAction {
        val instance = selectedInstancesNow().singleOrNull()
            ?: return@recordEditAction "Select one gauge to transform."
        val commands = EditLayoutCommands.of(session.selectedKeys, lockedKeys)
        if (!commands.canTransform) {
            return@recordEditAction if (commands.anchorLocked) {
                LOCKED_TRANSFORM_CAPTION
            } else {
                "Select one gauge to transform."
            }
        }
        if (rect == instance.layout) {
            toast("No change")
            return@recordEditAction null
        }
        val state = store.applyLayouts(
            entry.id,
            instance.pageId,
            mapOf(instance.gaugeRef to rect.toLayoutJson()),
        ) ?: return@recordEditAction "This layout could not be updated."
        applySession(state)
        placed = placed.map { if (it.key == instance.key) it.withLayout(rect) else it }
        layoutPreview = layoutPreviewFor(instance, rect)
        toast("Transform applied")
        null
    }

internal fun DashboardState.resetLayoutSelected() {
    val instance = selectedInstancesNow().singleOrNull() ?: return
    val commands = EditLayoutCommands.of(session.selectedKeys, lockedKeys)
    if (!commands.canTransform) {
        if (commands.anchorLocked) toast(LOCKED_TRANSFORM_CAPTION)
        return
    }
    recordEditAction {
        val state = store.resetInstanceLayout(entry.id, instance.pageId, instance.gaugeRef)
        if (state == null) {
            toast("Nothing to reset.")
            return@recordEditAction
        }
        applySession(state)
        instanceLayoutFromDash(state.dashJson, instance.pageId, instance.gaugeRef)?.let { rect ->
            placed = placed.map { if (it.key == instance.key) it.withLayout(rect) else it }
            layoutPreview = layoutPreviewFor(instance, rect)
        }
        toast("Position reset to baseline")
    }
}

internal fun DashboardState.resetAll() {
    recordEditAction {
        if (store.resetToBaseline(entry.id)) {
            pending = Overrides.EMPTY
            applySession(store.editSessionState(entry.id), pushGauges = true)
        }
        session = session.copy(
            selectedKeys = emptyList(),
            editorOpen = false,
            groupEditorOpen = false,
            pickerOpen = false,
            bubblePage = EditBubblePage.Root,
        ).normalized()
        multiSelectMode = EditMultiSelect.retained(session.selectedKeys, multiSelectMode).multiSelectMode
        aspect = aspect.select(null)
    }
}

internal fun DashboardState.bubbleActions(): EditBubbleActions = EditBubbleActions(
    onLayoutTarget = { target -> requestTargetSwitch(target, explicit = true) },
    onDone = { requestExitEdit() },
    onUndo = { undo() },
    onRedo = { redo() },
    onSave = { saveNow(thenExit = false) },
    onToggleGrid = { gridOn = !gridOn },
    onAlign = { alignSelected(it) },
    onBackground = { openBackground() },
    onResetAll = { resetAll() },
    onAddGauge = { openPaletteWindow() },
    onBack = { bubbleBack() },
    onToggleSnap = { toggleSnap() },
    onCopy = { copySelected() },
    onPaste = { pasteSelected() },
    onDuplicate = { duplicateSelected() },
    onDelete = { deleteSelected() },
    onAttributes = { openAttributes() },
    onTransform = { setBubblePage(EditBubblePage.Transform) },
    onCopyAttributes = { copyAttributes() },
    onPasteAttributes = { pasteAttributes(AttributeSubset.All) },
    onPasteSpecial = { setBubblePage(EditBubblePage.PasteSpecial) },
    onBringForward = { reorderSelected(ZOrderCommand.BringForward) },
    onSendBackward = { reorderSelected(ZOrderCommand.SendBackward) },
    onBringToFront = { reorderSelected(ZOrderCommand.BringToFront) },
    onSendToBack = { reorderSelected(ZOrderCommand.SendToBack) },
    onToggleLock = { toggleLockSelected() },
    onResetOverrides = { resetOverridesSelected() },
    onAlignToAnchor = { alignToAnchorSelected(it) },
    onDistribute = { distributeSelected(it) },
    onMatchSize = { matchSizeSelected(it) },
    onGroup = { groupSelectedNow() },
    onUngroup = { ungroupSelectedNow() },
    onApplyTransform = { rect -> applyTransformSelected(rect) },
    onResetLayout = { resetLayoutSelected() },
    onAspectMode = { setAspectMode(it) },
    onPasteSubset = { subset -> pasteSubset(subset) },
)

/**
 * One 9-point frame align command on the selected anchor (issues #40, #61).
 * Locked placements are refused before any session action runs. The write is
 * one session action carrying exactly [EditGeometry.align]'s rect; the push is
 * geometry only (the host repositions its existing boxes, no rebuild) while
 * `dashJson` takes the buffer's text so overlay and next rebuild agree.
 */
internal fun DashboardState.alignSelected(command: AlignCommand) {
    val instance = selected ?: return
    val commands = EditLayoutCommands.of(session.selectedKeys, lockedKeys)
    if (!commands.canFrameAlign) {
        if (commands.anchorLocked) toast("Unlock the placement to align it.")
        return
    }
    recordEditAction {
        val rect = EditGeometry.align(instance.layout, command)
        if (rect == instance.layout) return@recordEditAction
        val patch = Overrides.EMPTY.with(
            instance.pageId,
            instance.gaugeRef,
            InstanceOverride(layout = rect),
        )
        val written = store.patchDash(entry.id, patch.toJson()) ?: return@recordEditAction
        dashJson = written
        refreshSession()
        placed = placed.map { if (it.key == instance.key) it.withLayout(rect) else it }
        layoutPreview = layoutPreviewFor(instance, rect)
    }
}

/** Updates the local placed list's z values after a z-order session action. */
internal fun placedWithZFromDash(
    current: List<PlacedInstance>,
    dashJson: String,
    pageId: String,
): List<PlacedInstance> {
    val zByRef = DocumentStore.zValuesIn(dashJson, pageId)
    if (zByRef.isEmpty()) return current
    return current.map { instance ->
        val z = zByRef[instance.gaugeRef]
        if (instance.pageId == pageId && z != null) instance.copy(z = z) else instance
    }
}

/** One placement's active-layout rect read back from a rendered session dash. */
internal fun instanceLayoutFromDash(
    dashJson: String,
    pageId: String,
    gaugeRef: String,
): LayoutRect? = DocumentStore.instanceLayoutJsonIn(dashJson, pageId, gaugeRef)?.toLayoutRect()

/**
 * One instance's in-flight rect as the host's geometry-only preview payload.
 * Deliberately tiny: it is sent on every touch move, and it never includes the
 * document or its assets.
 */
internal fun layoutPreviewFor(instance: PlacedInstance, rect: LayoutRect): String =
    layoutPreviewsFor(instance.pageId, mapOf(instance.gaugeRef to rect))

/** Several placements' rects as one geometry-only host preview payload. */
internal fun layoutPreviewsFor(pageId: String, rects: Map<String, LayoutRect>): String =
    "[" + rects.entries.joinToString(",") { (gaugeRef, rect) ->
        org.json.JSONObject()
            .put("page_id", pageId)
            .put("gauge_ref", gaugeRef)
            .put(
                "layout",
                org.json.JSONObject()
                    .put("x", rect.x)
                    .put("y", rect.y)
                    .put("w", rect.w)
                    .put("h", rect.h),
            )
            .toString()
    } + "]"
