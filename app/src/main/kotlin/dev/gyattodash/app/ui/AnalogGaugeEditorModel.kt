package dev.gyattodash.app

import dev.gyattodash.decoder.AnalogEdits
import kotlinx.serialization.json.JsonObject

/**
 * One validated analog-editor document edit (issue #201): the same
 * `problem`/`edit` pair the store and transient palette draft run against the
 * current document. Building these in pure code keeps every Compose control's
 * write path pinned to a #197 helper/validator off-device.
 */
internal class AnalogEditRequest(
    val problem: (JsonObject) -> String?,
    val edit: (JsonObject) -> JsonObject,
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

/** Parse a required whole-number draft (list rows cannot be blank). */
internal fun parseRequiredIntDraft(text: String): AnalogDraftParse<Int> {
    if (text.isBlank()) return AnalogDraftParse.Invalid
    val value = text.trim().toIntOrNull() ?: return AnalogDraftParse.Invalid
    return AnalogDraftParse.Ok(value)
}

/** Parse a required decimal draft (breakpoint values/percents cannot be blank). */
internal fun parseRequiredNumberDraft(text: String): AnalogDraftParse<Double> {
    if (text.isBlank()) return AnalogDraftParse.Invalid
    val value = EditTransform.parse(text) ?: return AnalogDraftParse.Invalid
    return AnalogDraftParse.Ok(value)
}

/**
 * The pure control -> #197 helper/validator mapping for the analog editor
 * sections and the behavior controls (issue #201).
 */
internal object AnalogEditorActions {

    /** The six palette tokens Face & bezel owns (also cleared by its reset). */
    val FACE_BEZEL_PALETTE_TOKENS = listOf(
        "face", "face_accent", "trim", "plate", "bezel", "bezel_accent",
    )

    val DEFAULT_INSET_RING = AnalogEdits.InsetRing(inset = 0.05, width = 0.02)
    val DEFAULT_INNER_RING = AnalogEdits.InnerRing(width = 0.02)

    // -- geometry -------------------------------------------------------------

    fun dial(dial: AnalogEdits.Dial) = AnalogEditRequest(
        problem = { AnalogEdits.dialProblem(dial) },
        edit = { AnalogEdits.withDial(it, dial) },
    )

    fun face(face: AnalogEdits.Face) = AnalogEditRequest(
        problem = { AnalogEdits.faceProblem(it, face) },
        edit = { AnalogEdits.withFace(it, face) },
    )

    fun labels(labels: AnalogEdits.Labels) = AnalogEditRequest(
        problem = { AnalogEdits.labelsProblem(labels) },
        edit = { AnalogEdits.withLabels(it, labels) },
    )

    fun title(title: AnalogEdits.Title) = AnalogEditRequest(
        problem = { AnalogEdits.titleProblem(title) },
        edit = { AnalogEdits.withTitle(it, title) },
    )

    fun readout(readout: AnalogEdits.Readout) = AnalogEditRequest(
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

    fun bezel(bezel: AnalogEdits.Bezel) = AnalogEditRequest(
        problem = { AnalogEdits.bezelProblem(bezel) },
        edit = { AnalogEdits.withBezel(it, bezel) },
    )

    fun palette(token: String, colour: String?) = AnalogEditRequest(
        problem = { AnalogEdits.paletteColourProblem(token, colour) },
        edit = { AnalogEdits.withPaletteToken(it, token, colour) },
    )

    fun effects(effects: AnalogEdits.Effects) = AnalogEditRequest(
        problem = { AnalogEdits.effectsProblem(effects) },
        edit = { AnalogEdits.withEffects(it, effects) },
    )

    fun stale(stale: AnalogEdits.Stale) = AnalogEditRequest(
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
    )

    fun addBreakpoint(point: AnalogEdits.ScaleBreakpoint) = AnalogEditRequest(
        problem = { gauge ->
            val scale = AnalogEdits.facts(gauge).scale
            AnalogEdits.scaleProblem(gauge, scale.copy(breakpoints = scale.breakpoints + point))
        },
        edit = { AnalogEdits.addBreakpoint(it, point) },
    )

    fun updateBreakpoint(index: Int, point: AnalogEdits.ScaleBreakpoint) = AnalogEditRequest(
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
    )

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

    fun rangeStyle(range: AnalogEdits.RangeStyle) = AnalogEditRequest(
        problem = { AnalogEdits.rangeStyleProblem(range) },
        edit = { AnalogEdits.withRangeStyle(it, range) },
    )

    fun ticks(ticks: AnalogEdits.Ticks) = AnalogEditRequest(
        problem = { AnalogEdits.ticksProblem(ticks) },
        edit = { AnalogEdits.withTicks(it, ticks) },
    )

    fun track(track: AnalogEdits.Track) = AnalogEditRequest(
        problem = { AnalogEdits.trackProblem(track) },
        edit = { AnalogEdits.withTrack(it, track) },
    )

    fun resetScaleAndTicks() = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.resetScaleAndTicks(it) },
    )

    // -- behavior controls (Binding + Gauge response) -------------------------

    fun valueTransform(scale: Double?, offset: Double?) = AnalogEditRequest(
        problem = { gauge ->
            AnalogEdits.behaviorProblem(
                gauge,
                AnalogEdits.Behavior(valueScale = scale, valueOffset = offset),
            )
        },
        edit = { AnalogEdits.withValueScaleOffset(it, scale, offset) },
    )

    fun resetValueTransform() = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.resetValueTransform(it) },
    )

    fun motion(motion: AnalogEdits.Motion) = AnalogEditRequest(
        problem = { AnalogEdits.motionProblem(motion) },
        edit = { AnalogEdits.withMotion(it, motion) },
    )

    fun startupSweep(sweep: AnalogEdits.StartupSweep?) = AnalogEditRequest(
        problem = { AnalogEdits.motionProblem(AnalogEdits.Motion(startupSweep = sweep)) },
        edit = { AnalogEdits.withStartupSweep(it, sweep) },
    )

    fun refreshHz(refreshHz: Double?) = AnalogEditRequest(
        problem = { AnalogEdits.motionProblem(AnalogEdits.Motion(refreshHz = refreshHz)) },
        edit = { AnalogEdits.withRefreshHz(it, refreshHz) },
    )

    fun resetMotionPrimitives() = AnalogEditRequest(
        problem = { null },
        edit = { AnalogEdits.resetMotionPrimitives(it) },
    )

    /** The reset request for the three new analog editor sections. */
    fun resetForSection(section: GaugeEditorSection): AnalogEditRequest? = when (section) {
        GaugeEditorSection.Geometry -> resetGeometry()
        GaugeEditorSection.FaceAndBezel -> resetFaceAndBezel()
        GaugeEditorSection.ScaleAndTicks -> resetScaleAndTicks()
        else -> null
    }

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
