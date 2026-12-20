package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GroupEdits
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The gauge editor's live-preview document derivation (issue #146).
 *
 * The preview mounts one gauge document on the test-signal sweep, so a group
 * member's shared thresholds, fade and per-placement state colours — which
 * live on the dash document — are folded onto a display copy of the working
 * gauge document. The working document itself is never mutated, and every
 * other gauge (including a pending Edit with AI draft with no group) previews
 * verbatim.
 */
internal object GaugeEditorPreview {
    fun documentJson(
        workingDocumentJson: String?,
        group: GroupEdits.Facts?,
        stateColours: Map<String, String>,
    ): String? {
        if (workingDocumentJson == null) return null
        if (group == null && stateColours.isEmpty()) return workingDocumentJson
        val parsed = runCatching {
            Json.parseToJsonElement(workingDocumentJson).jsonObject
        }.getOrNull() ?: return workingDocumentJson
        var display: JsonObject = parsed
        if (group != null) {
            display = GaugeEdits.withThresholds(
                display,
                thresholds = group.thresholds,
                jitter = null,
                fadeMs = group.fadeMs,
            )
        }
        for ((token, colour) in stateColours) {
            display = GaugeEdits.withStateColour(display, token, colour)
        }
        return display.toString()
    }
}
