package dev.gyattodash.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.PaletteDraft

/**
 * A gauge that is not placed in a dashboard has no group membership or
 * placement-level state colours; the editor's state-colour section only needs
 * a readable [GroupEdits.Section] to know this is the gauge's base palette.
 */
private val NO_GROUPS = GroupEdits.Section(
    group = null,
    dangling = null,
    groups = emptyList(),
    stateColours = emptyMap(),
)

/**
 * The palette window's **Edit** flow (issue #72, full-screen surface issue
 * #146): the shared [GaugeEditorSurface] against a transient [PaletteDraft]
 * instead of a dashboard session. Every write updates the draft held by the
 * palette window only; no library entry, Your-gauges fork, or session document
 * is touched. The preview and Place read the edited document once the editor
 * returns, including a confirmed **Use in editor** AI pending draft.
 */
@Composable
internal fun TransientGaugeEditor(
    draft: PaletteDraft,
    channels: List<ChannelEntry>,
    onDraft: (PaletteDraft) -> Unit,
    onDismiss: () -> Unit,
) {
    var message by remember { mutableStateOf<String?>(null) }
    var pickerOpen by rememberSaveable { mutableStateOf(false) }

    val facts = remember(draft.document) { GaugeEdits.facts(draft.document) }
    val gauge = remember(draft.document) {
        listOf(draft.document.toString()).gaugeInfo().values.firstOrNull()
    } ?: return

    fun apply(result: PaletteDraft.Result) {
        when (result) {
            is PaletteDraft.Result.Edited -> {
                message = null
                onDraft(result.draft)
            }
            is PaletteDraft.Result.Refused -> message = result.message
        }
    }

    fun applyPending(documentJson: String, chosenName: String?): String? {
        val pending = PendingGaugeDrafts.normalize(documentJson, gauge.id, chosenName)
            ?: return "The revised gauge document could not be read."
        return when (val result = PendingGaugeDrafts.applyToPaletteDraft(draft, pending)) {
            is PaletteDraft.Result.Edited -> {
                message = null
                onDraft(result.draft)
                null
            }
            is PaletteDraft.Result.Refused -> {
                message = result.message
                result.message
            }
        }
    }

    GaugeEditorSurface(
        gauge = gauge,
        readOnly = false,
        transient = true,
        binding = gauge.channel,
        channelOverride = null,
        preset = gauge.motionPreset,
        presetOverride = null,
        facts = facts,
        group = NO_GROUPS,
        channels = channels,
        canReset = false,
        message = message,
        paletteMessage = null,
        previewDocument = draft.document.toString(),
        onDismiss = onDismiss,
        onPickChannel = { pickerOpen = true },
        onPreset = { id -> apply(draft.withMotionPreset(id)) },
        onApply = { min, max, units -> apply(draft.withRangeAndUnits(min, max, units)) },
        onApplyThresholds = { thresholds, jitter, fade ->
            apply(draft.withThresholds(thresholds, jitter, fade))
        },
        // Groups and the palette belong to a placed instance; the transient
        // editor's section model omits them, so these callbacks are unreachable
        // and exist only because GaugeEditorSurface requires explicit writes.
        onApplyGroupThresholds = { _, _, _, _ -> },
        onCreateGroup = { _, _, _, _, _ -> },
        onJoinGroup = {},
        onLeaveGroup = {},
        onStateColour = { token, colour -> apply(draft.withStateColour(token, colour)) },
        onApplyTypography = { typography -> apply(draft.withTypography(typography)) },
        onApplyLabelTypography = { label -> apply(draft.withLabelTypography(label)) },
        onAnalogEdit = { request -> apply(draft.withAnalogEdit(request.problem, request.edit)) },
        onSetPictogramImage = { state, image ->
            apply(draft.withPictogramImage(state, image?.toJson()))
        },
        paletteOrigin = null,
        onSaveToPalette = { _, _ -> },
        onReset = {},
        onApplyPendingDocument = { documentJson, chosenName ->
            applyPending(documentJson, chosenName)
        },
        backHandlerEnabled = !pickerOpen,
    )

    if (pickerOpen) {
        ChannelPicker(
            gaugeName = gauge.name,
            channels = channels,
            current = gauge.channel,
            deviceNote = if (channels.isEmpty()) NO_CHANNEL_CATALOGUE_NOTE else null,
            deviceNoteDetail = if (channels.isEmpty()) CHANNEL_CATALOGUE_EMPTY_DETAIL else null,
            onDismiss = { pickerOpen = false },
            onPick = { target ->
                pickerOpen = false
                apply(draft.withChannel(target.name))
            },
        )
    }
}
