package dev.gyattodash.app

import dev.gyattodash.decoder.EditSession
import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.PaletteDraft
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * A validated AI gauge revision waiting on the gauge editor's Apply/Discard
 * banner (issue #146). It is normalized to the edited gauge document's identity
 * (preserve the gauge document id; apply the preview-confirmed name) and is
 * never written to a document or palette until Apply (or top-bar Done) runs.
 */
internal data class PendingGaugeDraft(
    val documentJson: String,
    val gaugeId: String,
    val name: String,
)

/** What leaving the gauge editor should do with an unresolved pending draft. */
internal sealed interface PendingExitPlan {
    /** No pending draft: close the editor as before. */
    data object ExitImmediately : PendingExitPlan

    /** Top-bar Done commits the pending draft then exits. */
    data class ApplyThenExit(val draft: PendingGaugeDraft) : PendingExitPlan

    /** Back discards the pending draft then exits without applying. */
    data class DiscardThenExit(val draft: PendingGaugeDraft) : PendingExitPlan
}

/** Top-bar Done commits a pending revision; Back discards it and exits. */
internal fun pendingExitPlan(pending: PendingGaugeDraft?, done: Boolean): PendingExitPlan = when {
    pending == null -> PendingExitPlan.ExitImmediately
    done -> PendingExitPlan.ApplyThenExit(pending)
    else -> PendingExitPlan.DiscardThenExit(pending)
}

/** The result of applying a pending AI draft in dashboard context. */
internal sealed interface PendingGaugeApplyResult {
    data class Applied(
        /** The gauge id the revision landed on (the fork's copy when factory-forked). */
        val gaugeId: String,
        val forked: Boolean,
        /** The normalized document text now in the edit buffer. */
        val documentJson: String,
        val state: EditSession.State?,
    ) : PendingGaugeApplyResult

    data class Refused(val message: String) : PendingGaugeApplyResult
}



/**
 * Applies [pending] to the open dashboard edit session as one buffered,
 * undoable action: a factory-placed gauge is forked into its Your-gauges copy
 * first (same toast/selection flow the editor uses), then the revision replaces
 * the copy's document with its identity preserved. Nothing touches disk until
 * the session Save.
 */
internal fun applyPendingGaugeDraftToDashboard(
    store: LibraryStore,
    entryId: String,
    originalGaugeId: String,
    pending: PendingGaugeDraft,
): PendingGaugeApplyResult {
    // A pending AI revision commits only to an open edit session's buffer (Save
    // writes the documents). Without a session this must refuse cleanly rather
    // than fall through to a direct disk write.
    if (store.editSessionState(entryId) == null) {
        return PendingGaugeApplyResult.Refused(
            "Open this dashboard's edit surface before applying a gauge revision.",
        )
    }
    val base = runCatching {
        Json.parseToJsonElement(pending.documentJson) as? JsonObject
    }.getOrNull() ?: return PendingGaugeApplyResult.Refused(
        "The revised gauge document could not be read.",
    )
    GaugeFiles.problem(base, "That gauge")?.let {
        return PendingGaugeApplyResult.Refused(it)
    }
    var refused: String? = null
    var forkedId: String? = null
    var effectiveId = originalGaugeId
    var written: String? = null
    store.batchEditSession(entryId) {
        val factory = runCatching { store.isFactoryGauge(originalGaugeId) }.getOrDefault(false)
        if (factory) {
            val outcome = runCatching { store.forkFactoryGauge(entryId, originalGaugeId) }.getOrElse {
                FactoryForkOutcome.Refused(it.message ?: "The gauge could not be copied.")
            }
            when (outcome) {
                is FactoryForkOutcome.Refused -> refused = outcome.message
                is FactoryForkOutcome.Forked -> {
                    effectiveId = outcome.gaugeId
                    forkedId = outcome.gaugeId
                }
            }
        }
        if (refused == null) {
            val normalized = PendingGaugeDrafts.renormalizeFor(pending, effectiveId)
            val next = normalized?.let { draft ->
                runCatching { Json.parseToJsonElement(draft.documentJson) as? JsonObject }.getOrNull()
            }
            if (next == null) {
                refused = "The revised gauge document could not be read."
            } else {
                val outcome = runCatching {
                    store.replaceGaugeDocument(entryId, effectiveId, next)
                }.getOrElse {
                    GaugeEdits.Outcome.Refused(it.message ?: "The gauge could not be replaced.")
                }
                when (outcome) {
                    is GaugeEdits.Outcome.Refused -> refused = outcome.message
                    is GaugeEdits.Outcome.Written -> written = outcome.text
                }
            }
        }
    }
    val problem = refused
    return if (problem != null) {
        PendingGaugeApplyResult.Refused(problem)
    } else {
        PendingGaugeApplyResult.Applied(
            gaugeId = effectiveId,
            forked = forkedId != null,
            documentJson = written ?: pending.documentJson,
            state = store.editSessionState(entryId),
        )
    }
}

/** Pure identity/name normalization and palette/dashboard apply helpers. */
internal object PendingGaugeDrafts {

    /**
     * Normalizes [documentJson] to the edited gauge's identity: the document id
     * is replaced with [gaugeId] (preserving the rest of the document) and the
     * preview-confirmed [name] is applied when non-blank.
     */
    fun normalize(documentJson: String, gaugeId: String, name: String?): PendingGaugeDraft? {
        val cleanId = gaugeId.trim()
        if (cleanId.isEmpty()) return null
        val renamed = if (!name.isNullOrBlank()) {
            AuthoringAccept.renameGaugeJson(documentJson, name)
        } else {
            documentJson
        }
        val obj = runCatching {
            Json.parseToJsonElement(renamed) as? JsonObject
        }.getOrNull() ?: return null
        val normalized = GaugeFiles.withId(obj, cleanId)
        val finalName = GaugeFiles.name(normalized) ?: return null
        return PendingGaugeDraft(
            documentJson = normalized.toString(),
            gaugeId = cleanId,
            name = finalName,
        )
    }

    /**
     * Validates and normalizes a returned authoring document to the edited
     * gauge's identity; an unreadable/refused document yields no pending draft.
     */
    fun fromAuthoringResult(originalGaugeId: String, result: AuthoringEditorReturn): PendingGaugeDraft? {
        val checked = runCatching { GaugeLibrary.validateText(result.gaugeJson) }.getOrNull()
        if (checked !is GaugeLibrary.TextCheck.Ok) return null
        return normalize(result.gaugeJson, originalGaugeId, result.chosenName)
    }

    /** Re-normalizes to a new target id (the factory fork copy) keeping the confirmed name. */
    fun renormalizeFor(pending: PendingGaugeDraft, targetGaugeId: String): PendingGaugeDraft? =
        normalize(pending.documentJson, targetGaugeId, pending.name)

    /** Applies a pending draft to the palette window's transient copy (never a library entry). */
    fun applyToPaletteDraft(draft: PaletteDraft, pending: PendingGaugeDraft): PaletteDraft.Result {
        val obj = runCatching {
            Json.parseToJsonElement(pending.documentJson) as? JsonObject
        }.getOrNull() ?: return PaletteDraft.Result.Refused(
            "The revised gauge document could not be read.",
        )
        return draft.withReplacedDocument(obj)
    }
}
