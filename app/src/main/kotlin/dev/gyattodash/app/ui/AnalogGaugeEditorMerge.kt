package dev.gyattodash.app

import dev.gyattodash.decoder.AnalogEdits
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

private val EMPTY_GAUGE_DOCUMENT = JsonObject(emptyMap())

private fun JsonObject.styleBlockOrEmpty(name: String): JsonObject =
    (this["style"] as? JsonObject)?.get(name) as? JsonObject ?: JsonObject(emptyMap())

private fun JsonObject.dataBlockOrEmpty(name: String): JsonObject =
    (this["data"] as? JsonObject)?.get(name) as? JsonObject ?: JsonObject(emptyMap())

private fun JsonObject.topBlockOrEmpty(name: String): JsonObject =
    this[name] as? JsonObject ?: JsonObject(emptyMap())

private const val EXACT_ELEMENT_MATCH = 10_000

/**
 * Compares JSON values without losing the document's numeric token spelling:
 * a snapshot built from the typed model writes `2.0` where the raw document may
 * still hold `2`, and those are the same list element.
 */
private fun jsonEquivalent(a: JsonElement?, b: JsonElement?): Boolean {
    if (a === b) return true
    if (a == null || b == null) return false
    if (a is JsonPrimitive && b is JsonPrimitive) {
        if (a.isString || b.isString) return a.isString == b.isString && a.content == b.content
        if (a.content == b.content) return true
        val leftDouble = a.doubleOrNull
        val rightDouble = b.doubleOrNull
        if (leftDouble != null && rightDouble != null) return leftDouble == rightDouble
        val leftBool = a.booleanOrNull
        return leftBool != null && leftBool == b.booleanOrNull
    }
    if (a is JsonArray && b is JsonArray) {
        return a.size == b.size && a.indices.all { jsonEquivalent(a[it], b[it]) }
    }
    if (a is JsonObject && b is JsonObject) {
        return a.keys == b.keys && a.keys.all { jsonEquivalent(a[it], b[it]) }
    }
    return false
}

/**
 * A similarity score for list elements that have no persistent id on the wire.
 * Exact equality dominates; otherwise matching fields score high and differing
 * or missing fields reduce the score. A non-positive result means the elements
 * are too different to be the same list entry (for example, a removed ring
 * compared with another ring that only shares a default width).
 */
private fun elementMatchScore(a: JsonElement, b: JsonElement): Int {
    if (jsonEquivalent(a, b)) return EXACT_ELEMENT_MATCH
    if (a !is JsonObject || b !is JsonObject) return 0
    val keys = a.keys + b.keys
    var equal = 0
    var different = 0
    var missing = 0
    for (key in keys) {
        val left = a[key]
        val right = b[key]
        when {
            left != null && right != null -> if (jsonEquivalent(left, right)) equal++ else different++
            else -> missing++
        }
    }
    if (equal == 0) return 0
    val score = equal * 4 - different - missing
    return if (score > 0) score else 0
}

/**
 * Monotonic one-to-one alignment of two JSON arrays by element similarity.
 * Returns, for each element of [a], the matched index in [b] or -1 when it was
 * added/removed. Exact matches win over similarity matches; on equal scores
 * earlier elements are paired first so duplicates resolve to the oldest slot.
 */
private fun alignElements(a: List<JsonElement>, b: List<JsonElement>): IntArray {
    val n = a.size
    val m = b.size
    val mapping = IntArray(n) { -1 }
    if (n == 0 || m == 0) return mapping
    val scores = Array(n) { i -> IntArray(m) { j -> elementMatchScore(a[i], b[j]) } }
    val dp = Array(n + 1) { IntArray(m + 1) }
    for (i in 1..n) {
        for (j in 1..m) {
            var best = maxOf(dp[i - 1][j], dp[i][j - 1])
            val score = scores[i - 1][j - 1]
            if (score > 0) best = maxOf(best, dp[i - 1][j - 1] + score)
            dp[i][j] = best
        }
    }
    var i = n
    var j = m
    while (i > 0 && j > 0) {
        val score = scores[i - 1][j - 1]
        val diagonal = if (score > 0) dp[i - 1][j - 1] + score else Int.MIN_VALUE
        when {
            dp[i][j] == dp[i][j - 1] -> j--
            dp[i][j] == dp[i - 1][j] -> i--
            dp[i][j] == diagonal -> {
                mapping[i - 1] = j - 1
                i--
                j--
            }
            else -> i--
        }
    }
    return mapping
}

private fun locateElementIndex(
    array: JsonArray,
    target: JsonElement,
    preferredIndex: Int,
): Int? {
    val elements = array.toList()
    if (preferredIndex in elements.indices && jsonEquivalent(elements[preferredIndex], target)) {
        return preferredIndex
    }
    val exact = elements.indices.filter { jsonEquivalent(elements[it], target) }
    if (exact.isNotEmpty()) {
        return exact.minByOrNull { kotlin.math.abs(it - preferredIndex) }
    }
    var bestIndex = -1
    var bestScore = 0
    var bestDistance = Int.MAX_VALUE
    for (index in elements.indices) {
        val score = elementMatchScore(target, elements[index])
        if (score <= 0) continue
        val distance = kotlin.math.abs(index - preferredIndex)
        if (score > bestScore || (score == bestScore && distance < bestDistance)) {
            bestIndex = index
            bestScore = score
            bestDistance = distance
        }
    }
    return bestIndex.takeIf { it >= 0 }
}

private fun patchJsonArray(
    latest: JsonArray,
    current: JsonArray,
    next: JsonArray,
): JsonArray {
    val currentList = current.toList()
    val nextList = next.toList()
    val latestList = latest.toList()
    if (currentList == nextList) return latest
    if (currentList.isNotEmpty() && nextList.isEmpty()) return JsonArray(emptyList())
    if (currentList.size == nextList.size) {
        val cToL = alignElements(currentList, latestList)
        var result = latestList
        for (index in currentList.indices) {
            if (jsonEquivalent(currentList[index], nextList[index])) continue
            val target = cToL[index]
            if (target < 0) continue
            val patched = patchJson(result[target], currentList[index], nextList[index]) ?: continue
            if (jsonEquivalent(patched, result[target])) continue
            result = result.toMutableList().also { it[target] = patched }
        }
        return JsonArray(result)
    }
    val cToN = alignElements(currentList, nextList)
    val cToL = alignElements(currentList, latestList)
    val nToC = IntArray(nextList.size) { -1 }
    cToN.forEachIndexed { cIndex, nIndex -> if (nIndex >= 0) nToC[nIndex] = cIndex }
    class Slot(var element: JsonElement, var deleted: Boolean = false)
    val entries = latestList.map { Slot(it) }.toMutableList()
    for (cIndex in currentList.indices) {
        val lIndex = cToL[cIndex]
        if (lIndex < 0) continue
        val nIndex = cToN[cIndex]
        if (nIndex < 0) {
            entries[lIndex].deleted = true
        } else {
            val patched = patchJson(entries[lIndex].element, currentList[cIndex], nextList[nIndex])
            if (patched != null) entries[lIndex].element = patched
        }
    }
    for (nIndex in nextList.indices) {
        if (nToC[nIndex] >= 0) continue
        val added = nextList[nIndex]
        var nextAnchor: Slot? = null
        var probe = nIndex + 1
        while (probe < nextList.size) {
            val cIndex = nToC[probe]
            if (cIndex >= 0) {
                val lIndex = cToL[cIndex]
                if (lIndex >= 0) {
                    nextAnchor = entries[lIndex]
                    break
                }
            }
            probe++
        }
        if (nextAnchor != null) {
            entries.add(entries.indexOf(nextAnchor), Slot(added))
        } else {
            entries.add(Slot(added))
        }
    }
    return JsonArray(entries.filterNot { it.deleted }.map { it.element })
}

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
        val latestArray = latest as? JsonArray ?: return next
        return patchJsonArray(latestArray, current, next)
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
    currentMarkers: List<AnalogEdits.Marker>? = null,
): AnalogEditRequest {
    val currentJson = encodedMarker(current)
    val nextJson = encodedMarker(next)
    val currentMarkersJson = currentMarkers?.let { markers ->
        val doc = AnalogEdits.withMarkers(EMPTY_GAUGE_DOCUMENT, markers)
        (doc["style"] as? JsonObject)?.get("markers") as? JsonArray
    }
    fun markerTarget(gauge: JsonObject): Pair<JsonArray, Int>? {
        val style = gauge["style"] as? JsonObject ?: return null
        val markers = style["markers"] as? JsonArray ?: return null
        val snapshot = currentMarkersJson
        val target = if (snapshot != null) {
            if (index !in snapshot.indices) return null
            alignElements(snapshot.toList(), markers.toList())[index]
        } else {
            locateElementIndex(markers, currentJson, index) ?: -1
        }
        if (target !in markers.indices) return null
        return markers to target
    }
    fun applyPatch(gauge: JsonObject): JsonObject {
        val style = gauge["style"] as? JsonObject ?: return gauge
        val (markers, target) = markerTarget(gauge) ?: return gauge
        val patched = patchJson(markers[target], currentJson, nextJson) ?: return gauge
        if (patched == markers[target]) return gauge
        val nextMarkers = JsonArray(
            markers.mapIndexed { i, element -> if (i == target) patched else element },
        )
        return JsonObject(gauge + ("style" to JsonObject(style + ("markers" to nextMarkers))))
    }
    return AnalogEditRequest(
        problem = { gauge ->
            val target = markerTarget(gauge)?.second
            if (target == null) {
                null
            } else {
                val merged = AnalogEdits.facts(applyPatch(gauge)).markers.getOrNull(target)
                if (merged == null) null else AnalogEdits.markerProblem(gauge, merged, target)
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
