package dev.gyattodash.app

import dev.gyattodash.decoder.AnalogEdits
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
/**
 * One validated analog-editor document edit (issue #201): the same
 * `problem`/`edit` pair the store and transient palette draft run against the
 * current document. Building these in pure code keeps every Compose control's
 * write path pinned to a #197 helper/validator off-device.
 *
 * [localProblem] carries a refusal that does not depend on the document, so a
 * field can reject a typed value at settle time and revert its draft instead
 * of leaving refused text on screen while the store refuses the write.
 */
internal class AnalogEditRequest(
    val problem: (JsonObject) -> String?,
    val edit: (JsonObject) -> JsonObject,
    val localProblem: String? = null,
)

/** A parsed optional numeric draft: blank is a real "remove override" value. */
internal sealed interface AnalogDraftParse<out T> {
    data class Ok<T>(val value: T) : AnalogDraftParse<T>
    data object Invalid : AnalogDraftParse<Nothing>
}

/** Parse an optional decimal draft with the editor's comma/dot rules. */
internal fun parseOptionalNumberDraft(text: String): AnalogDraftParse<Double?> {
    if (text.isBlank()) return AnalogDraftParse.Ok(null)
    val value = EditTransform.parse(text) ?: return AnalogDraftParse.Invalid
    return AnalogDraftParse.Ok(value)
}

/** Parse an optional whole-number draft; blank removes the override. */
internal fun parseOptionalIntDraft(text: String): AnalogDraftParse<Int?> {
    if (text.isBlank()) return AnalogDraftParse.Ok(null)
    val value = text.trim().toIntOrNull() ?: return AnalogDraftParse.Invalid
    return AnalogDraftParse.Ok(value)
}

/**
 * The pure control -> #197 helper/validator mapping for the analog editor
 * sections and the behavior controls (issue #201).
 */
internal object AnalogEditorActions {

    /** A request whose validator depends only on the candidate value, not the document. */
    private fun localRequest(
        problem: () -> String?,
        edit: (JsonObject) -> JsonObject,
    ): AnalogEditRequest {
        val message = problem()
        return AnalogEditRequest(
            problem = { message },
            edit = edit,
            localProblem = message,
        )
    }


    /** The four palette tokens Face & bezel owns (also cleared by its reset). */
    val FACE_BEZEL_PALETTE_TOKENS = listOf(
        "face", "face_accent", "bezel", "bezel_accent",
    )

    val DEFAULT_INSET_RING = AnalogEdits.InsetRing(inset = 0.05, width = 0.02)
    val DEFAULT_INNER_RING = AnalogEdits.InnerRing(width = 0.02)
    val DEFAULT_NEEDLE_TAIL = AnalogEdits.NeedleTail(length = 0.15)
    const val DEFAULT_BRANDING_X = 0.0
    const val DEFAULT_BRANDING_Y = 0.0
    const val DEFAULT_BRANDING_WIDTH = 0.2

    /** The palette tokens the later analog sections own. */
    val SCALE_TICKS_PALETTE_TOKENS = listOf("trim")
    val LABELS_TEXT_PALETTE_TOKENS = listOf("label", "value", "plate")
    val ZONES_MARKERS_PALETTE_TOKENS = listOf("normal")
    val NEEDLE_INDICATOR_PALETTE_TOKENS = listOf("needle", "hub", "glow")

    // -- geometry -------------------------------------------------------------

    fun dial(dial: AnalogEdits.Dial) = localRequest(
        problem = { AnalogEdits.dialProblem(dial) },
        edit = { AnalogEdits.withDial(it, dial) },
    )

    fun face(face: AnalogEdits.Face) = AnalogEditRequest(
        problem = { AnalogEdits.faceProblem(it, face) },
        edit = { AnalogEdits.withFace(it, face) },
        localProblem = AnalogEdits.faceFieldsProblem(face),
    )

    fun labels(labels: AnalogEdits.Labels) = localRequest(
        problem = { AnalogEdits.labelsProblem(labels) },
        edit = { AnalogEdits.withLabels(it, labels) },
    )

    fun title(title: AnalogEdits.Title) = localRequest(
        problem = { AnalogEdits.titleProblem(title) },
        edit = { AnalogEdits.withTitle(it, title) },
    )

    fun readout(readout: AnalogEdits.Readout) = localRequest(
        problem = { AnalogEdits.readoutProblem(readout) },
        edit = { AnalogEdits.withReadout(it, readout) },
    )

    fun resetGeometry() = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.resetGeometry(it) },
    )

    // -- face, bezel, palette, effects, stale ---------------------------------

    fun faceImage(asset: JsonObject?) = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.withFaceImage(it, asset) },
    )

    fun addInsetRing(ring: AnalogEdits.InsetRing) = AnalogEditRequest(
        problem = { gauge ->
            val face = AnalogEdits.facts(gauge).face
            AnalogEdits.faceProblem(gauge, face.copy(insetRings = face.insetRings + ring))
        },
        edit = { AnalogEdits.addInsetRing(it, ring) },
    )

    fun updateInsetRing(index: Int, ring: AnalogEdits.InsetRing) = AnalogEditRequest(
        problem = { gauge ->
            val face = AnalogEdits.facts(gauge).face
            val rings = face.insetRings.toMutableList()
            if (index in rings.indices) {
                rings[index] = ring
                AnalogEdits.faceProblem(gauge, face.copy(insetRings = rings))
            } else {
                null
            }
        },
        edit = { AnalogEdits.updateInsetRing(it, index, ring) },
        localProblem = AnalogEdits.insetRingProblem(index, ring),
    )

    fun removeInsetRing(index: Int) = AnalogEditRequest(
        problem = { gauge ->
            val face = AnalogEdits.facts(gauge).face
            val rings = face.insetRings.toMutableList()
            if (index in rings.indices) {
                rings.removeAt(index)
                AnalogEdits.faceProblem(gauge, face.copy(insetRings = rings))
            } else {
                null
            }
        },
        edit = { AnalogEdits.removeInsetRing(it, index) },
    )

    fun bezel(bezel: AnalogEdits.Bezel) = localRequest(
        problem = { AnalogEdits.bezelProblem(bezel) },
        edit = { AnalogEdits.withBezel(it, bezel) },
    )

    fun palette(token: String, colour: String?) = localRequest(
        problem = { AnalogEdits.paletteColourProblem(token, colour) },
        edit = { AnalogEdits.withPaletteToken(it, token, colour) },
    )

    fun effects(effects: AnalogEdits.Effects) = localRequest(
        problem = { AnalogEdits.effectsProblem(effects) },
        edit = { AnalogEdits.withEffects(it, effects) },
    )

    fun stale(stale: AnalogEdits.Stale) = localRequest(
        problem = { AnalogEdits.staleProblem(stale) },
        edit = { AnalogEdits.withStale(it, stale) },
    )

    fun resetFaceAndBezel() = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.resetFaceAndBezel(it) },
    )

    // -- scale, range, ticks, track -------------------------------------------

    fun scale(scale: AnalogEdits.Scale) = AnalogEditRequest(
        problem = { gauge -> AnalogEdits.scaleProblem(gauge, scale) },
        edit = { AnalogEdits.withScale(it, scale) },
        localProblem = AnalogEdits.scaleFieldsProblem(scale),
    )

    fun addBreakpoint(point: AnalogEdits.ScaleBreakpoint) = AnalogEditRequest(
        problem = { gauge ->
            val scale = AnalogEdits.facts(gauge).scale
            AnalogEdits.scaleProblem(gauge, scale.copy(breakpoints = scale.breakpoints + point))
        },
        edit = { AnalogEdits.addBreakpoint(it, point) },
    )

    /**
     * Updates one breakpoint. When [current] is supplied, the candidate list is
     * validated locally too, so an invalid monotonic/pct/endpoint edit is refused
     * at settle time and the field draft reverts instead of lingering.
     */
    fun updateBreakpoint(
        index: Int,
        point: AnalogEdits.ScaleBreakpoint,
        current: AnalogEdits.Scale? = null,
    ): AnalogEditRequest {
        val localProblem = current?.let { scale ->
            if (index in scale.breakpoints.indices) {
                val points = scale.breakpoints.toMutableList().also { it[index] = point }
                AnalogEdits.scaleFieldsProblem(scale.copy(breakpoints = points))
            } else {
                null
            }
        }
        return AnalogEditRequest(
            problem = { gauge ->
                val scale = AnalogEdits.facts(gauge).scale
                val points = scale.breakpoints.toMutableList()
                if (index in points.indices) {
                    points[index] = point
                    AnalogEdits.scaleProblem(gauge, scale.copy(breakpoints = points))
                } else {
                    null
                }
            },
            edit = { AnalogEdits.updateBreakpoint(it, index, point) },
            localProblem = localProblem,
        )
    }

    fun removeBreakpoint(index: Int) = AnalogEditRequest(
        problem = { gauge ->
            val scale = AnalogEdits.facts(gauge).scale
            val points = scale.breakpoints.toMutableList()
            if (index in points.indices) {
                points.removeAt(index)
                AnalogEdits.scaleProblem(gauge, scale.copy(breakpoints = points))
            } else {
                null
            }
        },
        edit = { AnalogEdits.removeBreakpoint(it, index) },
    )

    fun rangeStyle(range: AnalogEdits.RangeStyle) = localRequest(
        problem = { AnalogEdits.rangeStyleProblem(range) },
        edit = { AnalogEdits.withRangeStyle(it, range) },
    )

    fun ticks(ticks: AnalogEdits.Ticks) = localRequest(
        problem = { AnalogEdits.ticksProblem(ticks) },
        edit = { AnalogEdits.withTicks(it, ticks) },
    )

    fun track(track: AnalogEdits.Track) = localRequest(
        problem = { AnalogEdits.trackProblem(track) },
        edit = { AnalogEdits.withTrack(it, track) },
    )

    fun resetScaleAndTicks() = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.resetScaleAndTicks(it) },
    )

    // -- behavior controls (Binding + Gauge response) -------------------------

    fun valueTransform(scale: Double?, offset: Double?) = localRequest(
        problem = {
            AnalogEdits.behaviorProblem(
                JsonObject(emptyMap()),
                AnalogEdits.Behavior(valueScale = scale, valueOffset = offset),
            )
        },
        edit = { AnalogEdits.withValueScaleOffset(it, scale, offset) },
    )

    fun resetValueTransform() = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.resetValueTransform(it) },
    )

    fun motion(motion: AnalogEdits.Motion) = localRequest(
        problem = { AnalogEdits.motionProblem(motion) },
        edit = { AnalogEdits.withMotion(it, motion) },
    )

    fun startupSweep(sweep: AnalogEdits.StartupSweep?) = localRequest(
        problem = { AnalogEdits.motionProblem(AnalogEdits.Motion(startupSweep = sweep)) },
        edit = { AnalogEdits.withStartupSweep(it, sweep) },
    )

    fun refreshHz(refreshHz: Double?) = localRequest(
        problem = { AnalogEdits.motionProblem(AnalogEdits.Motion(refreshHz = refreshHz)) },
        edit = { AnalogEdits.withRefreshHz(it, refreshHz) },
    )

    fun resetMotionPrimitives() = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.resetMotionPrimitives(it) },
    )

    // -- labels, text, numbers, branding (Labels & text) ----------------------

    fun multiplier(value: Double?) = localRequest(
        problem = {
            AnalogEdits.behaviorProblem(
                JsonObject(emptyMap()),
                AnalogEdits.Behavior(multiplier = value),
            )
        },
        edit = { AnalogEdits.withMultiplier(it, value) },
    )

    fun dataDigits(digits: Int?) = localRequest(
        problem = { AnalogEdits.digitsProblem(digits) },
        edit = { AnalogEdits.withDataDigits(it, digits) },
    )

    fun branding(branding: AnalogEdits.Branding) = AnalogEditRequest(
        problem = { gauge -> AnalogEdits.brandingProblem(gauge, branding) },
        edit = { AnalogEdits.withBranding(it, branding) },
        localProblem = AnalogEdits.brandingFieldsProblem(branding),
    )

    /**
     * Fills the required branding placement fields with defaults so a partial
     * imported block can still be edited without refusing every change.
     */
    fun brandingForEdit(current: AnalogEdits.Branding): AnalogEdits.Branding = current.copy(
        x = current.x ?: DEFAULT_BRANDING_X,
        y = current.y ?: DEFAULT_BRANDING_Y,
        width = current.width ?: DEFAULT_BRANDING_WIDTH,
    )

    /**
     * Picks (or clears) `style.branding.image`. Picking seeds a complete valid
     * block with default placement, upserts the asset and prunes the replaced
     * one when unreferenced; clearing removes the whole branding block and
     * prunes its asset.
     */
    fun brandingImage(asset: JsonObject?, current: AnalogEdits.Branding): AnalogEditRequest {
        if (asset == null) {
            return AnalogEditRequest(
                problem = { null },
                edit = { gauge ->
                    AnalogEdits.withBranding(
                        AnalogEdits.withBrandingImage(gauge, null),
                        AnalogEdits.Branding(),
                    )
                },
            )
        }
        val imageId = (asset["id"] as? JsonPrimitive)?.contentOrNull
            ?.trim()?.takeIf { it.isNotEmpty() }
            ?: return AnalogEditRequest(problem = { null }, edit = { it })
        // Resolve the seed from the latest document block so picking a new
        // branding image cannot overwrite sibling placement edits that are
        // still settling (or were written after this composition).
        val edit: (JsonObject) -> JsonObject = { gauge ->
            val latest = AnalogEdits.facts(gauge).branding
            val seed = brandingForEdit(latest).copy(image = imageId)
            AnalogEdits.withBranding(AnalogEdits.withBrandingImage(gauge, asset), seed)
        }
        return AnalogEditRequest(
            problem = { gauge ->
                val next = edit(gauge)
                AnalogEdits.brandingProblem(next, AnalogEdits.facts(next).branding)
            },
            edit = edit,
        )
    }

    // -- zones, markers, telltales (Zones & markers) ---------------------------

    fun zones(zones: AnalogEdits.Zones) = localRequest(
        problem = { AnalogEdits.zonesProblem(zones) },
        edit = { AnalogEdits.withZones(it, zones) },
    )

    fun addMarker(marker: AnalogEdits.Marker) = AnalogEditRequest(
        problem = { gauge ->
            AnalogEdits.markersProblem(gauge, AnalogEdits.facts(gauge).markers + marker)
        },
        edit = { AnalogEdits.addMarker(it, marker) },
    )

    fun updateMarker(index: Int, marker: AnalogEdits.Marker) = AnalogEditRequest(
        problem = { gauge ->
            val markers = AnalogEdits.facts(gauge).markers.toMutableList()
            if (index in markers.indices) {
                markers[index] = marker
                AnalogEdits.markersProblem(gauge, markers)
            } else {
                null
            }
        },
        edit = { AnalogEdits.updateMarker(it, index, marker) },
        localProblem = AnalogEdits.markerFieldsProblem(marker, index),
    )

    fun removeMarker(index: Int) = AnalogEditRequest(
        problem = { gauge ->
            val markers = AnalogEdits.facts(gauge).markers.toMutableList()
            if (index in markers.indices) {
                markers.removeAt(index)
                AnalogEdits.markersProblem(gauge, markers)
            } else {
                null
            }
        },
        edit = { AnalogEdits.removeMarker(it, index) },
    )

    /** A valid fixed marker at the range midpoint (or 50 for an unusable range). */
    fun defaultMarker(min: Double?, max: Double?): AnalogEdits.Marker {
        val low = if (min != null && min.isFinite()) min else 0.0
        val high = if (max != null && max.isFinite() && max > low) max else low + 100.0
        return AnalogEdits.Marker(value = low + (high - low) / 2.0)
    }

    fun markerSource(marker: AnalogEdits.Marker): String =
        if (marker.input != null) "input" else "value"

    fun markerFixedValue(marker: AnalogEdits.Marker, min: Double?, max: Double?): Double =
        marker.value ?: defaultMarker(min, max).value ?: 0.0

    /** Named inputs a marker may pick, sorted with an out-of-list current kept visible. */
    fun markerInputOptions(inputs: Set<String>, current: String?): List<String> {
        val sorted = inputs.sorted()
        val trimmed = current?.trim()?.takeIf { it.isNotEmpty() }
        return if (trimmed != null && trimmed !in inputs) sorted + trimmed else sorted
    }

    /**
     * Switches a marker between a fixed value and a named input while keeping
     * exactly one source populated (and preserving its label/style fields).
     * Switching to input with no available input names leaves the marker alone.
     */
    fun markerWithSource(
        marker: AnalogEdits.Marker,
        source: String,
        inputs: Set<String>,
        min: Double?,
        max: Double?,
    ): AnalogEdits.Marker = if (source == "input") {
        if (inputs.isEmpty()) marker else {
            val chosen = marker.input?.takeIf { it in inputs } ?: inputs.sorted().first()
            marker.copy(value = null, input = chosen)
        }
    } else {
        marker.copy(input = null, value = markerFixedValue(marker, min, max))
    }

    fun telltaleToggles(peakHold: Boolean?, minHold: Boolean?) = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.withTelltaleToggles(it, peakHold, minHold) },
    )

    fun telltales(telltales: AnalogEdits.Telltales) = localRequest(
        problem = { AnalogEdits.telltalesProblem(telltales) },
        edit = { AnalogEdits.withTelltales(it, telltales) },
    )

    // -- needle, indicator (Needle & indicator) -------------------------------

    fun needle(needle: AnalogEdits.Needle) = AnalogEditRequest(
        problem = { gauge -> AnalogEdits.needleProblem(gauge, needle) },
        edit = { AnalogEdits.withNeedle(it, needle) },
        localProblem = AnalogEdits.needleFieldsProblem(needle),
    )

    fun needleImage(asset: JsonObject?) = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.withNeedleImage(it, asset) },
    )

    fun indicator(indicator: AnalogEdits.Indicator) = localRequest(
        problem = { AnalogEdits.indicatorProblem(indicator) },
        edit = { AnalogEdits.withIndicator(it, indicator) },
    )

    fun resetLabelsAndText() = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.resetLabelsAndText(it) },
    )

    fun resetZonesAndMarkers() = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.resetZonesAndMarkers(it) },
    )

    fun resetNeedleAndIndicator() = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.resetNeedleAndIndicator(it) },
    )

    // -- scale list ergonomics (pure, tested) ---------------------------------

    /**
     * A valid custom scale seeded from the gauge range, or a harmless 0..100
     * span when the range is missing/unusable. Selecting Custom with an empty
     * list must never write an invalid intermediate document.
     */
    fun defaultCustomScale(min: Double?, max: Double?): AnalogEdits.Scale {
        val low = if (min != null && min.isFinite()) min else 0.0
        val high = if (max != null && max.isFinite() && max > low) max else low + 100.0
        return AnalogEdits.Scale(
            type = "custom",
            breakpoints = listOf(
                AnalogEdits.ScaleBreakpoint(low, 0.0),
                AnalogEdits.ScaleBreakpoint(high, 1.0),
            ),
        )
    }

    /**
     * Switching the scale type: Custom keeps an existing valid custom list or
     * seeds one; any non-custom type clears breakpoints (a non-custom scale may
     * not carry them), and Default removes the type override too.
     */
    fun scaleForType(
        current: AnalogEdits.Scale,
        type: String?,
        rangeMin: Double?,
        rangeMax: Double?,
    ): AnalogEdits.Scale = when {
        type != "custom" -> AnalogEdits.Scale(type = type, breakpoints = emptyList())
        current.type == "custom" && current.breakpoints.size >= 2 -> current.copy(type = "custom")
        else -> defaultCustomScale(rangeMin, rangeMax)
    }

    /**
     * Inserts a new breakpoint at the midpoint of the last segment, keeping
     * endpoints at 0/1 and both series strictly monotonic. Returns null when
     * the list is full or the midpoint cannot be represented distinctly.
     */
    fun insertBreakpoint(points: List<AnalogEdits.ScaleBreakpoint>): List<AnalogEdits.ScaleBreakpoint>? {
        if (points.size >= AnalogEdits.MAX_BREAKPOINTS || points.size < 2) return null
        val beforeLast = points[points.lastIndex - 1]
        val last = points[points.lastIndex]
        val value = (beforeLast.value + last.value) / 2.0
        val pct = (beforeLast.pct + last.pct) / 2.0
        if (!value.isFinite() || !pct.isFinite()) return null
        if (value <= beforeLast.value || value >= last.value) return null
        if (pct <= beforeLast.pct || pct >= last.pct) return null
        return points.dropLast(1) + AnalogEdits.ScaleBreakpoint(value, pct) + last
    }
}
