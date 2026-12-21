package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeExtraction
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.PastedDashboards

/**
 * Pure send/retry state helpers for Spec #172's **Ask AI to fix** action
 * (issue #174). One send path serves both a normal composer send and the
 * one-tap **repair prompt** retry: the normal send clears the composer, while
 * the retry preserves unsent text and pending photos and sends no photos.
 */
object AuthoringRepair {
    /** Visible label of the Material 3 tonal action on a refusal notice. */
    const val ASK_AI_TO_FIX_LABEL = "Ask AI to fix"

    /** Existing in-progress notice reported when another chat is running. */
    const val BUSY_NOTICE = "AI authoring is already in progress in another chat."

    data class Turn(val text: String, val photos: List<PreparedPhoto>)

    data class Draft(val input: String, val photos: List<PreparedPhoto>)

    /** The repair user turn for [refusal]: kind-specific prompt, no photos. */
    fun retryTurn(refusal: ConversationRefusal): Turn =
        Turn(
            text = AuthoringRefusal.repairPrompt(refusal.error, refusal.kind),
            photos = emptyList(),
        )

    /** Normal send turn trimmed from the composer, or null when blank. */
    fun normalTurn(input: String, photos: List<PreparedPhoto>): Turn? {
        val text = input.trim()
        return if (text.isEmpty()) null else Turn(text = text, photos = photos)
    }

    /**
     * Composer after a send attempt:
     * - a normal send clears the composer; a Busy start restores the sent
     *   text/photos when the composer is blank/empty;
     * - a retry never touches the composer (unsent draft and photos stay).
     */
    fun composerAfterStart(
        before: Draft,
        turn: Turn,
        clearsComposer: Boolean,
        started: Boolean,
    ): Draft {
        if (!clearsComposer) return before
        if (started) return Draft(input = "", photos = emptyList())
        return Draft(input = turn.text, photos = turn.photos)
    }

    /**
     * Completion `restoreDraft` guard: only a blank composer recovers the
     * failed turn's text, and only empty pending photos recover the sent
     * photos. An existing draft survives retry failure/cancellation.
     */
    fun restoredDraft(
        input: String,
        photos: List<PreparedPhoto>,
        sentText: String,
        sentPhotos: List<PreparedPhoto>,
    ): Draft = Draft(
        input = if (input.isBlank()) sentText else input,
        photos = if (photos.isEmpty()) sentPhotos else photos,
    )
}

/** How a later dashboard staging refusal should surface in authoring (Spec #172). */
sealed interface StageRefusalSurface {
    /** No active definition: keep the add/choose-definition prompt. */
    data class DefinitionPrompt(val message: String) : StageRefusalSurface

    /** Structural validation refusal: persist a refusal notice with the action. */
    data class Refusal(val refusal: ConversationRefusal) : StageRefusalSurface

    /** Local/staging failure: an ordinary notice with no action. */
    data class PlainNotice(val message: String) : StageRefusalSurface
}

/** Pure classification for later authoring validation surfaces (Spec #172). */
object AuthoringRefusalFlow {
    /**
     * Classifies a staging refusal as the definition prompt, a dashboard
     * validation refusal, or an ordinary local notice. The exact
     * [ActiveDefinition.NONE_MESSAGE] always keeps the prompt.
     */
    fun classifyStageRefusal(
        result: StageResult.Refused,
        kind: ConversationTargetKind = ConversationTargetKind.DASHBOARD,
    ): StageRefusalSurface = when {
        result.reason == StageResult.RefusalReason.MissingDefinition ||
            result.message == ActiveDefinition.NONE_MESSAGE ->
            StageRefusalSurface.DefinitionPrompt(result.message)
        result.reason == StageResult.RefusalReason.Validation ->
            StageRefusalSurface.Refusal(ConversationRefusal(result.message, kind))
        else -> StageRefusalSurface.PlainNotice(result.message)
    }

    /**
     * Re-validates a stored design card's reply to recover the exact validation
     * error when a tap finds the document no longer valid (e.g. after the
     * reader's validation rules changed). Null when the reply has no design
     * document or still validates.
     */
    fun cardRevalidationRefusal(message: ConversationMessage): ConversationRefusal? {
        val candidate = message.candidate ?: return null
        if (candidate.kind != ConversationTargetKind.GAUGE &&
            candidate.kind != ConversationTargetKind.DASHBOARD
        ) {
            return null
        }
        val extracted = GaugeExtraction.extract(message.content) ?: return null
        return when (candidate.kind) {
            ConversationTargetKind.DASHBOARD -> when (val checked = PastedDashboards.validate(extracted.text)) {
                is PastedDashboards.Check.Refused ->
                    ConversationRefusal(checked.message, ConversationTargetKind.DASHBOARD)
                is PastedDashboards.Check.Ok -> null
            }
            ConversationTargetKind.GAUGE -> when (val checked = GaugeLibrary.validateText(extracted.text)) {
                is GaugeLibrary.TextCheck.Refused ->
                    ConversationRefusal(checked.message, ConversationTargetKind.GAUGE)
                is GaugeLibrary.TextCheck.Ok -> null
            }
            ConversationTargetKind.UNSET -> null
        }
    }
}

/** Why a design card's Save-to-library attempt failed (Spec #172). */
sealed interface DesignSaveFailure {
    /** Validation refusal: uniform notice text and the inline Ask AI to fix action. */
    data class Validation(val refusal: ConversationRefusal) : DesignSaveFailure

    /** Local import/accept/storage/name failure: plain inline error, no action. */
    data class Local(val message: String) : DesignSaveFailure
}

/**
 * Pure state transitions for the Save-to-library confirmation sheet's refusal
 * surface. Only structural validation refusals carry a [DesignSaveFailure.Validation];
 * every local failure stays a plain inline error with no Ask AI to fix action.
 */
internal object DesignSaveSheetLogic {
    /** Gauge validation refusal from `GaugeLibrary.TextCheck.Refused`. */
    fun gaugeValidation(message: String): DesignSaveFailure =
        DesignSaveFailure.Validation(ConversationRefusal(message, ConversationTargetKind.GAUGE))

    /** Local gauge import/storage failure after validation succeeded. */
    fun gaugeLocal(message: String): DesignSaveFailure = DesignSaveFailure.Local(message)

    /** Dashboard staging refusal: validation becomes a refusal, everything else is local. */
    fun dashboardStageRefusal(refusal: StageResult.Refused): DesignSaveFailure {
        val surface = AuthoringRefusalFlow.classifyStageRefusal(refusal)
        return when (surface) {
            is StageRefusalSurface.Refusal -> DesignSaveFailure.Validation(surface.refusal)
            is StageRefusalSurface.DefinitionPrompt,
            is StageRefusalSurface.PlainNotice,
            -> DesignSaveFailure.Local(refusal.message)
        }
    }

    /** Dashboard accept/name/storage failure after staging succeeded. */
    fun local(message: String): DesignSaveFailure = DesignSaveFailure.Local(message)

    /** The message/refusal pair shown inline for [failure]. */
    fun view(failure: DesignSaveFailure): Pair<String, ConversationRefusal?> = when (failure) {
        is DesignSaveFailure.Validation -> AuthoringRefusal.noticeText(failure.refusal.error) to failure.refusal
        is DesignSaveFailure.Local -> failure.message to null
    }

    /** Applies a failed save to [sheet]: busy ends and the inline message/refusal update. */
    fun afterFailure(sheet: DesignSaveSheetState, failure: DesignSaveFailure): DesignSaveSheetState {
        val (message, refusal) = view(failure)
        return sheet.copy(
            busy = false,
            message = message,
            messageIsError = true,
            refusal = refusal,
        )
    }

    /** A new confirm starts: clear the previous message and refusal while saving. */
    fun started(sheet: DesignSaveSheetState): DesignSaveSheetState =
        sheet.copy(busy = true, message = null, messageIsError = true, refusal = null)

    /** Editing the name clears the inline error and its refusal action. */
    fun nameChanged(sheet: DesignSaveSheetState, value: String): DesignSaveSheetState =
        sheet.copy(enteredName = value, message = null, refusal = null)
}
