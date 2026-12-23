package dev.gyattodash.app

import dev.gyattodash.decoder.AnalogEdits
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

private val EMPTY_GAUGE_DOCUMENT = JsonObject(emptyMap())

private fun JsonObject.styleBlockOrEmpty(name: String): JsonObject =
    (this["style"] as? JsonObject)?.get(name) as? JsonObject ?: JsonObject(emptyMap())

private fun JsonObject.dataBlockOrEmpty(name: String): JsonObject =
    (this["data"] as? JsonObject)?.get(name) as? JsonObject ?: JsonObject(emptyMap())

private fun JsonObject.topBlockOrEmpty(name: String): JsonObject =
    this[name] as? JsonObject ?: JsonObject(emptyMap())

/**
 * Applies the change from [current] to [next] (two snapshots of one JSON
 * block) onto the latest [latest] value. Only fields that actually changed
 * between the snapshots are written, so a debounced field edit cannot clobber
 * a sibling control edited against the same block in the meantime.
 */
private fun patchJson(
    latest: JsonElement?,
    current: JsonElement?,
    next: JsonElement?,
): JsonElement? {
    if (current == next) return latest
    if (next == null) return null
    if (next is JsonObject && (current == null || current is JsonObject)) {
        val latestObject = latest as? JsonObject ?: JsonObject(emptyMap())
        val currentObject = current as? JsonObject ?: JsonObject(emptyMap())
        return patchJsonObject(latestObject, currentObject, next)
    }
    if (current is JsonObject && next !is JsonObject) return next
    if (current is JsonArray && next is JsonArray) {
        val latestArray = latest as? JsonArray
        if (latestArray != null && current.size == next.size && latestArray.size == current.size) {
            return JsonArray(
                latestArray.mapIndexed { index, element ->
                    patchJson(element, current[index], next[index]) ?: JsonNull
                },
            )
        }
        return next
    }
    return next
}

private fun patchJsonObject(
    latest: JsonObject,
    current: JsonObject,
    next: JsonObject,
): JsonObject {
    var result = latest
    val keys = current.keys + next.keys
    for (key in keys) {
        val currentValue = current[key]
        val nextValue = next[key]
        if (currentValue == nextValue) continue
        val patched = patchJson(latest[key], currentValue, nextValue)
        result = if (patched == null) {
            JsonObject(result - key)
        } else {
            JsonObject(result + (key to patched))
        }
    }
    return result
}

private fun mergeStyleBlock(
    gauge: JsonObject,
    block: String,
    currentDoc: JsonObject,
    nextDoc: JsonObject,
): JsonObject {
    val currentBlock = currentDoc.styleBlockOrEmpty(block)
    val nextBlock = nextDoc.styleBlockOrEmpty(block)
    if (currentBlock == nextBlock) return gauge
    val style = gauge["style"] as? JsonObject ?: JsonObject(emptyMap())
    val latestBlock = style[block] as? JsonObject ?: JsonObject(emptyMap())
    val patched = patchJson(latestBlock, currentBlock, nextBlock) as? JsonObject
    val nextStyle = if (patched == null || patched.isEmpty()) {
        JsonObject(style - block)
    } else {
        JsonObject(style + (block to patched))
    }
    return if (nextStyle.isEmpty()) JsonObject(gauge - "style")
    else JsonObject(gauge + ("style" to nextStyle))
}

private fun mergeDataBlock(
    gauge: JsonObject,
    block: String,
    currentDoc: JsonObject,
    nextDoc: JsonObject,
): JsonObject {
    val currentBlock = currentDoc.dataBlockOrEmpty(block)
    val nextBlock = nextDoc.dataBlockOrEmpty(block)
    if (currentBlock == nextBlock) return gauge
    val data = gauge["data"] as? JsonObject ?: JsonObject(emptyMap())
    val latestBlock = data[block] as? JsonObject ?: JsonObject(emptyMap())
    val patched = patchJson(latestBlock, currentBlock, nextBlock) as? JsonObject
    val nextData = if (patched == null || patched.isEmpty()) {
        JsonObject(data - block)
    } else {
        JsonObject(data + (block to patched))
    }
    return JsonObject(gauge + ("data" to nextData))
}

private fun mergeTopBlock(
    gauge: JsonObject,
    block: String,
    currentDoc: JsonObject,
    nextDoc: JsonObject,
): JsonObject {
    val currentBlock = currentDoc.topBlockOrEmpty(block)
    val nextBlock = nextDoc.topBlockOrEmpty(block)
    if (currentBlock == nextBlock) return gauge
    val latestBlock = gauge[block] as? JsonObject ?: JsonObject(emptyMap())
    val patched = patchJson(latestBlock, currentBlock, nextBlock) as? JsonObject
    return if (patched == null || patched.isEmpty()) {
        JsonObject(gauge - block)
    } else {
        JsonObject(gauge + (block to patched))
    }
}

private fun mergeDataObject(
    gauge: JsonObject,
    currentDoc: JsonObject,
    nextDoc: JsonObject,
): JsonObject {
    val currentData = currentDoc["data"] as? JsonObject ?: JsonObject(emptyMap())
    val nextData = nextDoc["data"] as? JsonObject ?: JsonObject(emptyMap())
    if (currentData == nextData) return gauge
    val data = gauge["data"] as? JsonObject ?: JsonObject(emptyMap())
    val patched = patchJson(data, currentData, nextData) as? JsonObject ?: JsonObject(emptyMap())
    return JsonObject(gauge + ("data" to patched))
}

private fun mergedStyleRequest(
    block: String,
    currentDoc: JsonObject,
    nextDoc: JsonObject,
    localProblem: String?,
    validate: (gauge: JsonObject, merged: JsonObject) -> String?,
): AnalogEditRequest = AnalogEditRequest(
    problem = { gauge ->
        val merged = mergeStyleBlock(gauge, block, currentDoc, nextDoc)
        validate(gauge, merged)
    },
    edit = { gauge -> mergeStyleBlock(gauge, block, currentDoc, nextDoc) },
    localProblem = localProblem,
)

private fun mergedDataBlockRequest(
    block: String,
    currentDoc: JsonObject,
    nextDoc: JsonObject,
    localProblem: String?,
    validate: (gauge: JsonObject, merged: JsonObject) -> String?,
): AnalogEditRequest = AnalogEditRequest(
    problem = { gauge ->
        val merged = mergeDataBlock(gauge, block, currentDoc, nextDoc)
        validate(gauge, merged)
    },
    edit = { gauge -> mergeDataBlock(gauge, block, currentDoc, nextDoc) },
    localProblem = localProblem,
)

private fun mergedTopBlockRequest(
    block: String,
    currentDoc: JsonObject,
    nextDoc: JsonObject,
    localProblem: String?,
    validate: (gauge: JsonObject, merged: JsonObject) -> String?,
): AnalogEditRequest = AnalogEditRequest(
    problem = { gauge ->
        val merged = mergeTopBlock(gauge, block, currentDoc, nextDoc)
        validate(gauge, merged)
    },
    edit = { gauge -> mergeTopBlock(gauge, block, currentDoc, nextDoc) },
    localProblem = localProblem,
)

/**
 * Snapshot-merge action overloads: each takes the block snapshot the UI
 * rendered (`current`) and the candidate snapshot (`next`) and applies only
 * the changed fields to the latest document. A debounced field request and a
 * sibling control cannot overwrite each other's unconfirmed changes.
 */
internal fun AnalogEditorActions.dial(
    current: AnalogEdits.Dial,
    next: AnalogEdits.Dial,
): AnalogEditRequest = mergedStyleRequest(
    block = "dial",
    currentDoc = AnalogEdits.withDial(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withDial(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.dialProblem(next),
) { _, merged -> AnalogEdits.dialProblem(AnalogEdits.facts(merged).dial) }

private fun faceRequest(
    current: AnalogEdits.Face,
    next: AnalogEdits.Face,
    localProblem: String? = AnalogEdits.faceFieldsProblem(next),
): AnalogEditRequest = mergedStyleRequest(
    block = "face",
    currentDoc = AnalogEdits.withFace(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withFace(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = localProblem,
) { gauge, merged -> AnalogEdits.faceProblem(gauge, AnalogEdits.facts(merged).face) }

internal fun AnalogEditorActions.face(
    current: AnalogEdits.Face,
    next: AnalogEdits.Face,
): AnalogEditRequest = faceRequest(current, next)

internal fun AnalogEditorActions.bezel(
    current: AnalogEdits.Bezel,
    next: AnalogEdits.Bezel,
): AnalogEditRequest = mergedStyleRequest(
    block = "bezel",
    currentDoc = AnalogEdits.withBezel(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withBezel(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.bezelProblem(next),
) { _, merged -> AnalogEdits.bezelProblem(AnalogEdits.facts(merged).bezel) }

internal fun AnalogEditorActions.effects(
    current: AnalogEdits.Effects,
    next: AnalogEdits.Effects,
): AnalogEditRequest = mergedStyleRequest(
    block = "effects",
    currentDoc = AnalogEdits.withEffects(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withEffects(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.effectsProblem(next),
) { _, merged -> AnalogEdits.effectsProblem(AnalogEdits.facts(merged).effects) }

internal fun AnalogEditorActions.stale(
    current: AnalogEdits.Stale,
    next: AnalogEdits.Stale,
): AnalogEditRequest = mergedStyleRequest(
    block = "stale",
    currentDoc = AnalogEdits.withStale(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withStale(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.staleProblem(next),
) { _, merged -> AnalogEdits.staleProblem(AnalogEdits.facts(merged).stale) }

internal fun AnalogEditorActions.rangeStyle(
    current: AnalogEdits.RangeStyle,
    next: AnalogEdits.RangeStyle,
): AnalogEditRequest = mergedStyleRequest(
    block = "range",
    currentDoc = AnalogEdits.withRangeStyle(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withRangeStyle(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.rangeStyleProblem(next),
) { _, merged -> AnalogEdits.rangeStyleProblem(AnalogEdits.facts(merged).range) }

internal fun AnalogEditorActions.scale(
    current: AnalogEdits.Scale,
    next: AnalogEdits.Scale,
): AnalogEditRequest = mergedDataBlockRequest(
    block = "scale",
    currentDoc = AnalogEdits.withScale(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withScale(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.scaleFieldsProblem(next),
) { gauge, merged -> AnalogEdits.scaleProblem(gauge, AnalogEdits.facts(merged).scale) }

internal fun AnalogEditorActions.updateBreakpoint(
    index: Int,
    current: AnalogEdits.Scale,
    nextPoint: AnalogEdits.ScaleBreakpoint,
): AnalogEditRequest {
    if (index !in current.breakpoints.indices) {
        return AnalogEditRequest(problem = { null }, edit = { it }, localProblem = null)
    }
    val next = current.copy(
        breakpoints = current.breakpoints.toMutableList().also { it[index] = nextPoint },
    )
    return scale(current, next)
}

internal fun AnalogEditorActions.ticks(
    current: AnalogEdits.Ticks,
    next: AnalogEdits.Ticks,
): AnalogEditRequest = mergedStyleRequest(
    block = "ticks",
    currentDoc = AnalogEdits.withTicks(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withTicks(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.ticksProblem(next),
) { _, merged -> AnalogEdits.ticksProblem(AnalogEdits.facts(merged).ticks) }

internal fun AnalogEditorActions.track(
    current: AnalogEdits.Track,
    next: AnalogEdits.Track,
): AnalogEditRequest = mergedStyleRequest(
    block = "track",
    currentDoc = AnalogEdits.withTrack(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withTrack(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.trackProblem(next),
) { _, merged -> AnalogEdits.trackProblem(AnalogEdits.facts(merged).track) }

internal fun AnalogEditorActions.labels(
    current: AnalogEdits.Labels,
    next: AnalogEdits.Labels,
): AnalogEditRequest = mergedStyleRequest(
    block = "labels",
    currentDoc = AnalogEdits.withLabels(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withLabels(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.labelsProblem(next),
) { _, merged -> AnalogEdits.labelsProblem(AnalogEdits.facts(merged).labels) }

internal fun AnalogEditorActions.title(
    current: AnalogEdits.Title,
    next: AnalogEdits.Title,
): AnalogEditRequest = mergedStyleRequest(
    block = "title",
    currentDoc = AnalogEdits.withTitle(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withTitle(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.titleProblem(next),
) { _, merged -> AnalogEdits.titleProblem(AnalogEdits.facts(merged).title) }

internal fun AnalogEditorActions.readout(
    current: AnalogEdits.Readout,
    next: AnalogEdits.Readout,
): AnalogEditRequest = mergedStyleRequest(
    block = "readout",
    currentDoc = AnalogEdits.withReadout(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withReadout(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.readoutProblem(next),
) { _, merged -> AnalogEdits.readoutProblem(AnalogEdits.facts(merged).readout) }

internal fun AnalogEditorActions.branding(
    current: AnalogEdits.Branding,
    next: AnalogEdits.Branding,
): AnalogEditRequest = mergedStyleRequest(
    block = "branding",
    currentDoc = AnalogEdits.withBranding(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withBranding(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.brandingFieldsProblem(next),
) { gauge, merged -> AnalogEdits.brandingProblem(gauge, AnalogEdits.facts(merged).branding) }

internal fun AnalogEditorActions.zones(
    current: AnalogEdits.Zones,
    next: AnalogEdits.Zones,
): AnalogEditRequest = mergedStyleRequest(
    block = "zones",
    currentDoc = AnalogEdits.withZones(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withZones(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.zonesProblem(next),
) { _, merged -> AnalogEdits.zonesProblem(AnalogEdits.facts(merged).zones) }

private fun encodedMarker(marker: AnalogEdits.Marker): JsonElement {
    val doc = AnalogEdits.withMarkers(EMPTY_GAUGE_DOCUMENT, listOf(marker))
    val markers = (doc["style"] as? JsonObject)?.get("markers") as? JsonArray
    return markers?.firstOrNull() ?: JsonObject(emptyMap())
}

internal fun AnalogEditorActions.updateMarker(
    index: Int,
    current: AnalogEdits.Marker,
    next: AnalogEdits.Marker,
): AnalogEditRequest {
    val currentJson = encodedMarker(current)
    val nextJson = encodedMarker(next)
    fun applyPatch(gauge: JsonObject): JsonObject {
        val style = gauge["style"] as? JsonObject ?: return gauge
        val markers = style["markers"] as? JsonArray ?: return gauge
        if (index !in markers.indices) return gauge
        val patched = patchJson(markers[index], currentJson, nextJson) ?: return gauge
        if (patched == markers[index]) return gauge
        val nextMarkers = JsonArray(
            markers.mapIndexed { i, element -> if (i == index) patched else element },
        )
        return JsonObject(gauge + ("style" to JsonObject(style + ("markers" to nextMarkers))))
    }
    return AnalogEditRequest(
        problem = { gauge ->
            val markers = AnalogEdits.facts(gauge).markers
            if (index !in markers.indices) {
                null
            } else {
                val merged = AnalogEdits.facts(applyPatch(gauge)).markers.getOrNull(index)
                if (merged == null) null else AnalogEdits.markerProblem(gauge, merged, index)
            }
        },
        edit = { gauge -> applyPatch(gauge) },
        localProblem = AnalogEdits.markerFieldsProblem(next, index),
    )
}

internal fun AnalogEditorActions.telltales(
    current: AnalogEdits.Telltales,
    next: AnalogEdits.Telltales,
): AnalogEditRequest = mergedStyleRequest(
    block = "telltales",
    currentDoc = AnalogEdits.withTelltales(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withTelltales(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.telltalesProblem(next),
) { _, merged -> AnalogEdits.telltalesProblem(AnalogEdits.facts(merged).telltales) }

internal fun AnalogEditorActions.needle(
    current: AnalogEdits.Needle,
    next: AnalogEdits.Needle,
): AnalogEditRequest = mergedStyleRequest(
    block = "needle",
    currentDoc = AnalogEdits.withNeedle(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withNeedle(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.needleFieldsProblem(next),
) { gauge, merged -> AnalogEdits.needleProblem(gauge, AnalogEdits.facts(merged).needle) }

internal fun AnalogEditorActions.indicator(
    current: AnalogEdits.Indicator,
    next: AnalogEdits.Indicator,
): AnalogEditRequest = mergedStyleRequest(
    block = "indicator",
    currentDoc = AnalogEdits.withIndicator(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withIndicator(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.indicatorProblem(next),
) { _, merged -> AnalogEdits.indicatorProblem(AnalogEdits.facts(merged).indicator) }

internal fun AnalogEditorActions.motion(
    current: AnalogEdits.Motion,
    next: AnalogEdits.Motion,
): AnalogEditRequest = mergedTopBlockRequest(
    block = "motion",
    currentDoc = AnalogEdits.withMotion(EMPTY_GAUGE_DOCUMENT, current),
    nextDoc = AnalogEdits.withMotion(EMPTY_GAUGE_DOCUMENT, next),
    localProblem = AnalogEdits.motionProblem(next),
) { _, merged -> AnalogEdits.motionProblem(AnalogEdits.facts(merged).motion) }

private fun mergedBehaviorRequest(
    current: AnalogEdits.Behavior,
    next: AnalogEdits.Behavior,
    localProblem: String?,
    validate: (JsonObject, AnalogEdits.Behavior) -> String?,
): AnalogEditRequest {
    val currentDoc = AnalogEdits.withBehavior(EMPTY_GAUGE_DOCUMENT, current)
    val nextDoc = AnalogEdits.withBehavior(EMPTY_GAUGE_DOCUMENT, next)
    return AnalogEditRequest(
        problem = { gauge ->
            val merged = mergeDataObject(gauge, currentDoc, nextDoc)
            validate(gauge, AnalogEdits.facts(merged).behavior)
        },
        edit = { gauge -> mergeDataObject(gauge, currentDoc, nextDoc) },
        localProblem = localProblem,
    )
}

internal fun AnalogEditorActions.valueTransform(
    current: AnalogEdits.Behavior,
    next: AnalogEdits.Behavior,
): AnalogEditRequest = mergedBehaviorRequest(
    current = current,
    next = next,
    localProblem = AnalogEdits.behaviorProblem(EMPTY_GAUGE_DOCUMENT, next),
) { gauge, behavior -> AnalogEdits.behaviorProblem(gauge, behavior) }

internal fun AnalogEditorActions.telltaleToggles(
    current: AnalogEdits.Behavior,
    next: AnalogEdits.Behavior,
): AnalogEditRequest = mergedBehaviorRequest(
    current = current,
    next = next,
    localProblem = null,
) { _, _ -> null }

internal fun AnalogEditorActions.updateInsetRing(
    index: Int,
    current: AnalogEdits.Face,
    nextRing: AnalogEdits.InsetRing,
): AnalogEditRequest {
    if (index !in current.insetRings.indices) {
        return AnalogEditRequest(problem = { null }, edit = { it }, localProblem = null)
    }
    val next = current.copy(
        insetRings = current.insetRings.toMutableList().also { it[index] = nextRing },
    )
    return faceRequest(
        current = current,
        next = next,
        localProblem = AnalogEdits.insetRingProblem(index, nextRing),
    )
}
