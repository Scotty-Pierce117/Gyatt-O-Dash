package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeEdits
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GroupEdits
import dev.gyattodash.decoder.Thresholds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The one effective working gauge draft the full-screen gauge editor uses for
 * both its live preview and its **Edit with AI** current-design prefill (issue
 * #146 follow-up).
 *
 * [documentJson] is a display/working copy of the gauge document with every
 * placement-level override folded in: the placement's channel override, its
 * placement Gauge response preset override, the member's group thresholds and
 * fade, and its per-placement state-colour overrides. The stored gauge
 * document is never mutated. [previewGroupJson] carries the member's group
 * model (thresholds, per-boundary jitter, range and channel, bound to the
 * preview page/gauge identity) to the preview mount so the engine applies the
 * per-boundary hysteresis too; it is null when the gauge is not a group member.
 *
 * **Per-boundary jitter limitation:** the `.ltgauge` gauge schema has only a
 * single zone-wide `motion.elements.zone.jitter`, so a group's per-boundary
 * jitter map cannot be represented in [documentJson] or in the Edit with AI
 * `currentDesignJson` prefill. It travels only through [previewGroupJson] for
 * the live preview; the folded document keeps the gauge's own zone-wide jitter
 * (if any), group thresholds, fade and placement state colours and never
 * invents a zone-wide jitter value.
 */
internal data class GaugeEditorEffectiveDocument(
    val documentJson: String,
    val previewGroupJson: String?,
)

internal object GaugeEditorPreview {
    /** Synthetic page id the preview group's single member is bound to. */
    const val PREVIEW_PAGE_ID = "preview"

    fun derive(
        workingDocumentJson: String?,
        channelOverride: String? = null,
        motionPresetOverride: String? = null,
        group: GroupEdits.Facts? = null,
        stateColours: Map<String, String> = emptyMap(),
    ): GaugeEditorEffectiveDocument? {
        if (workingDocumentJson == null) return null
        val channel = channelOverride?.trim()?.takeIf { it.isNotEmpty() }
        val preset = motionPresetOverride?.trim()?.takeIf { it.isNotEmpty() }
        // Per-placement state colours are a group-member layer: a standalone
        // placement always uses the gauge's base palette, so ignore any stale
        // colours when there is no group.
        val memberColours = if (group != null) stateColours else emptyMap()
        if (channel == null && preset == null && group == null && memberColours.isEmpty()) {
            return GaugeEditorEffectiveDocument(workingDocumentJson, null)
        }
        val parsed = runCatching {
            Json.parseToJsonElement(workingDocumentJson).jsonObject
        }.getOrNull() ?: return GaugeEditorEffectiveDocument(workingDocumentJson, null)
        var display: JsonObject = parsed
        if (channel != null) {
            val data = (display["data"] as? JsonObject) ?: JsonObject(emptyMap())
            display = JsonObject(
                display + ("data" to JsonObject(data + ("channel" to JsonPrimitive(channel)))),
            )
        }
        if (preset != null) {
            val motion = (display["motion"] as? JsonObject) ?: JsonObject(emptyMap())
            display = JsonObject(
                display + ("motion" to JsonObject(motion + ("preset" to JsonPrimitive(preset)))),
            )
        }
        if (group != null) {
            val gaugeFacts = GaugeEdits.facts(display)
            display = GaugeEdits.withThresholds(
                display,
                thresholds = group.thresholds,
                // The group's per-boundary jitter travels in previewGroupJson;
                // keep the gauge's own zone-wide jitter instead of deleting it.
                jitter = gaugeFacts.zoneJitter,
                // The group's fade is authored per member placement; when it
                // is unset the member falls back to the gauge's own fade.
                fadeMs = group.fadeMs ?: gaugeFacts.zoneFadeMs,
            )
        }
        for ((token, colour) in memberColours) {
            display = GaugeEdits.withStateColour(display, token, colour)
        }
        val gaugeId = GaugeFiles.id(display)
        return GaugeEditorEffectiveDocument(
            documentJson = display.toString(),
            previewGroupJson = if (group != null && gaugeId != null) {
                previewGroupJson(gaugeId, group)
            } else {
                null
            },
        )
    }

    /**
     * The engine-shaped group payload for the preview mount: one member bound
     * to [PREVIEW_PAGE_ID] + [gaugeId], the group's channel/fallbacks/range,
     * thresholds and only the authored per-boundary jitter margins (absent
     * boundaries fall back to the engine's 1% default, matching the dash).
     */
    fun previewGroupJson(gaugeId: String, group: GroupEdits.Facts?): String? {
        if (group == null || gaugeId.isBlank()) return null
        val fields = LinkedHashMap<String, JsonElement>()
        fields["id"] = JsonPrimitive(group.id)
        fields["channel"] = JsonPrimitive(group.channel)
        if (group.fallbacks.isNotEmpty()) {
            fields["fallbacks"] = JsonArray(group.fallbacks.map { JsonPrimitive(it) })
        }
        group.range?.let { range ->
            fields["range"] = JsonObject(
                mapOf(
                    "min" to JsonPrimitive(range.min),
                    "max" to JsonPrimitive(range.max),
                ),
            )
        }
        for (boundary in Thresholds.BOUNDARIES) {
            group.thresholds.get(boundary)?.let { fields[boundary] = JsonPrimitive(it) }
        }
        val jitterEntries = Thresholds.BOUNDARIES.mapNotNull { boundary ->
            group.jitter[boundary]?.let { boundary to JsonPrimitive(it) }
        }
        if (jitterEntries.isNotEmpty()) {
            fields["jitter"] = JsonObject(jitterEntries.toMap())
        }
        fields["members"] = JsonArray(
            listOf(
                JsonObject(
                    mapOf(
                        "page_id" to JsonPrimitive(PREVIEW_PAGE_ID),
                        "gauge_ref" to JsonPrimitive(gaugeId),
                    ),
                ),
            ),
        )
        return JsonObject(fields).toString()
    }
}
