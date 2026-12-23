package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The analog gauge editor's pure decoder seam (issue #197, specs #190/#193/#194).
 *
 * The phone editor's six analog sections (Geometry, Face & bezel, Scale & ticks,
 * Labels & text, Zones & markers, Needle & indicator) and the behavior controls
 * (Binding / Gauge response) read and write locked v2 `.ltgauge` document
 * fields. Every helper here is a pure `JsonObject -> JsonObject` edit: it writes
 * the model's exact snake_case path, removes an override when the value is null
 * (never writing a default into a partial), prunes empty shells, preserves every
 * sibling block/list/palette token it does not own, and never mutates its input.
 *
 * A refused edit writes nothing: callers validate first with the matching
 * `*Problem` function (or use [apply]), exactly as `GaugeEdits` does for the
 * existing editor sections.
 */
object AnalogEdits {

    // -- locked enums and bounds ------------------------------------------------

    val DIAL_SHAPES = listOf("round", "square", "partial")
    val FACE_MATERIALS = listOf("flat", "gradient", "brushed", "carbon", "matte", "image")
    val IMAGE_FITS = listOf("contain", "cover", "fill")
    val FACE_IMAGE_ALIGNS = listOf(
        "center", "top", "bottom", "left", "right",
        "top_left", "top_right", "bottom_left", "bottom_right",
    )
    val BEZEL_STYLES = listOf("flat", "metallic", "double", "none")
    val BEZEL_PROFILES = listOf("flat", "chamfered", "beveled", "stepped", "rounded")
    val BEZEL_FINISHES = listOf("flat", "metallic", "brushed", "gloss")
    val PALETTE_TOKENS = listOf(
        "face", "face_accent", "needle", "hub", "trim", "label", "value",
        "warn", "crit", "low_warn", "low_crit", "plate", "glow",
        "bezel", "bezel_accent", "normal",
    )
    val TICK_PLACEMENTS = listOf("inside", "outside")
    val TICK_SHAPES = listOf("line", "round", "dot", "triangle", "wedge")
    val LINE_CAPS = listOf("butt", "round")
    val SCALE_TYPES = listOf("linear", "log", "custom")
    val LABEL_ORIENTATIONS = listOf("upright", "tangential", "radial")
    val TITLE_TRANSFORMS = listOf("upper", "as_is")
    val TITLE_POSITIONS = listOf("auto", "top", "bottom")
    val TEXT_ALIGNS = listOf("left", "center", "right")
    val MARKER_SHAPES = listOf("wedge", "triangle", "dot", "line")
    val NEEDLE_SHAPES = listOf("blade", "tapered", "sword", "dot", "image")
    val HUB_FINISHES = listOf("flat", "gradient", "metallic")
    val INDICATOR_TYPES = listOf("needle", "arc_fill", "orbit", "segments")
    val ORBIT_SHAPES = listOf("dot", "triangle", "line")
    val RANGE_READOUTS = listOf("raw", "clamp")
    val RANGE_INDICATORS = listOf("none", "marker", "label")
    val MOTION_MODELS = listOf("instant", "ema", "spring")
    val STARTUP_EASINGS = listOf("linear", "ease_out", "ease_in_out")

    /** Bounded list sizes so a hostile or broken document cannot balloon a render. */
    const val MAX_INSET_RINGS = 16
    const val MAX_MARKERS = 16
    const val MAX_BREAKPOINTS = 32
    const val MAX_SEGMENTS = 360

    const val DEFAULT_STALE_OPACITY = 0.4
    const val DEFAULT_STALE_SHOW_LABEL = true
    const val DEFAULT_STALE_LABEL = "STALE"
    const val DEFAULT_STARTUP_DURATION_MS = 1200.0
    const val DEFAULT_STARTUP_EASING = "ease_out"
    const val STARTUP_DURATION_MIN_MS = 100.0
    const val STARTUP_DURATION_MAX_MS = 10000.0

    // -- structured read / edit model ------------------------------------------

    /** A `FontRef` (`family`, CSS `weight` 100..900, `italic`, `tracking` ems). */
    data class FontRef(
        val family: String? = null,
        val weight: Int? = null,
        val italic: Boolean? = null,
        val tracking: Double? = null,
    )

    /** `style.dial` — geometry (Spec #193 #181). */
    data class Dial(
        val shape: String? = null,
        val faceDeg: Double? = null,
        val counterClockwise: Boolean? = null,
        val startDeg: Double? = null,
        val sweepDeg: Double? = null,
        val centerX: Double? = null,
        val centerY: Double? = null,
        val margin: Double? = null,
    )

    /** One entry of `style.face.inset_rings`. */
    data class InsetRing(
        val inset: Double,
        val width: Double,
        val colour: String? = null,
        val opacity: Double? = null,
    )

    /** `style.face` — material and image treatment (Spec #193 #182). */
    data class Face(
        val material: String? = null,
        val radius: Double? = null,
        val inset: Double? = null,
        val image: String? = null,
        val imageFit: String? = null,
        val imageAlign: String? = null,
        val insetRings: List<InsetRing> = emptyList(),
    )

    /** `style.bezel.inner_ring`. */
    data class InnerRing(
        val width: Double,
        val colour: String? = null,
        val inset: Double? = null,
    )

    /** `style.bezel` — surround styling (Spec #193 #182). */
    data class Bezel(
        val style: String? = null,
        val profile: String? = null,
        val finish: String? = null,
        val width: Double? = null,
        val highlight: Boolean? = null,
        val innerRing: InnerRing? = null,
    )

    /** `style.effects` — whole-gauge effects (Spec #193 #182). */
    data class Effects(
        val outerShadow: Double? = null,
        val reflection: Boolean? = null,
        val vignette: Boolean? = null,
        val textShadow: Boolean? = null,
        val textOutline: Boolean? = null,
        val innerShadow: Double? = null,
    )

    /** `style.stale` — stale-data look (Spec #190). Null fields inherit defaults. */
    data class Stale(
        val opacity: Double? = null,
        val showLabel: Boolean? = null,
        val label: String? = null,
        val colour: String? = null,
    )

    /** `style.range` — over/under-range handling (Spec #190). */
    data class RangeStyle(
        val readout: String? = null,
        val indicator: String? = null,
        val overColour: String? = null,
        val underColour: String? = null,
    )

    /** One entry of `data.scale.breakpoints` (Spec #193 #183). */
    data class ScaleBreakpoint(val value: Double, val pct: Double)

    /** `data.scale` — value→position mapping descriptor (default linear). */
    data class Scale(
        val type: String? = null,
        val breakpoints: List<ScaleBreakpoint> = emptyList(),
    )

    /** `style.ticks` — tick classes and styling (Spec #193 #183). */
    data class Ticks(
        val major: Int? = null,
        val minorPerMajor: Int? = null,
        val length: Double? = null,
        val width: Double? = null,
        val placement: String? = null,
        val skipSmall: Boolean? = null,
        val majorStep: Double? = null,
        val midStep: Double? = null,
        val minorStep: Double? = null,
        val midPerMajor: Int? = null,
        val midLength: Double? = null,
        val midWidth: Double? = null,
        val midColour: String? = null,
        val minorLength: Double? = null,
        val minorWidth: Double? = null,
        val minorColour: String? = null,
        val colour: String? = null,
        val shape: String? = null,
        val radius: Double? = null,
        val zoneColours: Boolean? = null,
    )

    /** `style.track` — scale track ring (Spec #193 #183). */
    data class Track(
        val visible: Boolean? = null,
        val width: Double? = null,
        val colour: String? = null,
        val opacity: Double? = null,
        val radius: Double? = null,
        val caps: String? = null,
    )

    /** `style.labels` — tick labels (Spec #193 #184). */
    data class Labels(
        val font: FontRef? = null,
        val size: Double? = null,
        val rotation: Double? = null,
        val every: Int? = null,
        val radius: Double? = null,
        val colour: String? = null,
        val orientation: String? = null,
        val digits: Int? = null,
        val zoneColours: Boolean? = null,
    )

    /** `style.title` — on-gauge title (Spec #193 #184). */
    data class Title(
        val text: String? = null,
        val font: FontRef? = null,
        val size: Double? = null,
        val transform: String? = null,
        val position: String? = null,
        val radius: Double? = null,
    )

    /** `style.readout` — circular-dial readout typography and plate (Spec #184). */
    data class Readout(
        val font: FontRef? = null,
        val size: Double? = null,
        val tabular: Boolean? = null,
        val plate: Boolean? = null,
        val plateRadius: Double? = null,
        val unitInline: Boolean? = null,
        val align: String? = null,
        val radius: Double? = null,
    )

    /** `style.branding` — embedded asset overlay (Spec #193 #184). */
    data class Branding(
        val image: String? = null,
        val x: Double? = null,
        val y: Double? = null,
        val width: Double? = null,
        val opacity: Double? = null,
    )

    /** `style.zones` — state bands and redline (Spec #193 #185). */
    data class Zones(
        val width: Double? = null,
        val inset: Double? = null,
        val opacity: Double? = null,
        val roundedCaps: Boolean? = null,
        val normal: Boolean? = null,
        val redline: Boolean? = null,
        val redlineWidth: Double? = null,
    )

    /** One entry of `style.markers` (Spec #193 #185). */
    data class Marker(
        val value: Double? = null,
        val input: String? = null,
        val label: String? = null,
        val colour: String? = null,
        val shape: String? = null,
        val radius: Double? = null,
        val width: Double? = null,
        val opacity: Double? = null,
    )

    /** One peak or min telltale style (`style.telltales.{peak,min}`). */
    data class Telltale(
        val shape: String? = null,
        val colour: String? = null,
        val size: Double? = null,
        val radius: Double? = null,
        val width: Double? = null,
        val opacity: Double? = null,
    )

    /** `style.telltales` — peak/min marker styling (Spec #193 #185). */
    data class Telltales(
        val peak: Telltale? = null,
        val min: Telltale? = null,
    )

    /** `style.needle.tail` — counterweight (Spec #193 #186). */
    data class NeedleTail(
        val length: Double,
        val width: Double? = null,
        val taper: Double? = null,
    )

    /** `style.needle` (Spec #193 #186). */
    data class Needle(
        val shape: String? = null,
        val length: Double? = null,
        val width: Double? = null,
        val taper: Double? = null,
        val image: String? = null,
        val glow: Double? = null,
        val shadow: Boolean? = null,
        val hubRadius: Double? = null,
        val hubFinish: String? = null,
        val tail: NeedleTail? = null,
    )

    /** `style.indicator.arc_fill`. */
    data class ArcFill(
        val width: Double? = null,
        val inset: Double? = null,
        val caps: String? = null,
        val colour: String? = null,
    )

    /** `style.indicator.orbit`. */
    data class Orbit(
        val radius: Double? = null,
        val shape: String? = null,
        val size: Double? = null,
        val colour: String? = null,
    )

    /** `style.indicator.segments`. */
    data class Segments(
        val count: Int? = null,
        val gap: Double? = null,
        val startDeg: Double? = null,
        val symmetric: Boolean? = null,
        val width: Double? = null,
        val radius: Double? = null,
        val litColour: String? = null,
        val unlitColour: String? = null,
    )

    /** `style.indicator` — indicator mechanism overrides (Spec #193 #186). */
    data class Indicator(
        val type: String? = null,
        val arcFill: ArcFill? = null,
        val orbit: Orbit? = null,
        val segments: Segments? = null,
    )

    /** `GaugeData` behavior fields (Spec #190). */
    data class Behavior(
        val valueScale: Double? = null,
        val valueOffset: Double? = null,
        val multiplier: Double? = null,
        val peakHold: Boolean? = null,
        val minHold: Boolean? = null,
    )

    /** `motion.startup_sweep`: presence enables it; null fields use engine defaults. */
    data class StartupSweep(
        val durationMs: Double? = null,
        val easing: String? = null,
    )

    /** Motion primitives, per-gauge refresh and startup sweep (`motion.*`). */
    data class Motion(
        val model: String? = null,
        val tauMs: Double? = null,
        val stiffness: Double? = null,
        val dampingRatio: Double? = null,
        val riseScale: Double? = null,
        val fallScale: Double? = null,
        val maxSlew: Double? = null,
        val deadband: Double? = null,
        val refreshHz: Double? = null,
        val startupSweep: StartupSweep? = null,
    )

    /**
     * Structured read model for the analog editor: every field the six analog
     * sections and the behavior controls display. Missing or malformed blocks
     * read as their defaults, never throwing.
     */
    data class AnalogFacts(
        val dial: Dial = Dial(),
        val face: Face = Face(),
        val bezel: Bezel = Bezel(),
        val palette: Map<String, String> = emptyMap(),
        val effects: Effects = Effects(),
        val stale: Stale = Stale(),
        val range: RangeStyle = RangeStyle(),
        val behavior: Behavior = Behavior(),
        val scale: Scale = Scale(),
        val ticks: Ticks = Ticks(),
        val track: Track = Track(),
        val labels: Labels = Labels(),
        val title: Title = Title(),
        val readout: Readout = Readout(),
        val branding: Branding = Branding(),
        val zones: Zones = Zones(),
        val markers: List<Marker> = emptyList(),
        val telltales: Telltales = Telltales(),
        val needle: Needle = Needle(),
        val indicator: Indicator = Indicator(),
        val motion: Motion = Motion(),
        /** Named input keys in `data.inputs` (for marker validation / UI). */
        val inputs: Set<String> = emptySet(),
    )

    /** What a validated edit did: the new document, or the refusal message. */
    sealed interface Outcome {
        data class Written(val gauge: JsonObject) : Outcome

        data class Refused(val message: String) : Outcome
    }

    /**
     * Run [edit] only when [problem] is null; otherwise return [Outcome.Refused]
     * and write nothing. This is the pure analogue of the store's validate-then-
     * write pattern.
     */
    fun apply(gauge: JsonObject, problem: String?, edit: (JsonObject) -> JsonObject): Outcome =
        if (problem != null) Outcome.Refused(problem) else Outcome.Written(edit(gauge))

    // -- read model -------------------------------------------------------------

    /** The analog facts of one gauge document, tolerating missing/malformed blocks. */
    fun facts(gauge: JsonObject): AnalogFacts {
        val data = gauge.obj("data")
        val style = gauge.obj("style")
        val motion = gauge.obj("motion")
        return AnalogFacts(
            dial = readDial(style?.obj("dial")),
            face = readFace(style?.obj("face")),
            bezel = readBezel(style?.obj("bezel")),
            palette = readPalette(style?.obj("palette")),
            effects = readEffects(style?.obj("effects")),
            stale = readStale(style?.obj("stale")),
            range = readRangeStyle(style?.obj("range")),
            behavior = readBehavior(data),
            scale = readScale(data?.obj("scale")),
            ticks = readTicks(style?.obj("ticks")),
            track = readTrack(style?.obj("track")),
            labels = readLabels(style?.obj("labels")),
            title = readTitle(style?.obj("title")),
            readout = readReadout(style?.obj("readout")),
            branding = readBranding(style?.obj("branding")),
            zones = readZones(style?.obj("zones")),
            markers = readMarkers(style?.arr("markers")),
            telltales = readTelltales(style?.obj("telltales")),
            needle = readNeedle(style?.obj("needle")),
            indicator = readIndicator(style?.obj("indicator")),
            motion = readMotion(motion),
            inputs = readInputs(data),
        )
    }

    private fun readDial(obj: JsonObject?): Dial = if (obj == null) Dial() else Dial(
        shape = obj.str("shape"),
        faceDeg = obj.dbl("face_deg"),
        counterClockwise = obj.bool("counter_clockwise"),
        startDeg = obj.dbl("start_deg"),
        sweepDeg = obj.dbl("sweep_deg"),
        centerX = obj.dbl("center_x"),
        centerY = obj.dbl("center_y"),
        margin = obj.dbl("margin"),
    )

    private fun readFace(obj: JsonObject?): Face {
        if (obj == null) return Face()
        val rings = obj.arr("inset_rings")?.mapNotNull { item ->
            val ring = item as? JsonObject ?: return@mapNotNull null
            val inset = ring.dbl("inset") ?: return@mapNotNull null
            val width = ring.dbl("width") ?: return@mapNotNull null
            InsetRing(
                inset = inset,
                width = width,
                colour = ring.str("colour"),
                opacity = ring.dbl("opacity"),
            )
        }.orEmpty()
        return Face(
            material = obj.str("material"),
            radius = obj.dbl("radius"),
            inset = obj.dbl("inset"),
            image = obj.str("image"),
            imageFit = obj.str("image_fit"),
            imageAlign = obj.str("image_align"),
            insetRings = rings,
        )
    }

    private fun readBezel(obj: JsonObject?): Bezel {
        if (obj == null) return Bezel()
        val ring = obj.obj("inner_ring")?.let { inner ->
            val width = inner.dbl("width") ?: return@let null
            InnerRing(
                width = width,
                colour = inner.str("colour"),
                inset = inner.dbl("inset"),
            )
        }
        return Bezel(
            style = obj.str("style"),
            profile = obj.str("profile"),
            finish = obj.str("finish"),
            width = obj.dbl("width"),
            highlight = obj.bool("highlight"),
            innerRing = ring,
        )
    }

    private fun readPalette(obj: JsonObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        return PALETTE_TOKENS.mapNotNull { token ->
            obj.str(token)?.let { token to it }
        }.toMap()
    }

    private fun readEffects(obj: JsonObject?): Effects = if (obj == null) Effects() else Effects(
        outerShadow = obj.dbl("outer_shadow"),
        reflection = obj.bool("reflection"),
        vignette = obj.bool("vignette"),
        textShadow = obj.bool("text_shadow"),
        textOutline = obj.bool("text_outline"),
        innerShadow = obj.dbl("inner_shadow"),
    )

    private fun readStale(obj: JsonObject?): Stale = if (obj == null) Stale() else Stale(
        opacity = obj.dbl("opacity"),
        showLabel = obj.bool("show_label"),
        label = obj.str("label"),
        colour = obj.str("colour"),
    )

    private fun readRangeStyle(obj: JsonObject?): RangeStyle =
        if (obj == null) RangeStyle() else RangeStyle(
            readout = obj.str("readout"),
            indicator = obj.str("indicator"),
            overColour = obj.str("over_colour"),
            underColour = obj.str("under_colour"),
        )

    private fun readBehavior(data: JsonObject?): Behavior = if (data == null) Behavior() else Behavior(
        valueScale = data.dbl("value_scale"),
        valueOffset = data.dbl("value_offset"),
        multiplier = data.dbl("multiplier"),
        peakHold = data.bool("peak_hold"),
        minHold = data.bool("min_hold"),
    )

    private fun readScale(obj: JsonObject?): Scale {
        if (obj == null) return Scale()
        val points = obj.arr("breakpoints")?.mapNotNull { item ->
            val point = item as? JsonObject ?: return@mapNotNull null
            val value = point.dbl("value") ?: return@mapNotNull null
            val pct = point.dbl("pct") ?: return@mapNotNull null
            ScaleBreakpoint(value, pct)
        }.orEmpty()
        return Scale(type = obj.str("type"), breakpoints = points)
    }

    private fun readTicks(obj: JsonObject?): Ticks = if (obj == null) Ticks() else Ticks(
        major = obj.int("major"),
        minorPerMajor = obj.int("minor_per_major"),
        length = obj.dbl("length"),
        width = obj.dbl("width"),
        placement = obj.str("placement"),
        skipSmall = obj.bool("skip_small"),
        majorStep = obj.dbl("major_step"),
        midStep = obj.dbl("mid_step"),
        minorStep = obj.dbl("minor_step"),
        midPerMajor = obj.int("mid_per_major"),
        midLength = obj.dbl("mid_length"),
        midWidth = obj.dbl("mid_width"),
        midColour = obj.str("mid_colour"),
        minorLength = obj.dbl("minor_length"),
        minorWidth = obj.dbl("minor_width"),
        minorColour = obj.str("minor_colour"),
        colour = obj.str("colour"),
        shape = obj.str("shape"),
        radius = obj.dbl("radius"),
        zoneColours = obj.bool("zone_colours"),
    )

    private fun readTrack(obj: JsonObject?): Track = if (obj == null) Track() else Track(
        visible = obj.bool("visible"),
        width = obj.dbl("width"),
        colour = obj.str("colour"),
        opacity = obj.dbl("opacity"),
        radius = obj.dbl("radius"),
        caps = obj.str("caps"),
    )

    private fun readLabels(obj: JsonObject?): Labels = if (obj == null) Labels() else Labels(
        font = readFont(obj.obj("font")),
        size = obj.dbl("size"),
        rotation = obj.dbl("rotation"),
        every = obj.int("every"),
        radius = obj.dbl("radius"),
        colour = obj.str("colour"),
        orientation = obj.str("orientation"),
        digits = obj.int("digits"),
        zoneColours = obj.bool("zone_colours"),
    )

    private fun readTitle(obj: JsonObject?): Title = if (obj == null) Title() else Title(
        text = obj.str("text"),
        font = readFont(obj.obj("font")),
        size = obj.dbl("size"),
        transform = obj.str("transform"),
        position = obj.str("position"),
        radius = obj.dbl("radius"),
    )

    private fun readReadout(obj: JsonObject?): Readout = if (obj == null) Readout() else Readout(
        font = readFont(obj.obj("font")),
        size = obj.dbl("size"),
        tabular = obj.bool("tabular"),
        plate = obj.bool("plate"),
        plateRadius = obj.dbl("plate_radius"),
        unitInline = obj.bool("unit_inline"),
        align = obj.str("align"),
        radius = obj.dbl("radius"),
    )

    private fun readBranding(obj: JsonObject?): Branding = if (obj == null) Branding() else Branding(
        image = obj.str("image"),
        x = obj.dbl("x"),
        y = obj.dbl("y"),
        width = obj.dbl("width"),
        opacity = obj.dbl("opacity"),
    )

    private fun readZones(obj: JsonObject?): Zones = if (obj == null) Zones() else Zones(
        width = obj.dbl("width"),
        inset = obj.dbl("inset"),
        opacity = obj.dbl("opacity"),
        roundedCaps = obj.bool("rounded_caps"),
        normal = obj.bool("normal"),
        redline = obj.bool("redline"),
        redlineWidth = obj.dbl("redline_width"),
    )

    private fun readMarkers(arr: JsonArray?): List<Marker> {
        if (arr == null) return emptyList()
        return arr.mapNotNull { item ->
            val marker = item as? JsonObject ?: return@mapNotNull null
            Marker(
                value = marker.dbl("value"),
                input = marker.str("input"),
                label = marker.str("label"),
                colour = marker.str("colour"),
                shape = marker.str("shape"),
                radius = marker.dbl("radius"),
                width = marker.dbl("width"),
                opacity = marker.dbl("opacity"),
            )
        }
    }

    private fun readTelltales(obj: JsonObject?): Telltales {
        if (obj == null) return Telltales()
        return Telltales(
            peak = readTelltale(obj.obj("peak")),
            min = readTelltale(obj.obj("min")),
        )
    }

    private fun readTelltale(obj: JsonObject?): Telltale? {
        if (obj == null) return null
        return Telltale(
            shape = obj.str("shape"),
            colour = obj.str("colour"),
            size = obj.dbl("size"),
            radius = obj.dbl("radius"),
            width = obj.dbl("width"),
            opacity = obj.dbl("opacity"),
        )
    }

    private fun readNeedle(obj: JsonObject?): Needle {
        if (obj == null) return Needle()
        val tail = obj.obj("tail")?.let { t ->
            val length = t.dbl("length") ?: return@let null
            NeedleTail(
                length = length,
                width = t.dbl("width"),
                taper = t.dbl("taper"),
            )
        }
        return Needle(
            shape = obj.str("shape"),
            length = obj.dbl("length"),
            width = obj.dbl("width"),
            taper = obj.dbl("taper"),
            image = obj.str("image"),
            glow = obj.dbl("glow"),
            shadow = obj.bool("shadow"),
            hubRadius = obj.dbl("hub_radius"),
            hubFinish = obj.str("hub_finish"),
            tail = tail,
        )
    }

    private fun readIndicator(obj: JsonObject?): Indicator {
        if (obj == null) return Indicator()
        return Indicator(
            type = obj.str("type"),
            arcFill = obj.obj("arc_fill")?.let { a ->
                ArcFill(
                    width = a.dbl("width"),
                    inset = a.dbl("inset"),
                    caps = a.str("caps"),
                    colour = a.str("colour"),
                )
            },
            orbit = obj.obj("orbit")?.let { o ->
                Orbit(
                    radius = o.dbl("radius"),
                    shape = o.str("shape"),
                    size = o.dbl("size"),
                    colour = o.str("colour"),
                )
            },
            segments = obj.obj("segments")?.let { s ->
                Segments(
                    count = s.int("count"),
                    gap = s.dbl("gap"),
                    startDeg = s.dbl("start_deg"),
                    symmetric = s.bool("symmetric"),
                    width = s.dbl("width"),
                    radius = s.dbl("radius"),
                    litColour = s.str("lit_colour"),
                    unlitColour = s.str("unlit_colour"),
                )
            },
        )
    }

    private fun readMotion(obj: JsonObject?): Motion {
        if (obj == null) return Motion()
        val sweep = obj.obj("startup_sweep")?.let { s ->
            StartupSweep(
                durationMs = s.dbl("duration_ms"),
                easing = s.str("easing"),
            )
        }
        return Motion(
            model = obj.str("model"),
            tauMs = obj.dbl("tau_ms"),
            stiffness = obj.dbl("stiffness"),
            dampingRatio = obj.dbl("damping_ratio"),
            riseScale = obj.dbl("rise_scale"),
            fallScale = obj.dbl("fall_scale"),
            maxSlew = obj.dbl("max_slew"),
            deadband = obj.dbl("deadband"),
            refreshHz = obj.dbl("refresh_hz"),
            startupSweep = sweep,
        )
    }

    private fun readFont(obj: JsonObject?): FontRef? {
        if (obj == null) return null
        return FontRef(
            family = obj.str("family"),
            weight = obj.int("weight"),
            italic = obj.bool("italic"),
            tracking = obj.dbl("tracking"),
        )
    }

    private fun readInputs(data: JsonObject?): Set<String> {
        val inputs = data?.obj("inputs") ?: return emptySet()
        return inputs.keys.filterTo(linkedSetOf()) { key ->
            inputs[key] is JsonObject
        }
    }

    // -- geometry (style.dial) --------------------------------------------------

    /** The gauge document with its dial geometry replaced; null fields are removed. */
    fun withDial(gauge: JsonObject, dial: Dial): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "shape" to dial.shape?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "face_deg" to dial.faceDeg?.let(::JsonPrimitive),
            "counter_clockwise" to dial.counterClockwise?.let(::JsonPrimitive),
            "start_deg" to dial.startDeg?.let(::JsonPrimitive),
            "sweep_deg" to dial.sweepDeg?.let(::JsonPrimitive),
            "center_x" to dial.centerX?.let(::JsonPrimitive),
            "center_y" to dial.centerY?.let(::JsonPrimitive),
            "margin" to dial.margin?.let(::JsonPrimitive),
        )
        return writeStyleBlock(gauge, "dial", fields)
    }

    /** Why [dial] cannot be written, or null when it can. */
    fun dialProblem(dial: Dial): String? {
        enumProblem(dial.shape, "style.dial.shape", DIAL_SHAPES)?.let { return it }
        rangeProblem(dial.faceDeg, "style.dial.face_deg", 30.0, 360.0)?.let { return it }
        dial.startDeg?.let { start ->
            if (!start.isFinite()) return "style.dial.start_deg must be a finite number."
            if (start < 0.0 || start >= 360.0) {
                return "style.dial.start_deg must be within 0..<360."
            }
        }
        rangeProblem(dial.sweepDeg, "style.dial.sweep_deg", 30.0, 360.0)?.let { return it }
        // start_deg < 360 and sweep_deg <= 360 make start + sweep < 720, so the
        // model's sum <= 720 rule is implied by the individual bounds.
        rangeProblem(dial.centerX, "style.dial.center_x", -0.5, 0.5)?.let { return it }
        rangeProblem(dial.centerY, "style.dial.center_y", -0.5, 0.5)?.let { return it }
        rangeProblem(dial.margin, "style.dial.margin", 0.0, 0.5)?.let { return it }
        return null
    }

    /**
     * Section reset: clears every `style.dial` key plus the per-ring radii the
     * Geometry section owns (`style.face.radius`, `style.labels.radius`,
     * `style.title.radius`, `style.readout.radius`), preserving sibling fields
     * inside each block, other style blocks and all data.
     */
    fun resetGeometry(gauge: JsonObject): JsonObject {
        val cleared = withoutStyleBlocks(gauge, "dial")
        val withoutFace = withoutStyleKey(cleared, "face", "radius")
        val withoutLabels = withoutStyleKey(withoutFace, "labels", "radius")
        val withoutTitle = withoutStyleKey(withoutLabels, "title", "radius")
        return withoutStyleKey(withoutTitle, "readout", "radius")
    }

    // -- face (style.face) ------------------------------------------------------

    /** The gauge document with its face block replaced; null fields are removed. */
    fun withFace(gauge: JsonObject, face: Face): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "material" to face.material?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "radius" to face.radius?.let(::JsonPrimitive),
            "inset" to face.inset?.let(::JsonPrimitive),
            "image" to face.image?.trim()?.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive),
            "image_fit" to face.imageFit?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "image_align" to face.imageAlign?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "inset_rings" to face.insetRings.takeIf { it.isNotEmpty() }?.let { rings ->
                JsonArray(rings.map(::insetRingJson))
            },
        )
        return writeStyleBlock(gauge, "face", fields)
    }

    /** Appends one inset ring to `style.face.inset_rings`. */
    fun addInsetRing(gauge: JsonObject, ring: InsetRing): JsonObject =
        writeInsetRings(gauge, facts(gauge).face.insetRings + ring)

    /** Replaces one inset ring by index; an out-of-range index is a no-op. */
    fun updateInsetRing(gauge: JsonObject, index: Int, ring: InsetRing): JsonObject {
        val rings = facts(gauge).face.insetRings
        if (index !in rings.indices) return gauge
        return writeInsetRings(gauge, rings.toMutableList().also { it[index] = ring })
    }

    /** Removes one inset ring by index; an out-of-range index is a no-op. */
    fun removeInsetRing(gauge: JsonObject, index: Int): JsonObject {
        val rings = facts(gauge).face.insetRings
        if (index !in rings.indices) return gauge
        return writeInsetRings(gauge, rings.toMutableList().also { it.removeAt(index) })
    }

    private fun writeInsetRings(gauge: JsonObject, rings: List<InsetRing>): JsonObject =
        writeStyleBlock(
            gauge,
            "face",
            mapOf(
                "inset_rings" to rings.takeIf { it.isNotEmpty() }?.let { list ->
                    JsonArray(list.map(::insetRingJson))
                },
            ),
        )

    private fun insetRingJson(ring: InsetRing): JsonObject = JsonObject(
        linkedMapOf(
            "inset" to JsonPrimitive(ring.inset),
            "width" to JsonPrimitive(ring.width),
            "colour" to colourValue(ring.colour)?.let(::JsonPrimitive),
            "opacity" to ring.opacity?.let(::JsonPrimitive),
        ).filterValues { it != null }.mapValues { it.value!! },
    )

    /**
     * The gauge document with `style.face.image` replaced or removed, upserting
     * a picked asset and pruning only the replaced asset when nothing else
     * references it (the [GaugeEdits.withPictogramImage] convention).
     */
    fun withFaceImage(gauge: JsonObject, asset: JsonObject?): JsonObject =
        withImageSlot(gauge, asset, "face", { it.face.image })

    /** Why [face] cannot be written against [gauge], or null when it can. */
    fun faceProblem(gauge: JsonObject, face: Face): String? =
        faceValidationProblem(face) { id ->
            if (id.trim() !in imageIds(gauge)) {
                "style.face.image \"$id\" is not an image in this gauge's assets."
            } else {
                null
            }
        }

    /** Document-independent face validation (used for local draft refusal). */
    fun faceFieldsProblem(face: Face): String? = faceValidationProblem(face) { null }

    private fun faceValidationProblem(face: Face, imageProblem: (String) -> String?): String? {
        enumProblem(face.material, "style.face.material", FACE_MATERIALS)?.let { return it }
        rangeProblem(face.radius, "style.face.radius", 0.0, 0.5)?.let { return it }
        rangeProblem(face.inset, "style.face.inset", 0.0, 0.45)?.let { return it }
        face.image?.let { id ->
            if (id.isBlank()) return "style.face.image must not be empty (omit it instead)."
            imageProblem(id)?.let { return it }
        }
        enumProblem(face.imageFit, "style.face.image_fit", IMAGE_FITS)?.let { return it }
        enumProblem(face.imageAlign, "style.face.image_align", FACE_IMAGE_ALIGNS)?.let { return it }
        if (face.insetRings.size > MAX_INSET_RINGS) {
            return "style.face.inset_rings supports at most $MAX_INSET_RINGS rings."
        }
        face.insetRings.forEachIndexed { index, ring ->
            insetRingProblem(index, ring)?.let { return it }
        }
        return null
    }

    /** Why one inset ring at [index] cannot be written, or null when it can. */
    fun insetRingProblem(index: Int, ring: InsetRing): String? {
        val base = "style.face.inset_rings[$index]"
        rangeProblem(ring.inset, "$base.inset", 0.0, 1.0)?.let { return it }
        rangeProblem(ring.width, "$base.width", 0.0, 0.5)?.let { return it }
        colourProblem(ring.colour, "$base.colour")?.let { return it }
        rangeProblem(ring.opacity, "$base.opacity", 0.0, 1.0)?.let { return it }
        return null
    }

    // -- bezel + palette (style.bezel / style.palette) --------------------------

    /** The gauge document with its bezel block replaced; null fields are removed. */
    fun withBezel(gauge: JsonObject, bezel: Bezel): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "style" to bezel.style?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "profile" to bezel.profile?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "finish" to bezel.finish?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "width" to bezel.width?.let(::JsonPrimitive),
            "highlight" to bezel.highlight?.let(::JsonPrimitive),
            "inner_ring" to bezel.innerRing?.let(::innerRingJson),
        )
        return writeStyleBlock(gauge, "bezel", fields)
    }

    private fun innerRingJson(ring: InnerRing): JsonObject = JsonObject(
        linkedMapOf(
            "width" to JsonPrimitive(ring.width),
            "colour" to colourValue(ring.colour)?.let(::JsonPrimitive),
            "inset" to ring.inset?.let(::JsonPrimitive),
        ).filterValues { it != null }.mapValues { it.value!! },
    )

    /** Why [bezel] cannot be written, or null when it can. */
    fun bezelProblem(bezel: Bezel): String? {
        enumProblem(bezel.style, "style.bezel.style", BEZEL_STYLES)?.let { return it }
        enumProblem(bezel.profile, "style.bezel.profile", BEZEL_PROFILES)?.let { return it }
        enumProblem(bezel.finish, "style.bezel.finish", BEZEL_FINISHES)?.let { return it }
        rangeProblem(bezel.width, "style.bezel.width", 0.0, 0.5)?.let { return it }
        bezel.innerRing?.let { ring ->
            rangeProblem(ring.width, "style.bezel.inner_ring.width", 0.0, 0.5)?.let { return it }
            colourProblem(ring.colour, "style.bezel.inner_ring.colour")?.let { return it }
            rangeProblem(ring.inset, "style.bezel.inner_ring.inset", 0.0, 1.0)?.let { return it }
        }
        return null
    }

    /**
     * The gauge document with one palette token replaced or removed
     * (`style.palette.<token>`). Supports all sixteen model tokens, including the
     * analog additions `bezel`, `bezel_accent` and `normal`. An unknown token or
     * blank colour follows the existing conventions: unknown token is a no-op,
     * blank removes the token and empty shells are pruned.
     */
    fun withPaletteToken(gauge: JsonObject, token: String, colour: String?): JsonObject {
        if (token !in PALETTE_TOKENS) return gauge
        val value = colourValue(colour)
        return writeStyleBlock(
            gauge,
            "palette",
            mapOf(token to value?.let(::JsonPrimitive)),
        )
    }

    /** Why [colour] cannot be written to palette [token], or null when it can. */
    fun paletteColourProblem(token: String, colour: String?): String? {
        if (token !in PALETTE_TOKENS) return "style.palette \"$token\" is not a palette token."
        if (colour == null) return null
        if (!StateColours.isValid(colour)) {
            return "style.palette.$token \"$colour\" is not a colour the desktop accepts " +
                "(use #rrggbb, #rrggbbaa, rgb() or rgba())."
        }
        return null
    }

    // -- effects, stale, range --------------------------------------------------

    /** The gauge document with `style.effects` replaced; null fields are removed. */
    fun withEffects(gauge: JsonObject, effects: Effects): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "outer_shadow" to effects.outerShadow?.let(::JsonPrimitive),
            "reflection" to effects.reflection?.let(::JsonPrimitive),
            "vignette" to effects.vignette?.let(::JsonPrimitive),
            "text_shadow" to effects.textShadow?.let(::JsonPrimitive),
            "text_outline" to effects.textOutline?.let(::JsonPrimitive),
            "inner_shadow" to effects.innerShadow?.let(::JsonPrimitive),
        )
        return writeStyleBlock(gauge, "effects", fields)
    }

    /** Why [effects] cannot be written, or null when it can. */
    fun effectsProblem(effects: Effects): String? {
        rangeProblem(effects.outerShadow, "style.effects.outer_shadow", 0.0, 1.0)?.let { return it }
        rangeProblem(effects.innerShadow, "style.effects.inner_shadow", 0.0, 1.0)?.let { return it }
        return null
    }

    /** The gauge document with `style.stale` replaced; null fields are removed. */
    fun withStale(gauge: JsonObject, stale: Stale): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "opacity" to stale.opacity?.let(::JsonPrimitive),
            "show_label" to stale.showLabel?.let(::JsonPrimitive),
            "label" to stale.label?.trim()?.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive),
            "colour" to colourValue(stale.colour)?.let(::JsonPrimitive),
        )
        return writeStyleBlock(gauge, "stale", fields)
    }

    /** Why [stale] cannot be written, or null when it can. Blank label clears the override. */
    fun staleProblem(stale: Stale): String? {
        rangeProblem(stale.opacity, "style.stale.opacity", 0.15, 1.0)?.let { return it }
        colourProblem(stale.colour, "style.stale.colour")?.let { return it }
        return null
    }

    /** The gauge document with `style.range` replaced; null fields are removed. */
    fun withRangeStyle(gauge: JsonObject, range: RangeStyle): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "readout" to range.readout?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "indicator" to range.indicator?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "over_colour" to colourValue(range.overColour)?.let(::JsonPrimitive),
            "under_colour" to colourValue(range.underColour)?.let(::JsonPrimitive),
        )
        return writeStyleBlock(gauge, "range", fields)
    }

    /** Why [range] cannot be written, or null when it can. */
    fun rangeStyleProblem(range: RangeStyle): String? {
        enumProblem(range.readout, "style.range.readout", RANGE_READOUTS)?.let { return it }
        enumProblem(range.indicator, "style.range.indicator", RANGE_INDICATORS)?.let { return it }
        colourProblem(range.overColour, "style.range.over_colour")?.let { return it }
        colourProblem(range.underColour, "style.range.under_colour")?.let { return it }
        return null
    }

    // -- section resets ---------------------------------------------------------

    /**
     * Section reset for Face & bezel: clears `style.face` except the
     * Geometry-owned `radius`, plus `style.bezel`, `style.effects`,
     * `style.stale` and the palette tokens that section owns (`face`,
     * `face_accent`, `bezel`, `bezel_accent`). The face image asset is pruned
     * only when no other slot references it. `trim` belongs to Scale & ticks
     * and `plate` to Labels & text; state colours, other palette tokens, other
     * style blocks and all data stay.
     */
    fun resetFaceAndBezel(gauge: JsonObject): JsonObject {
        val faceImage = facts(gauge).face.image
        val cleared = withoutStyleBlockExcept(gauge, "face", setOf("radius"))
        val blocksCleared = withoutStyleBlocks(cleared, "bezel", "effects", "stale")
        val tokensCleared = withoutPaletteTokens(
            blocksCleared,
            setOf("face", "face_accent", "bezel", "bezel_accent"),
        )
        return pruneAssetIfUnreferenced(tokensCleared, faceImage)
    }

    // -- behavior data (Spec #190) ---------------------------------------------

    /** The gauge document with `data` behavior fields replaced; null removes each. */
    fun withBehavior(gauge: JsonObject, behavior: Behavior): JsonObject =
        writeDataFields(
            gauge,
            linkedMapOf(
                "value_scale" to behavior.valueScale?.let(::JsonPrimitive),
                "value_offset" to behavior.valueOffset?.let(::JsonPrimitive),
                "multiplier" to behavior.multiplier?.let(::JsonPrimitive),
                "peak_hold" to behavior.peakHold?.let(::JsonPrimitive),
                "min_hold" to behavior.minHold?.let(::JsonPrimitive),
            ),
        )

    /** Writes only `data.value_scale` and `data.value_offset`. */
    fun withValueScaleOffset(gauge: JsonObject, valueScale: Double?, valueOffset: Double?): JsonObject =
        writeDataFields(
            gauge,
            linkedMapOf(
                "value_scale" to valueScale?.let(::JsonPrimitive),
                "value_offset" to valueOffset?.let(::JsonPrimitive),
            ),
        )

    /** Writes only `data.multiplier` (null removes the display multiplier). */
    fun withMultiplier(gauge: JsonObject, multiplier: Double?): JsonObject =
        writeDataFields(gauge, mapOf("multiplier" to multiplier?.let(::JsonPrimitive)))

    /** Writes only the `data.peak_hold` / `data.min_hold` toggles. */
    fun withTelltaleToggles(gauge: JsonObject, peakHold: Boolean?, minHold: Boolean?): JsonObject =
        writeDataFields(
            gauge,
            linkedMapOf(
                "peak_hold" to peakHold?.let(::JsonPrimitive),
                "min_hold" to minHold?.let(::JsonPrimitive),
            ),
        )

    /** Writes only `data.digits`; null removes the override (the readout uses 0). */
    fun withDataDigits(gauge: JsonObject, digits: Int?): JsonObject =
        writeDataFields(gauge, mapOf("digits" to digits?.let(::JsonPrimitive)))

    /** Why [digits] cannot be written as `data.digits`, or null. */
    fun digitsProblem(digits: Int?): String? {
        if (digits == null) return null
        if (digits !in 0..6) return "data.digits must be a whole number from 0 to 6."
        return null
    }

    /** Why [behavior] cannot be written, or null when it can. */
    @Suppress("UNUSED_PARAMETER")
    fun behaviorProblem(gauge: JsonObject, behavior: Behavior): String? {
        behavior.valueScale?.let { value ->
            if (!value.isFinite()) return "data.value_scale must be a finite number."
        }
        behavior.valueOffset?.let { value ->
            if (!value.isFinite()) return "data.value_offset must be a finite number."
        }
        behavior.multiplier?.let { value ->
            if (!value.isFinite() || value == 0.0) {
                return "data.multiplier must be a non-zero finite number."
            }
        }
        return null
    }

    /** Binding-section reset for the value transform: clears scale and offset only. */
    fun resetValueTransform(gauge: JsonObject): JsonObject =
        withoutDataKeys(gauge, "value_scale", "value_offset")

    // -- scale (data.scale) -----------------------------------------------------

    /** The gauge document with `data.scale` replaced; an empty scale removes the key. */
    fun withScale(gauge: JsonObject, scale: Scale): JsonObject =
        writeDataBlock(
            gauge,
            "scale",
            linkedMapOf(
                "type" to scale.type?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
                "breakpoints" to scale.breakpoints.takeIf { it.isNotEmpty() }?.let { points ->
                    JsonArray(points.map(::breakpointJson))
                },
            ),
        )

    /** Appends one breakpoint to `data.scale.breakpoints`. */
    fun addBreakpoint(gauge: JsonObject, breakpoint: ScaleBreakpoint): JsonObject =
        writeBreakpoints(gauge, facts(gauge).scale.breakpoints + breakpoint)

    /** Replaces one breakpoint by index; an out-of-range index is a no-op. */
    fun updateBreakpoint(gauge: JsonObject, index: Int, breakpoint: ScaleBreakpoint): JsonObject {
        val points = facts(gauge).scale.breakpoints
        if (index !in points.indices) return gauge
        return writeBreakpoints(gauge, points.toMutableList().also { it[index] = breakpoint })
    }

    /** Removes one breakpoint by index; an out-of-range index is a no-op. */
    fun removeBreakpoint(gauge: JsonObject, index: Int): JsonObject {
        val points = facts(gauge).scale.breakpoints
        if (index !in points.indices) return gauge
        return writeBreakpoints(gauge, points.toMutableList().also { it.removeAt(index) })
    }

    private fun writeBreakpoints(gauge: JsonObject, points: List<ScaleBreakpoint>): JsonObject =
        writeDataBlock(
            gauge,
            "scale",
            mapOf(
                "breakpoints" to points.takeIf { it.isNotEmpty() }?.let { list ->
                    JsonArray(list.map(::breakpointJson))
                },
            ),
        )

    private fun breakpointJson(point: ScaleBreakpoint): JsonObject = JsonObject(
        linkedMapOf(
            "value" to JsonPrimitive(point.value),
            "pct" to JsonPrimitive(point.pct),
        ),
    )

    /** Why [scale] cannot be written against [gauge], or null when it can. */
    fun scaleProblem(gauge: JsonObject, scale: Scale): String? =
        scaleValidationProblem(scale) {
            val range = gauge.obj("data")?.obj("range")
            val min = range?.dbl("min")
            val max = range?.dbl("max")
            if (min == null || max == null || !min.isFinite() || !max.isFinite() ||
                min <= 0.0 || max <= 0.0
            ) {
                "data.scale.type \"log\" requires a positive data.range (min and max greater than 0)."
            } else {
                null
            }
        }

    /** Document-independent scale validation (log range is checked by [scaleProblem]). */
    fun scaleFieldsProblem(scale: Scale): String? = scaleValidationProblem(scale) { null }

    private fun scaleValidationProblem(scale: Scale, logRangeProblem: () -> String?): String? {
        enumProblem(scale.type, "data.scale.type", SCALE_TYPES)?.let { return it }
        val type = scale.type ?: "linear"
        if (scale.breakpoints.size > MAX_BREAKPOINTS) {
            return "data.scale.breakpoints supports at most $MAX_BREAKPOINTS points."
        }
        if (type != "custom" && scale.breakpoints.isNotEmpty()) {
            return "data.scale.breakpoints are only used by a custom scale."
        }
        if (type == "log") {
            logRangeProblem()?.let { return it }
        }
        if (type == "custom") {
            if (scale.breakpoints.size < 2) {
                return "data.scale.breakpoints must have at least 2 entries for a custom scale."
            }
            var previousValue: Double? = null
            var previousPct: Double? = null
            scale.breakpoints.forEachIndexed { index, point ->
                val base = "data.scale.breakpoints[$index]"
                if (!point.value.isFinite()) return "$base.value must be a finite number."
                if (!point.pct.isFinite()) return "$base.pct must be a finite number."
                if (point.pct < 0.0 || point.pct > 1.0) {
                    return "$base.pct must be within 0..1."
                }
                val prevValue = previousValue
                if (prevValue != null && point.value <= prevValue) {
                    return "$base.value must be strictly greater than the previous breakpoint."
                }
                val prevPct = previousPct
                if (prevPct != null && point.pct <= prevPct) {
                    return "$base.pct must be strictly greater than the previous breakpoint."
                }
                previousValue = point.value
                previousPct = point.pct
            }
            if (scale.breakpoints.first().pct != 0.0) {
                return "data.scale.breakpoints[0].pct must be 0 to span the scale start."
            }
            if (scale.breakpoints.last().pct != 1.0) {
                return "data.scale.breakpoints[${scale.breakpoints.lastIndex}].pct must be 1 to span the scale end."
            }
        }
        return null
    }

    // -- ticks + track ----------------------------------------------------------

    /** The gauge document with `style.ticks` replaced; null fields are removed. */
    fun withTicks(gauge: JsonObject, ticks: Ticks): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "major" to ticks.major?.let(::JsonPrimitive),
            "minor_per_major" to ticks.minorPerMajor?.let(::JsonPrimitive),
            "length" to ticks.length?.let(::JsonPrimitive),
            "width" to ticks.width?.let(::JsonPrimitive),
            "placement" to ticks.placement?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "skip_small" to ticks.skipSmall?.let(::JsonPrimitive),
            "major_step" to ticks.majorStep?.let(::JsonPrimitive),
            "mid_step" to ticks.midStep?.let(::JsonPrimitive),
            "minor_step" to ticks.minorStep?.let(::JsonPrimitive),
            "mid_per_major" to ticks.midPerMajor?.let(::JsonPrimitive),
            "mid_length" to ticks.midLength?.let(::JsonPrimitive),
            "mid_width" to ticks.midWidth?.let(::JsonPrimitive),
            "mid_colour" to colourValue(ticks.midColour)?.let(::JsonPrimitive),
            "minor_length" to ticks.minorLength?.let(::JsonPrimitive),
            "minor_width" to ticks.minorWidth?.let(::JsonPrimitive),
            "minor_colour" to colourValue(ticks.minorColour)?.let(::JsonPrimitive),
            "colour" to colourValue(ticks.colour)?.let(::JsonPrimitive),
            "shape" to ticks.shape?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "radius" to ticks.radius?.let(::JsonPrimitive),
            "zone_colours" to ticks.zoneColours?.let(::JsonPrimitive),
        )
        return writeStyleBlock(gauge, "ticks", fields)
    }

    /** Why [ticks] cannot be written, or null when it can. */
    fun ticksProblem(ticks: Ticks): String? {
        intRangeProblem(ticks.major, "style.ticks.major", 0, 120)?.let { return it }
        intRangeProblem(ticks.minorPerMajor, "style.ticks.minor_per_major", 0, 24)?.let { return it }
        intRangeProblem(ticks.midPerMajor, "style.ticks.mid_per_major", 0, 24)?.let { return it }
        positiveProblem(ticks.majorStep, "style.ticks.major_step")?.let { return it }
        positiveProblem(ticks.midStep, "style.ticks.mid_step")?.let { return it }
        positiveProblem(ticks.minorStep, "style.ticks.minor_step")?.let { return it }
        rangeProblem(ticks.length, "style.ticks.length", 0.0, 1.0)?.let { return it }
        rangeProblem(ticks.width, "style.ticks.width", 0.0, 0.5)?.let { return it }
        rangeProblem(ticks.midLength, "style.ticks.mid_length", 0.0, 1.0)?.let { return it }
        rangeProblem(ticks.midWidth, "style.ticks.mid_width", 0.0, 0.5)?.let { return it }
        rangeProblem(ticks.minorLength, "style.ticks.minor_length", 0.0, 1.0)?.let { return it }
        rangeProblem(ticks.minorWidth, "style.ticks.minor_width", 0.0, 0.5)?.let { return it }
        rangeProblem(ticks.radius, "style.ticks.radius", 0.0, 1.5)?.let { return it }
        enumProblem(ticks.placement, "style.ticks.placement", TICK_PLACEMENTS)?.let { return it }
        enumProblem(ticks.shape, "style.ticks.shape", TICK_SHAPES)?.let { return it }
        colourProblem(ticks.midColour, "style.ticks.mid_colour")?.let { return it }
        colourProblem(ticks.minorColour, "style.ticks.minor_colour")?.let { return it }
        colourProblem(ticks.colour, "style.ticks.colour")?.let { return it }
        return null
    }

    /** The gauge document with `style.track` replaced; null fields are removed. */
    fun withTrack(gauge: JsonObject, track: Track): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "visible" to track.visible?.let(::JsonPrimitive),
            "width" to track.width?.let(::JsonPrimitive),
            "colour" to colourValue(track.colour)?.let(::JsonPrimitive),
            "opacity" to track.opacity?.let(::JsonPrimitive),
            "radius" to track.radius?.let(::JsonPrimitive),
            "caps" to track.caps?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
        )
        return writeStyleBlock(gauge, "track", fields)
    }

    /** Why [track] cannot be written, or null when it can. */
    fun trackProblem(track: Track): String? {
        rangeProblem(track.width, "style.track.width", 0.0, 0.5)?.let { return it }
        colourProblem(track.colour, "style.track.colour")?.let { return it }
        rangeProblem(track.opacity, "style.track.opacity", 0.0, 1.0)?.let { return it }
        rangeProblem(track.radius, "style.track.radius", 0.0, 1.5)?.let { return it }
        enumProblem(track.caps, "style.track.caps", LINE_CAPS)?.let { return it }
        return null
    }

    /** Section reset for Scale & ticks: clears `data.scale`, `style.ticks`, `style.track`, `style.range` and `palette.trim`. */
    fun resetScaleAndTicks(gauge: JsonObject): JsonObject {
        val cleared = withoutDataKeys(gauge, "scale")
        val withoutBlocks = withoutStyleBlocks(cleared, "ticks", "track", "range")
        return withoutPaletteTokens(withoutBlocks, setOf("trim"))
    }

    // -- motion primitives, refresh rate, startup sweep (Spec #190) -------------

    /** The gauge document with motion primitives / refresh / startup sweep replaced. */
    fun withMotion(gauge: JsonObject, motion: Motion): JsonObject =
        writeMotionFields(
            gauge,
            linkedMapOf(
                "model" to motion.model?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
                "tau_ms" to motion.tauMs?.let(::JsonPrimitive),
                "stiffness" to motion.stiffness?.let(::JsonPrimitive),
                "damping_ratio" to motion.dampingRatio?.let(::JsonPrimitive),
                "rise_scale" to motion.riseScale?.let(::JsonPrimitive),
                "fall_scale" to motion.fallScale?.let(::JsonPrimitive),
                "max_slew" to motion.maxSlew?.let(::JsonPrimitive),
                "deadband" to motion.deadband?.let(::JsonPrimitive),
                "refresh_hz" to motion.refreshHz?.let(::JsonPrimitive),
                "startup_sweep" to motion.startupSweep?.let(::startupSweepJson),
            ),
        )

    /** Writes only `motion.startup_sweep`; null removes it (disabling the sweep). */
    fun withStartupSweep(gauge: JsonObject, sweep: StartupSweep?): JsonObject =
        writeMotionFields(gauge, mapOf("startup_sweep" to sweep?.let(::startupSweepJson)))

    /** Writes only `motion.refresh_hz`; null removes the per-gauge draw rate. */
    fun withRefreshHz(gauge: JsonObject, refreshHz: Double?): JsonObject =
        writeMotionFields(gauge, mapOf("refresh_hz" to refreshHz?.let(::JsonPrimitive)))

    /** `{}` is valid and meaningful for startup_sweep (enabled with defaults). */
    private fun startupSweepJson(sweep: StartupSweep): JsonObject = JsonObject(
        linkedMapOf(
            "duration_ms" to sweep.durationMs?.let(::JsonPrimitive),
            "easing" to sweep.easing?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
        ).filterValues { it != null }.mapValues { it.value!! },
    )

    /** Why [motion] cannot be written, or null when it can. */
    fun motionProblem(motion: Motion): String? {
        enumProblem(motion.model, "motion.model", MOTION_MODELS)?.let { return it }
        positiveProblem(motion.tauMs, "motion.tau_ms")?.let { return it }
        positiveProblem(motion.stiffness, "motion.stiffness")?.let { return it }
        positiveProblem(motion.dampingRatio, "motion.damping_ratio")?.let { return it }
        positiveProblem(motion.riseScale, "motion.rise_scale")?.let { return it }
        positiveProblem(motion.fallScale, "motion.fall_scale")?.let { return it }
        positiveProblem(motion.maxSlew, "motion.max_slew")?.let { return it }
        motion.deadband?.let { value ->
            if (!value.isFinite()) return "motion.deadband must be a finite number."
            if (value < 0.0 || value >= 0.5) return "motion.deadband must be within 0..0.5 (0.5 exclusive)."
        }
        rangeProblem(motion.refreshHz, "motion.refresh_hz", 1.0, 120.0)?.let { return it }
        motion.startupSweep?.let { sweep ->
            sweep.durationMs?.let { duration ->
                rangeProblem(
                    duration,
                    "motion.startup_sweep.duration_ms",
                    STARTUP_DURATION_MIN_MS,
                    STARTUP_DURATION_MAX_MS,
                )?.let { return it }
            }
            enumProblem(sweep.easing, "motion.startup_sweep.easing", STARTUP_EASINGS)?.let { return it }
        }
        return null
    }

    /** Section reset for Gauge response primitives: keeps preset and threshold motion keys. */
    fun resetMotionPrimitives(gauge: JsonObject): JsonObject =
        withoutMotionKeys(
            gauge,
            "model", "tau_ms", "stiffness", "damping_ratio", "rise_scale", "fall_scale",
            "max_slew", "deadband", "refresh_hz", "startup_sweep",
        )

    // -- labels (style.labels) --------------------------------------------------

    /** The gauge document with `style.labels` replaced; null fields are removed. */
    fun withLabels(gauge: JsonObject, labels: Labels): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "font" to fontJson(labels.font),
            "size" to labels.size?.let(::JsonPrimitive),
            "rotation" to labels.rotation?.let(::JsonPrimitive),
            "every" to labels.every?.let(::JsonPrimitive),
            "radius" to labels.radius?.let(::JsonPrimitive),
            "colour" to colourValue(labels.colour)?.let(::JsonPrimitive),
            "orientation" to labels.orientation?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "digits" to labels.digits?.let(::JsonPrimitive),
            "zone_colours" to labels.zoneColours?.let(::JsonPrimitive),
        )
        return writeStyleBlock(gauge, "labels", fields)
    }

    /** Why [labels] cannot be written, or null when it can. */
    fun labelsProblem(labels: Labels): String? {
        fontProblem(labels.font, "style.labels.font")?.let { return it }
        rangeProblem(labels.size, "style.labels.size", 0.0, 2.0)?.let { return it }
        rangeProblem(labels.rotation, "style.labels.rotation", -360.0, 360.0)?.let { return it }
        labels.every?.let { every ->
            if (every < 1) return "style.labels.every must be a whole number of at least 1."
        }
        rangeProblem(labels.radius, "style.labels.radius", 0.0, 1.5)?.let { return it }
        colourProblem(labels.colour, "style.labels.colour")?.let { return it }
        enumProblem(labels.orientation, "style.labels.orientation", LABEL_ORIENTATIONS)?.let { return it }
        labels.digits?.let { digits ->
            if (digits !in 0..6) return "style.labels.digits must be a whole number from 0 to 6."
        }
        return null
    }

    // -- title (style.title) ----------------------------------------------------

    /** The gauge document with `style.title` replaced; null fields are removed. */
    fun withTitle(gauge: JsonObject, title: Title): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "text" to title.text?.trim()?.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive),
            "font" to fontJson(title.font),
            "size" to title.size?.let(::JsonPrimitive),
            "transform" to title.transform?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "position" to title.position?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "radius" to title.radius?.let(::JsonPrimitive),
        )
        return writeStyleBlock(gauge, "title", fields)
    }

    /**
     * Why [title] cannot be written, or null when it can. Blank `title.text`
     * is valid and clears the override (the renderer falls back to the gauge
     * name, matching the desktop model/validator).
     */
    fun titleProblem(title: Title): String? {
        fontProblem(title.font, "style.title.font")?.let { return it }
        rangeProblem(title.size, "style.title.size", 0.0, 2.0)?.let { return it }
        enumProblem(title.transform, "style.title.transform", TITLE_TRANSFORMS)?.let { return it }
        enumProblem(title.position, "style.title.position", TITLE_POSITIONS)?.let { return it }
        rangeProblem(title.radius, "style.title.radius", 0.0, 1.5)?.let { return it }
        return null
    }

    // -- readout (style.readout) ------------------------------------------------

    /** The gauge document with `style.readout` replaced; null fields are removed. */
    fun withReadout(gauge: JsonObject, readout: Readout): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "font" to fontJson(readout.font),
            "size" to readout.size?.let(::JsonPrimitive),
            "tabular" to readout.tabular?.let(::JsonPrimitive),
            "plate" to readout.plate?.let(::JsonPrimitive),
            "plate_radius" to readout.plateRadius?.let(::JsonPrimitive),
            "unit_inline" to readout.unitInline?.let(::JsonPrimitive),
            "align" to readout.align?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "radius" to readout.radius?.let(::JsonPrimitive),
        )
        return writeStyleBlock(gauge, "readout", fields)
    }

    /** Why [readout] cannot be written, or null when it can. */
    fun readoutProblem(readout: Readout): String? {
        fontProblem(readout.font, "style.readout.font")?.let { return it }
        rangeProblem(readout.size, "style.readout.size", 0.0, 2.0)?.let { return it }
        rangeProblem(readout.plateRadius, "style.readout.plate_radius", 0.0, 0.5)?.let { return it }
        enumProblem(readout.align, "style.readout.align", TEXT_ALIGNS)?.let { return it }
        rangeProblem(readout.radius, "style.readout.radius", 0.0, 1.5)?.let { return it }
        return null
    }

    // -- branding (style.branding) ----------------------------------------------

    /** The gauge document with `style.branding` replaced; null fields are removed. */
    fun withBranding(gauge: JsonObject, branding: Branding): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "image" to branding.image?.trim()?.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive),
            "x" to branding.x?.let(::JsonPrimitive),
            "y" to branding.y?.let(::JsonPrimitive),
            "width" to branding.width?.let(::JsonPrimitive),
            "opacity" to branding.opacity?.let(::JsonPrimitive),
        )
        return writeStyleBlock(gauge, "branding", fields)
    }

    /**
     * The gauge document with `style.branding.image` replaced or removed, upserting
     * a picked asset and pruning only the replaced asset when unreferenced.
     */
    fun withBrandingImage(gauge: JsonObject, asset: JsonObject?): JsonObject =
        withImageSlot(gauge, asset, "branding", { it.branding.image })

    /** Why [branding] cannot be written against [gauge], or null when it can. */
    fun brandingProblem(gauge: JsonObject, branding: Branding): String? =
        brandingValidationProblem(branding) { image ->
            if (image.trim() !in imageIds(gauge)) {
                "style.branding.image \"$image\" is not an image in this gauge's assets."
            } else {
                null
            }
        }

    /** Document-independent branding validation (used for local draft refusal). */
    fun brandingFieldsProblem(branding: Branding): String? =
        brandingValidationProblem(branding) { null }

    private fun brandingValidationProblem(
        branding: Branding,
        imageProblem: (String) -> String?,
    ): String? {
        if (branding == Branding()) return null
        val image = branding.image
        if (image == null || image.trim().isEmpty()) {
            return "style.branding.image is required."
        }
        imageProblem(image)?.let { return it }
        if (branding.x == null) return "style.branding.x is required."
        rangeProblem(branding.x, "style.branding.x", 0.0, 1.0)?.let { return it }
        if (branding.y == null) return "style.branding.y is required."
        rangeProblem(branding.y, "style.branding.y", 0.0, 1.0)?.let { return it }
        if (branding.width == null) return "style.branding.width is required."
        positiveProblem(branding.width, "style.branding.width")?.let { return it }
        if (branding.width > 1.0) {
            return "style.branding.width must be within 0..1 (fraction of the short edge)."
        }
        rangeProblem(branding.opacity, "style.branding.opacity", 0.0, 1.0)?.let { return it }
        return null
    }

    /** Section reset for Labels & text (owns `palette.label`, `value` and `plate`). */
    fun resetLabelsAndText(gauge: JsonObject): JsonObject {
        val brandingImage = facts(gauge).branding.image
        val labelsCleared = withoutStyleBlockExcept(gauge, "labels", setOf("radius"))
        val titleCleared = withoutStyleBlockExcept(labelsCleared, "title", setOf("radius"))
        val readoutCleared = withoutStyleBlockExcept(titleCleared, "readout", setOf("radius"))
        val cleared = withoutStyleBlocks(readoutCleared, "branding")
        val withoutPalette = withoutPaletteTokens(cleared, setOf("label", "value", "plate"))
        val withoutNumbers = withoutDataKeys(withoutPalette, "multiplier", "digits")
        return pruneAssetIfUnreferenced(withoutNumbers, brandingImage)
    }

    // -- zones + markers + telltales (Spec #193 #185) ---------------------------

    /** The gauge document with `style.zones` replaced; null fields are removed. */
    fun withZones(gauge: JsonObject, zones: Zones): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "width" to zones.width?.let(::JsonPrimitive),
            "inset" to zones.inset?.let(::JsonPrimitive),
            "opacity" to zones.opacity?.let(::JsonPrimitive),
            "rounded_caps" to zones.roundedCaps?.let(::JsonPrimitive),
            "normal" to zones.normal?.let(::JsonPrimitive),
            "redline" to zones.redline?.let(::JsonPrimitive),
            "redline_width" to zones.redlineWidth?.let(::JsonPrimitive),
        )
        return writeStyleBlock(gauge, "zones", fields)
    }

    /** Why [zones] cannot be written, or null when it can. */
    fun zonesProblem(zones: Zones): String? {
        rangeProblem(zones.width, "style.zones.width", 0.0, 0.5)?.let { return it }
        rangeProblem(zones.inset, "style.zones.inset", 0.0, 1.0)?.let { return it }
        rangeProblem(zones.opacity, "style.zones.opacity", 0.0, 1.0)?.let { return it }
        rangeProblem(zones.redlineWidth, "style.zones.redline_width", 0.0, 0.5)?.let { return it }
        return null
    }

    /** The gauge document with `style.markers` replaced; an empty list removes the key. */
    fun withMarkers(gauge: JsonObject, markers: List<Marker>): JsonObject =
        writeMarkers(gauge, markers)

    /** Appends one marker to `style.markers`. */
    fun addMarker(gauge: JsonObject, marker: Marker): JsonObject =
        writeMarkers(gauge, facts(gauge).markers + marker)

    /** Replaces one marker by index; an out-of-range index is a no-op. */
    fun updateMarker(gauge: JsonObject, index: Int, marker: Marker): JsonObject {
        val markers = facts(gauge).markers
        if (index !in markers.indices) return gauge
        return writeMarkers(gauge, markers.toMutableList().also { it[index] = marker })
    }

    /** Removes one marker by index; an out-of-range index is a no-op. */
    fun removeMarker(gauge: JsonObject, index: Int): JsonObject {
        val markers = facts(gauge).markers
        if (index !in markers.indices) return gauge
        return writeMarkers(gauge, markers.toMutableList().also { it.removeAt(index) })
    }

    private fun writeMarkers(gauge: JsonObject, markers: List<Marker>): JsonObject {
        val style = gauge.obj("style") ?: JsonObject(emptyMap())
        if (markers.isEmpty()) return styleDocument(gauge, JsonObject(style - "markers"))
        val incoming = JsonArray(markers.map(::markerJson))
        val preserved = preserveNumericTokens(style["markers"], incoming)
        return styleDocument(gauge, JsonObject(style + ("markers" to preserved)))
    }

    private fun markerJson(marker: Marker): JsonObject = JsonObject(
        linkedMapOf<String, JsonElement?>(
            "value" to marker.value?.let(::JsonPrimitive),
            "input" to marker.input?.trim()?.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive),
            "label" to marker.label?.trim()?.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive),
            "colour" to colourValue(marker.colour)?.let(::JsonPrimitive),
            "shape" to marker.shape?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "radius" to marker.radius?.let(::JsonPrimitive),
            "width" to marker.width?.let(::JsonPrimitive),
            "opacity" to marker.opacity?.let(::JsonPrimitive),
        ).filterValues { it != null }.mapValues { it.value!! },
    )

    /** Why [marker] at [index] cannot be written against [gauge], or null. */
    fun markerProblem(gauge: JsonObject, marker: Marker, index: Int = 0): String? =
        markerValidationProblem(marker, index) { name ->
            if (name !in inputNames(gauge)) {
                "style.markers[$index].input \"$name\" is not one of data.inputs."
            } else {
                null
            }
        }

    /** Document-independent marker validation (used for local draft refusal). */
    fun markerFieldsProblem(marker: Marker, index: Int = 0): String? =
        markerValidationProblem(marker, index) { null }

    private fun markerValidationProblem(
        marker: Marker,
        index: Int,
        inputProblem: (String) -> String?,
    ): String? {
        val base = "style.markers[$index]"
        val hasValue = marker.value != null
        val hasInput = marker.input != null
        if (hasValue == hasInput) {
            return "$base must have exactly one of value or input."
        }
        marker.value?.let { value ->
            if (!value.isFinite()) return "$base.value must be a finite number."
        }
        marker.input?.let { input ->
            val name = input.trim()
            if (name.isEmpty()) return "$base.input must not be blank."
            inputProblem(name)?.let { return it }
        }
        colourProblem(marker.colour, "$base.colour")?.let { return it }
        enumProblem(marker.shape, "$base.shape", MARKER_SHAPES)?.let { return it }
        rangeProblem(marker.radius, "$base.radius", 0.0, 1.5)?.let { return it }
        rangeProblem(marker.width, "$base.width", 0.0, 0.5)?.let { return it }
        rangeProblem(marker.opacity, "$base.opacity", 0.0, 1.0)?.let { return it }
        return null
    }

    /** Why [markers] cannot be written against [gauge], or null when they can. */
    fun markersProblem(gauge: JsonObject, markers: List<Marker>): String? {
        if (markers.size > MAX_MARKERS) {
            return "style.markers supports at most $MAX_MARKERS markers."
        }
        markers.forEachIndexed { index, marker ->
            markerProblem(gauge, marker, index)?.let { return it }
        }
        return null
    }

    /** The gauge document with `style.telltales` replaced; null sides are removed. */
    fun withTelltales(gauge: JsonObject, telltales: Telltales): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "peak" to telltales.peak?.let(::telltaleJson),
            "min" to telltales.min?.let(::telltaleJson),
        )
        return writeStyleBlock(gauge, "telltales", fields)
    }

    private fun telltaleJson(spec: Telltale): JsonObject = JsonObject(
        linkedMapOf<String, JsonElement?>(
            "shape" to spec.shape?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "colour" to colourValue(spec.colour)?.let(::JsonPrimitive),
            "size" to spec.size?.let(::JsonPrimitive),
            "radius" to spec.radius?.let(::JsonPrimitive),
            "width" to spec.width?.let(::JsonPrimitive),
            "opacity" to spec.opacity?.let(::JsonPrimitive),
        ).filterValues { it != null }.mapValues { it.value!! },
    )

    /** Why [telltales] cannot be written, or null when they can. */
    fun telltalesProblem(telltales: Telltales): String? {
        telltales.peak?.let { telltaleProblem(it, "style.telltales.peak") }?.let { return it }
        telltales.min?.let { telltaleProblem(it, "style.telltales.min") }?.let { return it }
        return null
    }

    private fun telltaleProblem(spec: Telltale, base: String): String? {
        enumProblem(spec.shape, "$base.shape", MARKER_SHAPES)?.let { return it }
        colourProblem(spec.colour, "$base.colour")?.let { return it }
        rangeProblem(spec.size, "$base.size", 0.0, 1.0)?.let { return it }
        rangeProblem(spec.radius, "$base.radius", 0.0, 1.5)?.let { return it }
        rangeProblem(spec.width, "$base.width", 0.0, 0.5)?.let { return it }
        rangeProblem(spec.opacity, "$base.opacity", 0.0, 1.0)?.let { return it }
        return null
    }

    /** Section reset for Zones & markers. */
    fun resetZonesAndMarkers(gauge: JsonObject): JsonObject {
        val cleared = withoutStyleBlocks(gauge, "zones", "markers", "telltales")
        val withoutPalette = withoutPaletteTokens(cleared, setOf("normal"))
        return withoutDataKeys(withoutPalette, "peak_hold", "min_hold")
    }

    // -- needle + indicator (Spec #193 #186) -----------------------------------

    /** The gauge document with `style.needle` replaced; null fields are removed. */
    fun withNeedle(gauge: JsonObject, needle: Needle): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "shape" to needle.shape?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "length" to needle.length?.let(::JsonPrimitive),
            "width" to needle.width?.let(::JsonPrimitive),
            "taper" to needle.taper?.let(::JsonPrimitive),
            "image" to needle.image?.trim()?.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive),
            "glow" to needle.glow?.let(::JsonPrimitive),
            "shadow" to needle.shadow?.let(::JsonPrimitive),
            "hub_radius" to needle.hubRadius?.let(::JsonPrimitive),
            "hub_finish" to needle.hubFinish?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "tail" to needle.tail?.let(::needleTailJson),
        )
        return writeStyleBlock(gauge, "needle", fields)
    }

    private fun needleTailJson(tail: NeedleTail): JsonObject = JsonObject(
        linkedMapOf<String, JsonElement?>(
            "length" to JsonPrimitive(tail.length),
            "width" to tail.width?.let(::JsonPrimitive),
            "taper" to tail.taper?.let(::JsonPrimitive),
        ).filterValues { it != null }.mapValues { it.value!! },
    )

    /**
     * The gauge document with `style.needle.image` replaced or removed, upserting
     * a picked asset and pruning only the replaced asset when unreferenced.
     * Picking an asset also seeds `style.needle.shape = "image"` so the picked
     * artwork is what renders.
     */
    fun withNeedleImage(gauge: JsonObject, asset: JsonObject?): JsonObject {
        val assetId = asset?.str("id")
        if (asset != null && assetId == null) return gauge
        val next = withImageSlot(gauge, asset, "needle", { it.needle.image })
        if (asset != null) {
            return writeStyleBlock(next, "needle", mapOf("shape" to JsonPrimitive("image")))
        }
        // Removing the picked image must not leave the renderer on the image
        // shape with no artwork; clear the override so the family default applies.
        return if (facts(next).needle.shape == "image") {
            writeStyleBlock(next, "needle", mapOf("shape" to null))
        } else {
            next
        }
    }

    /** Why [needle] cannot be written against [gauge], or null when it can. */
    fun needleProblem(gauge: JsonObject, needle: Needle): String? =
        needleValidationProblem(needle) { id ->
            if (id.trim() !in imageIds(gauge)) {
                "style.needle.image \"$id\" is not an image in this gauge's assets."
            } else {
                null
            }
        }

    /** Document-independent needle validation (used for local draft refusal). */
    fun needleFieldsProblem(needle: Needle): String? = needleValidationProblem(needle) { null }

    private fun needleValidationProblem(needle: Needle, imageProblem: (String) -> String?): String? {
        enumProblem(needle.shape, "style.needle.shape", NEEDLE_SHAPES)?.let { return it }
        rangeProblem(needle.length, "style.needle.length", 0.05, 1.4)?.let { return it }
        rangeProblem(needle.width, "style.needle.width", 0.002, 0.3)?.let { return it }
        rangeProblem(needle.taper, "style.needle.taper", 0.0, 1.0)?.let { return it }
        needle.image?.let { id ->
            if (id.isBlank()) return "style.needle.image must not be empty (omit it instead)."
            imageProblem(id)?.let { return it }
        }
        rangeProblem(needle.glow, "style.needle.glow", 0.0, 1.0)?.let { return it }
        rangeProblem(needle.hubRadius, "style.needle.hub_radius", 0.0, 0.3)?.let { return it }
        enumProblem(needle.hubFinish, "style.needle.hub_finish", HUB_FINISHES)?.let { return it }
        needle.tail?.let { tail ->
            rangeProblem(tail.length, "style.needle.tail.length", 0.0, 1.4)?.let { return it }
            rangeProblem(tail.width, "style.needle.tail.width", 0.002, 0.3)?.let { return it }
            rangeProblem(tail.taper, "style.needle.tail.taper", 0.0, 1.0)?.let { return it }
        }
        return null
    }

    /** The gauge document with `style.indicator` replaced; null fields are removed. */
    fun withIndicator(gauge: JsonObject, indicator: Indicator): JsonObject {
        val fields = linkedMapOf<String, JsonElement?>(
            "type" to indicator.type?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "arc_fill" to indicator.arcFill?.let(::arcFillJson),
            "orbit" to indicator.orbit?.let(::orbitJson),
            "segments" to indicator.segments?.let(::segmentsJson),
        )
        return writeStyleBlock(gauge, "indicator", fields)
    }

    private fun arcFillJson(fill: ArcFill): JsonObject? = objectOrNull(
        linkedMapOf(
            "width" to fill.width?.let(::JsonPrimitive),
            "inset" to fill.inset?.let(::JsonPrimitive),
            "caps" to fill.caps?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "colour" to colourValue(fill.colour)?.let(::JsonPrimitive),
        ),
    )

    private fun orbitJson(orbit: Orbit): JsonObject? = objectOrNull(
        linkedMapOf(
            "radius" to orbit.radius?.let(::JsonPrimitive),
            "shape" to orbit.shape?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            "size" to orbit.size?.let(::JsonPrimitive),
            "colour" to colourValue(orbit.colour)?.let(::JsonPrimitive),
        ),
    )

    private fun segmentsJson(segments: Segments): JsonObject? = objectOrNull(
        linkedMapOf(
            "count" to segments.count?.let(::JsonPrimitive),
            "gap" to segments.gap?.let(::JsonPrimitive),
            "start_deg" to segments.startDeg?.let(::JsonPrimitive),
            "symmetric" to segments.symmetric?.let(::JsonPrimitive),
            "width" to segments.width?.let(::JsonPrimitive),
            "radius" to segments.radius?.let(::JsonPrimitive),
            "lit_colour" to colourValue(segments.litColour)?.let(::JsonPrimitive),
            "unlit_colour" to colourValue(segments.unlitColour)?.let(::JsonPrimitive),
        ),
    )

    private fun objectOrNull(fields: Map<String, JsonElement?>): JsonObject? {
        val nonNull = fields.filterValues { it != null }.mapValues { it.value!! }
        return if (nonNull.isEmpty()) null else JsonObject(nonNull)
    }

    /** Why [indicator] cannot be written, or null when it can. */
    fun indicatorProblem(indicator: Indicator): String? {
        enumProblem(indicator.type, "style.indicator.type", INDICATOR_TYPES)?.let { return it }
        indicator.arcFill?.let { fill ->
            rangeProblem(fill.width, "style.indicator.arc_fill.width", 0.0, 0.5)?.let { return it }
            rangeProblem(fill.inset, "style.indicator.arc_fill.inset", 0.0, 1.0)?.let { return it }
            enumProblem(fill.caps, "style.indicator.arc_fill.caps", LINE_CAPS)?.let { return it }
            colourProblem(fill.colour, "style.indicator.arc_fill.colour")?.let { return it }
        }
        indicator.orbit?.let { orbit ->
            rangeProblem(orbit.radius, "style.indicator.orbit.radius", 0.0, 1.5)?.let { return it }
            enumProblem(orbit.shape, "style.indicator.orbit.shape", ORBIT_SHAPES)?.let { return it }
            rangeProblem(orbit.size, "style.indicator.orbit.size", 0.0, 0.5)?.let { return it }
            colourProblem(orbit.colour, "style.indicator.orbit.colour")?.let { return it }
        }
        indicator.segments?.let { segments ->
            segments.count?.let { count ->
                if (count !in 1..MAX_SEGMENTS) {
                    return "style.indicator.segments.count must be a whole number from 1 to $MAX_SEGMENTS."
                }
            }
            rangeProblem(segments.gap, "style.indicator.segments.gap", 0.0, 1.0)?.let { return it }
            rangeProblem(segments.startDeg, "style.indicator.segments.start_deg", 0.0, 360.0)?.let { return it }
            rangeProblem(segments.width, "style.indicator.segments.width", 0.0, 0.5)?.let { return it }
            rangeProblem(segments.radius, "style.indicator.segments.radius", 0.0, 1.5)?.let { return it }
            colourProblem(segments.litColour, "style.indicator.segments.lit_colour")?.let { return it }
            colourProblem(segments.unlitColour, "style.indicator.segments.unlit_colour")?.let { return it }
        }
        return null
    }

    /** Section reset for Needle & indicator. */
    fun resetNeedleAndIndicator(gauge: JsonObject): JsonObject {
        val needleImage = facts(gauge).needle.image
        val cleared = withoutStyleBlocks(gauge, "needle", "indicator")
        val withoutPalette = withoutPaletteTokens(cleared, setOf("needle", "hub", "glow"))
        return pruneAssetIfUnreferenced(withoutPalette, needleImage)
    }

    // -- aggregate validation ---------------------------------------------------

    /**
     * Validates every analog block read from [gauge] (optionally using an
     * already-parsed [analog] facts object) and returns the first refusal, or
     * null when the analog fields are all valid. Absent blocks are valid.
     */
    fun analogProblem(
        gauge: JsonObject,
        analog: AnalogFacts = facts(gauge),
    ): String? {
        behaviorProblem(gauge, analog.behavior)?.let { return it }
        scaleProblem(gauge, analog.scale)?.let { return it }
        dialProblem(analog.dial)?.let { return it }
        faceProblem(gauge, analog.face)?.let { return it }
        bezelProblem(analog.bezel)?.let { return it }
        for ((token, colour) in analog.palette) {
            paletteColourProblem(token, colour)?.let { return it }
        }
        effectsProblem(analog.effects)?.let { return it }
        staleProblem(analog.stale)?.let { return it }
        rangeStyleProblem(analog.range)?.let { return it }
        ticksProblem(analog.ticks)?.let { return it }
        trackProblem(analog.track)?.let { return it }
        labelsProblem(analog.labels)?.let { return it }
        titleProblem(analog.title)?.let { return it }
        readoutProblem(analog.readout)?.let { return it }
        brandingProblem(gauge, analog.branding)?.let { return it }
        zonesProblem(analog.zones)?.let { return it }
        markersProblem(gauge, analog.markers)?.let { return it }
        telltalesProblem(analog.telltales)?.let { return it }
        needleProblem(gauge, analog.needle)?.let { return it }
        indicatorProblem(analog.indicator)?.let { return it }
        motionProblem(analog.motion)?.let { return it }
        return null
    }

    // -- generic helpers --------------------------------------------------------

    /**
     * The one image-slot writer shared by face, branding and needle artwork:
     * upserts the picked asset, writes/removes the slot's asset id, prunes the
     * replaced asset only when nothing else references it, and leaves the
     * document untouched for a malformed asset (no string id).
     */
    private fun withImageSlot(
        gauge: JsonObject,
        asset: JsonObject?,
        block: String,
        currentId: (AnalogFacts) -> String?,
    ): JsonObject {
        val assetId = asset?.str("id")
        if (asset != null && assetId == null) return gauge
        val previousId = currentId(facts(gauge))
        var next = writeStyleBlock(gauge, block, mapOf("image" to assetId?.let(::JsonPrimitive)))
        if (asset != null && assetId != null) {
            next = Backgrounds.withImageAsset(next, asset)
        }
        if (previousId != null && previousId != assetId && !referencesAsset(next, previousId)) {
            next = Backgrounds.withoutImageAsset(next, previousId)
        }
        return next
    }

    /** Applies null-as-remove field writes to a JSON object in order. */
    private fun JsonObject.withFields(fields: Map<String, JsonElement?>): JsonObject {
        var next = this
        for ((key, value) in fields) {
            next = if (value == null) {
                JsonObject(next - key)
            } else {
                JsonObject(next + (key to preserveNumericTokens(next[key], value)))
            }
        }
        return next
    }

    /**
     * Keeps an existing JSON number token when an incoming write carries the
     * same numeric value (so editing one geometry field does not turn a
     * sibling `180` into `180.0`). Nested objects/arrays recurse by key/index.
     */
    private fun preserveNumericTokens(existing: JsonElement?, incoming: JsonElement): JsonElement = when {
        existing is JsonObject && incoming is JsonObject -> JsonObject(
            incoming.mapValues { (key, value) ->
                preserveNumericTokens(existing[key], value)
            },
        )
        existing is JsonArray && incoming is JsonArray -> JsonArray(
            incoming.mapIndexed { index, value ->
                preserveNumericTokens(existing.getOrNull(index), value)
            },
        )
        existing is JsonPrimitive && incoming is JsonPrimitive &&
            !existing.isString && !incoming.isString -> {
            val old = existing.doubleOrNull
            val new = incoming.doubleOrNull
            if (old != null && new != null && old == new) existing else incoming
        }
        else -> incoming
    }

    private fun writeStyleBlock(
        gauge: JsonObject,
        block: String,
        fields: Map<String, JsonElement?>,
    ): JsonObject {
        val style = gauge.obj("style") ?: JsonObject(emptyMap())
        val existing = style.obj(block) ?: JsonObject(emptyMap())
        val next = existing.withFields(fields)
        val nextStyle = if (next.isEmpty()) JsonObject(style - block)
        else JsonObject(style + (block to next))
        return styleDocument(gauge, nextStyle)
    }

    private fun styleDocument(gauge: JsonObject, style: JsonObject): JsonObject =
        if (style.isEmpty()) JsonObject(gauge - "style")
        else JsonObject(gauge + ("style" to style))

    private fun writeDataFields(
        gauge: JsonObject,
        fields: Map<String, JsonElement?>,
    ): JsonObject = withData(gauge) { data -> data.withFields(fields) }

    private fun writeDataBlock(
        gauge: JsonObject,
        block: String,
        fields: Map<String, JsonElement?>,
    ): JsonObject = withData(gauge) { data ->
        val existing = data.obj(block) ?: JsonObject(emptyMap())
        val next = existing.withFields(fields)
        if (next.isEmpty()) JsonObject(data - block)
        else JsonObject(data + (block to next))
    }

    private fun withoutDataKeys(gauge: JsonObject, vararg keys: String): JsonObject {
        val data = gauge.obj("data") ?: return gauge
        var next = data
        for (key in keys) next = JsonObject(next - key)
        return JsonObject(gauge + ("data" to next))
    }

    private fun writeMotionFields(
        gauge: JsonObject,
        fields: Map<String, JsonElement?>,
    ): JsonObject {
        val motion = gauge.obj("motion") ?: JsonObject(emptyMap())
        val next = motion.withFields(fields)
        return if (next.isEmpty()) JsonObject(gauge - "motion")
        else JsonObject(gauge + ("motion" to next))
    }

    private fun withoutMotionKeys(gauge: JsonObject, vararg keys: String): JsonObject {
        val motion = gauge.obj("motion") ?: return gauge
        var next = motion
        for (key in keys) next = JsonObject(next - key)
        return if (next.isEmpty()) JsonObject(gauge - "motion")
        else JsonObject(gauge + ("motion" to next))
    }

    private fun withoutStyleBlocks(gauge: JsonObject, vararg blocks: String): JsonObject {
        val style = gauge.obj("style") ?: return gauge
        var next = style
        for (block in blocks) next = JsonObject(next - block)
        return styleDocument(gauge, next)
    }

    /** Clears every key of one style block except the [keep] names. */
    private fun withoutStyleBlockExcept(
        gauge: JsonObject,
        block: String,
        keep: Set<String>,
    ): JsonObject {
        val style = gauge.obj("style") ?: return gauge
        val existing = style.obj(block) ?: return gauge
        if (existing.keys.all { it in keep }) return gauge
        val next = JsonObject(existing.filterKeys { it in keep })
        val nextStyle = if (next.isEmpty()) JsonObject(style - block)
        else JsonObject(style + (block to next))
        return styleDocument(gauge, nextStyle)
    }

    /** Drops [assetId] from `assets.images` when nothing else references it. */
    private fun pruneAssetIfUnreferenced(gauge: JsonObject, assetId: String?): JsonObject {
        val id = assetId?.trim()?.takeIf { it.isNotEmpty() } ?: return gauge
        if (referencesAsset(gauge, id)) return gauge
        return Backgrounds.withoutImageAsset(gauge, id)
    }

    private fun withoutStyleKey(gauge: JsonObject, block: String, key: String): JsonObject {
        val style = gauge.obj("style") ?: return gauge
        val existing = style.obj(block) ?: return gauge
        if (key !in existing) return gauge
        val next = JsonObject(existing - key)
        val nextStyle = if (next.isEmpty()) JsonObject(style - block)
        else JsonObject(style + (block to next))
        return styleDocument(gauge, nextStyle)
    }

    private fun withoutPaletteTokens(gauge: JsonObject, tokens: Set<String>): JsonObject {
        val style = gauge.obj("style") ?: return gauge
        val palette = style.obj("palette") ?: return gauge
        var next = palette
        for (token in tokens) next = JsonObject(next - token)
        val nextStyle = if (next.isEmpty()) JsonObject(style - "palette")
        else JsonObject(style + ("palette" to next))
        return styleDocument(gauge, nextStyle)
    }

    private fun fontJson(font: FontRef?): JsonObject? {
        if (font == null) return null
        val fields = linkedMapOf<String, JsonElement?>(
            "family" to font.family?.trim()?.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive),
            "weight" to font.weight?.let(::JsonPrimitive),
            "italic" to font.italic?.let(::JsonPrimitive),
            "tracking" to font.tracking?.let(::JsonPrimitive),
        ).filterValues { it != null }.mapValues { it.value!! }
        return if (fields.isEmpty()) null else JsonObject(fields)
    }

    private fun fontProblem(font: FontRef?, path: String): String? {
        if (font == null) return null
        font.family?.let { family ->
            if (family.trim().isEmpty()) return "$path.family must not be blank (omit it instead)."
        }
        font.weight?.let { weight ->
            if (weight !in 100..900) return "$path.weight must be a CSS weight from 100 to 900."
        }
        font.tracking?.let { tracking ->
            if (!tracking.isFinite()) return "$path.tracking must be a finite number of ems."
        }
        return null
    }

    private fun colourValue(colour: String?): String? =
        colour?.trim()?.takeIf { it.isNotEmpty() }

    private fun colourProblem(value: String?, path: String): String? {
        if (value == null) return null
        if (!StateColours.isValid(value)) {
            return "$path \"$value\" is not a colour the desktop accepts " +
                "(use #rrggbb, #rrggbbaa, rgb() or rgba())."
        }
        return null
    }

    private fun positiveProblem(value: Double?, path: String): String? {
        if (value == null) return null
        if (!value.isFinite()) return "$path must be a finite number."
        if (value <= 0.0) return "$path must be greater than 0."
        return null
    }

    /** Image ids present in the gauge's own `assets.images` list. */
    fun imageIds(gauge: JsonObject): Set<String> {
        val images = gauge.obj("assets")?.arr("images") ?: return emptySet()
        return images.mapNotNull { element ->
            (element as? JsonObject)?.str("id")
        }.toSet()
    }

    /** Named inputs (`data.inputs` keys) a marker may reference. */
    fun inputNames(gauge: JsonObject): Set<String> =
        readInputs(gauge.obj("data"))

    /** True when [id] appears as a string anywhere outside the assets block. */
    private fun referencesAsset(gauge: JsonObject, id: String): Boolean =
        containsString(JsonObject(gauge - "assets"), id)

    private fun containsString(element: JsonElement, id: String): Boolean = when (element) {
        is JsonPrimitive -> element.isString && element.content == id
        is JsonArray -> element.any { containsString(it, id) }
        is JsonObject -> element.values.any { containsString(it, id) }
    }

    private fun withData(gauge: JsonObject, edit: (JsonObject) -> JsonObject): JsonObject {
        val data = gauge.obj("data") ?: JsonObject(emptyMap())
        return JsonObject(gauge + ("data" to edit(data)))
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

    /** A non-blank JSON string field; numeric/boolean primitives are not text. */
    private fun JsonObject.str(key: String): String? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        return primitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.dbl(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun enumProblem(value: String?, path: String, allowed: List<String>): String? {
        if (value == null) return null
        if (value !in allowed) {
            return "$path must be one of ${allowed.joinToString(", ")}."
        }
        return null
    }

    private fun intRangeProblem(value: Int?, path: String, min: Int, max: Int): String? {
        if (value == null) return null
        if (value < min || value > max) {
            return "$path must be a whole number within $min..$max."
        }
        return null
    }

    private fun rangeProblem(value: Double?, path: String, min: Double, max: Double): String? {
        if (value == null) return null
        if (!value.isFinite()) return "$path must be a finite number."
        if (value < min || value > max) {
            return "$path must be within ${Thresholds.number(min)}..${Thresholds.number(max)}."
        }
        return null
    }
}
