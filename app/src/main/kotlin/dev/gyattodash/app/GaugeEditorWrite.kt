package dev.gyattodash.app

/**
 * What one interactive gauge-editor write did. [UNCHANGED] is an accepted
 * interaction (e.g. re-picking the bound channel) whose store write left the
 * buffer byte-identical; [REFUSED] is a store/callback refusal or fork error.
 */
internal enum class GaugeEditorWriteOutcome {
    APPLIED,
    UNCHANGED,
    REFUSED,
}

/**
 * One interactive gauge-editor write: forks a factory-placed gauge into its
 * editable Your-gauges copy and runs [edit] against the effective gauge id in
 * the **same** buffered edit-session action, so Undo reverses the fork and the
 * edit together (mirrors the Edit-with-AI pending-draft path).
 *
 * [edit] returns false only for a refusal; a no-op write still returns true and
 * is recognised by comparing the session state around the callback.
 */
internal data class GaugeEditorWriteResult(
    val applied: Boolean,
    val gaugeId: String? = null,
    val forked: Boolean = false,
    val refusal: String? = null,
    val outcome: GaugeEditorWriteOutcome = if (applied) {
        GaugeEditorWriteOutcome.APPLIED
    } else if (refusal != null) {
        GaugeEditorWriteOutcome.REFUSED
    } else {
        GaugeEditorWriteOutcome.UNCHANGED
    },
)

/** A pick is dismissed unless the write was refused. */
internal fun channelPickerClosesOn(outcome: GaugeEditorWriteOutcome): Boolean =
    outcome != GaugeEditorWriteOutcome.REFUSED

internal fun runGaugeEditorWriteToDashboard(
    store: LibraryStore,
    entryId: String,
    originalGaugeId: String,
    edit: (String) -> Boolean,
): GaugeEditorWriteResult {
    if (store.editSessionState(entryId) == null) {
        return GaugeEditorWriteResult(
            applied = false,
            refusal = "Open this dashboard's edit surface before editing a gauge.",
        )
    }
    var refusal: String? = null
    var forkedId: String? = null
    var forkedPaletteId: String? = null
    var editRan = false
    var editRefused = false
    var applied = false
    val committed = store.batchEditSessionOrRollback(entryId) {
        var success = false
        try {
            val factory = runCatching { store.isFactoryGauge(originalGaugeId) }.getOrDefault(false)
            val target = if (factory) {
                val outcome = runCatching { store.forkFactoryGauge(entryId, originalGaugeId) }.getOrElse {
                    FactoryForkOutcome.Refused(it.message ?: "The gauge could not be copied.")
                }
                when (outcome) {
                    is FactoryForkOutcome.Refused -> {
                        refusal = outcome.message
                        null
                    }
                    is FactoryForkOutcome.Forked -> {
                        forkedId = outcome.gaugeId
                        forkedPaletteId = outcome.entry.id
                        outcome.gaugeId
                    }
                }
            } else {
                originalGaugeId
            }
            if (target != null && refusal == null) {
                editRan = true
                val beforeEdit = store.editSessionState(entryId)
                val reported = edit(target)
                val afterEdit = store.editSessionState(entryId)
                editRefused = !reported
                // A callback may report success on a no-op write; only a
                // buffer change counts as an applied edit (a factory gauge
                // must not fork/toast for an unchanged value).
                applied = reported &&
                    beforeEdit != null &&
                    afterEdit != null &&
                    afterEdit != beforeEdit
            }
            success = refusal == null && editRan && applied
            success
        } finally {
            // A refused edit must not leave the fork's palette copy behind.
            if (!success) {
                forkedPaletteId?.let { id ->
                    runCatching { store.deletePaletteGauge(id) }
                }
            }
        }
    }
    val persistedFork = committed && forkedId != null
    val outcome = when {
        refusal != null || editRefused -> GaugeEditorWriteOutcome.REFUSED
        committed -> GaugeEditorWriteOutcome.APPLIED
        else -> GaugeEditorWriteOutcome.UNCHANGED
    }
    return GaugeEditorWriteResult(
        applied = committed,
        gaugeId = if (persistedFork) forkedId ?: originalGaugeId else originalGaugeId,
        forked = persistedFork,
        refusal = refusal,
        outcome = outcome,
    )
}

/**
 * Retains the last non-null value through a transient null frame (a fork's
 * selection/placement swap), so an open editor stays composed with its mode,
 * scroll and field drafts instead of leaving composition and resetting.
 */
internal class LastNonNull<T> {
    private var current: T? = null

    fun retain(value: T?): T? {
        if (value != null) current = value
        return current
    }
}
