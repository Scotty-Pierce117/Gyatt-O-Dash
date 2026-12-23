package dev.gyattodash.app

import dev.gyattodash.decoder.AnalogEdits
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM pins for the three later analog editor sections (ticket #202):
 * Labels & text, Zones & markers and Needle & indicator control -> #197
 * helper/validator wiring, list ergonomics, section reset ownership and the
 * pure branding/needle/marker helpers.
 */
class AnalogSectionsModelTest {

    private val base =
        """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"units":"rpm"},"renderer":{"id":"analog-dial"}}"""

    private val inputsBase =
        """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"units":"rpm","inputs":{"boost":{"channel":"MAP"},"lambda":{"channel":"AFR"}}},"renderer":{"id":"analog-dial"}}"""

    private fun gauge(json: String = base): JsonObject =
        Json.parseToJsonElement(json).jsonObject

    private fun at(gauge: JsonObject, path: String): String? {
        var node: JsonObject = gauge
        val parts = path.split(".")
        for (part in parts.dropLast(1)) {
            node = node[part] as? JsonObject ?: return null
        }
        val primitive = node[parts.last()] as? JsonPrimitive ?: return null
        return primitive.contentOrNull
    }

    private fun run(gauge: JsonObject, request: AnalogEditRequest): AnalogEdits.Outcome =
        AnalogEdits.apply(gauge, request.problem(gauge), request.edit)

    private fun written(gauge: JsonObject, request: AnalogEditRequest): JsonObject {
        val outcome = run(gauge, request)
        assertTrue("expected write, got $outcome", outcome is AnalogEdits.Outcome.Written)
        return (outcome as AnalogEdits.Outcome.Written).gauge
    }

    private fun refusedMessage(gauge: JsonObject, request: AnalogEditRequest): String {
        val outcome = run(gauge, request)
        assertTrue("expected refusal, got $outcome", outcome is AnalogEdits.Outcome.Refused)
        return (outcome as AnalogEdits.Outcome.Refused).message
    }

    private fun asset(id: String): JsonObject = JsonObject(
        mapOf(
            "id" to JsonPrimitive(id),
            "kind" to JsonPrimitive("svg"),
            "data" to JsonPrimitive("PHN2Zy8+"),
        ),
    )

    // -- labels, numbers, title, readout, branding -----------------------------

    @Test
    fun `labels title and readout actions write locked fields and validate`() {
        val font = AnalogEdits.FontRef(family = "Inter", weight = 600, italic = true, tracking = 0.02)
        val labels = AnalogEdits.Labels(
            font = font,
            size = 0.12,
            rotation = -5.0,
            every = 2,
            colour = "#abcdef",
            orientation = "radial",
            digits = 2,
            zoneColours = true,
        )
        val withLabels = written(gauge(), AnalogEditorActions.labels(labels))
        assertEquals(labels, AnalogEdits.facts(withLabels).labels)
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.labels(AnalogEdits.Labels(every = 0)))
                .contains("style.labels.every"),
        )
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.labels(AnalogEdits.Labels(orientation = "sideways")))
                .contains("style.labels.orientation"),
        )
        assertTrue(
            refusedMessage(
                gauge(),
                AnalogEditorActions.labels(AnalogEdits.Labels(font = font.copy(weight = 950))),
            ).contains("style.labels.font.weight"),
        )
        assertTrue(
            refusedMessage(
                gauge(),
                AnalogEditorActions.labels(AnalogEdits.Labels(font = font.copy(family = "  "))),
            ).contains("style.labels.font.family"),
        )

        val title = AnalogEdits.Title(
            text = "Boost",
            font = font,
            size = 0.2,
            transform = "upper",
            position = "bottom",
        )
        val withTitle = written(gauge(), AnalogEditorActions.title(title))
        assertEquals(title, AnalogEdits.facts(withTitle).title)
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.title(AnalogEdits.Title(transform = "titlecase")))
                .contains("style.title.transform"),
        )
        // Blank title text is accepted and clears the override (falls back to gauge name).
        val clearedTitle = written(gauge(), AnalogEditorActions.title(AnalogEdits.Title(text = "  ")))
        assertNull(AnalogEdits.facts(clearedTitle).title.text)
        assertNull(at(clearedTitle, "style.title.text"))

        val readout = AnalogEdits.Readout(
            font = font,
            size = 0.18,
            tabular = true,
            plate = true,
            plateRadius = 0.2,
            unitInline = true,
            align = "right",
        )
        val withReadout = written(gauge(), AnalogEditorActions.readout(readout))
        assertEquals(readout, AnalogEdits.facts(withReadout).readout)
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.readout(AnalogEdits.Readout(align = "justify")))
                .contains("style.readout.align"),
        )
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.readout(AnalogEdits.Readout(plateRadius = 1.5)))
                .contains("style.readout.plate_radius"),
        )
        // The readout plate radius is its own field (in this section), not the Geometry radius.
        assertNull(at(withReadout, "style.readout.radius"))
    }

    @Test
    fun `multiplier and readout digits actions touch only their data keys and validate`() {
        val doc = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"units":"rpm","value_scale":2,"digits":1},"renderer":{"id":"analog-dial"}}""",
        )
        val withMultiplier = written(doc, AnalogEditorActions.multiplier(1000.0))
        assertEquals(1000.0, AnalogEdits.facts(withMultiplier).behavior.multiplier!!, 0.0)
        assertEquals("2", at(withMultiplier, "data.value_scale"))
        assertEquals("1", at(withMultiplier, "data.digits"))
        assertTrue(
            refusedMessage(doc, AnalogEditorActions.multiplier(0.0)).contains("data.multiplier"),
        )
        assertTrue(
            refusedMessage(doc, AnalogEditorActions.multiplier(Double.NaN)).contains("data.multiplier"),
        )

        val withDigits = written(doc, AnalogEditorActions.dataDigits(3))
        assertEquals("3", at(withDigits, "data.digits"))
        assertEquals("2", at(withDigits, "data.value_scale"))
        assertTrue(
            refusedMessage(doc, AnalogEditorActions.dataDigits(7)).contains("data.digits"),
        )
        val cleared = written(doc, AnalogEditorActions.dataDigits(null))
        assertNull(at(cleared, "data.digits"))
        assertEquals("2", at(cleared, "data.value_scale"))
    }

    @Test
    fun `branding actions seed valid placement upsert prune assets and clear the block`() {
        val current = AnalogEdits.Branding()
        val withLogo = written(gauge(), AnalogEditorActions.brandingImage(asset("logo"), current))
        val branding = AnalogEdits.facts(withLogo).branding
        assertEquals(
            AnalogEdits.Branding(
                image = "logo",
                x = AnalogEditorActions.DEFAULT_BRANDING_X,
                y = AnalogEditorActions.DEFAULT_BRANDING_Y,
                width = AnalogEditorActions.DEFAULT_BRANDING_WIDTH,
            ),
            branding,
        )
        assertTrue("logo" in AnalogEdits.imageIds(withLogo))
        assertNull(AnalogEdits.analogProblem(withLogo))

        val moved = written(
            withLogo,
            AnalogEditorActions.branding(
                AnalogEditorActions.brandingForEdit(branding).copy(
                    x = 0.8,
                    y = 0.1,
                    width = 0.3,
                    opacity = 0.5,
                ),
            ),
        )
        assertEquals(
            AnalogEdits.Branding(image = "logo", x = 0.8, y = 0.1, width = 0.3, opacity = 0.5),
            AnalogEdits.facts(moved).branding,
        )
        assertTrue(
            refusedMessage(
                moved,
                AnalogEditorActions.branding(AnalogEdits.facts(moved).branding.copy(width = 0.0)),
            ).contains("style.branding.width"),
        )
        assertTrue(
            refusedMessage(
                moved,
                AnalogEditorActions.branding(AnalogEdits.facts(moved).branding.copy(x = 2.0)),
            ).contains("style.branding.x"),
        )

        val replaced = written(moved, AnalogEditorActions.brandingImage(asset("logo2"), AnalogEdits.facts(moved).branding))
        assertEquals(
            AnalogEdits.Branding(image = "logo2", x = 0.8, y = 0.1, width = 0.3, opacity = 0.5),
            AnalogEdits.facts(replaced).branding,
        )
        assertEquals(setOf("logo2"), AnalogEdits.imageIds(replaced))

        val cleared = written(replaced, AnalogEditorActions.brandingImage(null, AnalogEdits.facts(replaced).branding))
        assertEquals(AnalogEdits.Branding(), AnalogEdits.facts(cleared).branding)
        assertFalse("logo2" in AnalogEdits.imageIds(cleared))
        val style = cleared["style"] as? JsonObject
        assertNull(style?.get("branding"))
        assertNull(AnalogEdits.analogProblem(cleared))
    }

    @Test
    fun `brandingForEdit fills missing required placement fields and freezes into a valid seed`() {
        val partial = AnalogEdits.Branding(image = "logo")
        val normalized = AnalogEditorActions.brandingForEdit(partial)
        assertEquals(
            AnalogEdits.Branding(
                image = "logo",
                x = AnalogEditorActions.DEFAULT_BRANDING_X,
                y = AnalogEditorActions.DEFAULT_BRANDING_Y,
                width = AnalogEditorActions.DEFAULT_BRANDING_WIDTH,
            ),
            normalized,
        )
        // The pure helper never mutates its input.
        assertEquals(AnalogEdits.Branding(image = "logo"), partial)
    }

    // -- zones, markers, telltales ---------------------------------------------

    @Test
    fun `zones action writes every field validates bounds and palette normal is wired`() {
        val zones = AnalogEdits.Zones(
            width = 0.1,
            inset = 0.05,
            opacity = 0.6,
            roundedCaps = true,
            normal = true,
            redline = false,
            redlineWidth = 0.08,
        )
        val withZones = written(gauge(), AnalogEditorActions.zones(zones))
        assertEquals(zones, AnalogEdits.facts(withZones).zones)
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.zones(AnalogEdits.Zones(width = 0.6)))
                .contains("style.zones.width"),
        )
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.zones(AnalogEdits.Zones(inset = 2.0)))
                .contains("style.zones.inset"),
        )
        val withNormal = written(withZones, AnalogEditorActions.palette("normal", "#00ff00"))
        assertEquals("#00ff00", AnalogEdits.facts(withNormal).palette["normal"])
        assertTrue(
            refusedMessage(withNormal, AnalogEditorActions.palette("normal", "green"))
                .contains("style.palette.normal"),
        )
    }

    @Test
    fun `marker list actions add update remove validate sources and inputs`() {
        val doc = gauge(inputsBase)
        assertEquals(setOf("boost", "lambda"), AnalogEdits.facts(doc).inputs)

        val first = AnalogEditorActions.defaultMarker(0.0, 100.0)
        assertEquals(AnalogEdits.Marker(value = 50.0), first)
        assertEquals(0.0, AnalogEditorActions.defaultMarker(-50.0, 50.0).value!!, 0.0)
        assertEquals(
            50.0,
            AnalogEditorActions.defaultMarker(null, null).value!!,
            0.0,
        )

        val added = written(doc, AnalogEditorActions.addMarker(first))
        assertEquals(listOf(first), AnalogEdits.facts(added).markers)

        val inputMarker = AnalogEdits.Marker(
            input = "boost",
            label = "Boost",
            colour = "#ff0000",
            shape = "dot",
            radius = 0.05,
            width = 0.01,
            opacity = 0.9,
        )
        val both = written(added, AnalogEditorActions.addMarker(inputMarker))
        assertEquals(listOf(first, inputMarker), AnalogEdits.facts(both).markers)
        assertTrue(
            refusedMessage(
                added,
                AnalogEditorActions.addMarker(AnalogEdits.Marker(value = 5.0, input = "boost")),
            ).contains("style.markers[1] must have exactly one of value or input"),
        )
        assertTrue(
            refusedMessage(
                added,
                AnalogEditorActions.addMarker(AnalogEdits.Marker(input = "missing")),
            ).contains("style.markers[1].input"),
        )
        assertTrue(
            refusedMessage(
                added,
                AnalogEditorActions.addMarker(AnalogEdits.Marker(input = "  ")),
            ).contains("style.markers[1].input"),
        )
        assertTrue(
            refusedMessage(
                added,
                AnalogEditorActions.addMarker(AnalogEdits.Marker(value = 5.0, shape = "cross")),
            ).contains("style.markers[1].shape"),
        )

        val updated = written(both, AnalogEditorActions.updateMarker(0, AnalogEdits.Marker(value = 75.0)))
        assertEquals(
            listOf(AnalogEdits.Marker(value = 75.0), inputMarker),
            AnalogEdits.facts(updated).markers,
        )
        val removed = written(updated, AnalogEditorActions.removeMarker(0))
        assertEquals(listOf(inputMarker), AnalogEdits.facts(removed).markers)

        // Out-of-range list edits are harmless no-ops.
        val untouched = written(updated, AnalogEditorActions.removeMarker(9))
        assertEquals(updated.toString(), untouched.toString())
        val untouchedUpdate = written(updated, AnalogEditorActions.updateMarker(9, AnalogEdits.Marker(value = 1.0)))
        assertEquals(updated.toString(), untouchedUpdate.toString())
    }

    @Test
    fun `marker source helpers switch between fixed value and named input safely`() {
        val inputs = setOf("boost", "lambda")
        assertEquals("value", AnalogEditorActions.markerSource(AnalogEdits.Marker(value = 1.0)))
        assertEquals("input", AnalogEditorActions.markerSource(AnalogEdits.Marker(input = "boost")))
        assertEquals(
            listOf("boost", "lambda"),
            AnalogEditorActions.markerInputOptions(inputs, null),
        )
        assertEquals(
            listOf("boost", "lambda", "legacy"),
            AnalogEditorActions.markerInputOptions(inputs, "legacy"),
        )
        assertEquals(
            listOf("boost", "lambda"),
            AnalogEditorActions.markerInputOptions(inputs, "boost"),
        )

        val toInput = AnalogEditorActions.markerWithSource(
            marker = AnalogEdits.Marker(value = 10.0),
            source = "input",
            inputs = inputs,
            min = 0.0,
            max = 100.0,
        )
        assertEquals(AnalogEdits.Marker(input = "boost"), toInput)

        val toValue = AnalogEditorActions.markerWithSource(
            marker = AnalogEdits.Marker(input = "boost", label = "Keep label"),
            source = "value",
            inputs = inputs,
            min = 0.0,
            max = 100.0,
        )
        assertEquals(
            AnalogEdits.Marker(value = 50.0, label = "Keep label"),
            toValue,
        )

        val noInputs = AnalogEditorActions.markerWithSource(
            marker = AnalogEdits.Marker(value = 10.0),
            source = "input",
            inputs = emptySet(),
            min = 0.0,
            max = 100.0,
        )
        assertEquals(AnalogEdits.Marker(value = 10.0), noInputs)

        // A stale marker.input with no data.inputs can still be repaired to a fixed value.
        val repaired = AnalogEditorActions.markerWithSource(
            marker = AnalogEdits.Marker(input = "stale", label = "Keep label"),
            source = "value",
            inputs = emptySet(),
            min = 0.0,
            max = 100.0,
        )
        assertEquals(
            AnalogEdits.Marker(value = 50.0, label = "Keep label"),
            repaired,
        )

        assertEquals(
            50.0,
            AnalogEditorActions.markerFixedValue(AnalogEdits.Marker(), 0.0, 100.0),
            0.0,
        )
        assertEquals(
            12.5,
            AnalogEditorActions.markerFixedValue(AnalogEdits.Marker(value = 12.5), 0.0, 100.0),
            0.0,
        )
    }

    @Test
    fun `telltale toggles and styles write validate and preserve other fields`() {
        val doc = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"value_scale":2,"peak_hold":true},"renderer":{"id":"analog-dial"}}""",
        )
        val toggled = written(doc, AnalogEditorActions.telltaleToggles(null, true))
        val behavior = AnalogEdits.facts(toggled).behavior
        assertNull(behavior.peakHold)
        assertEquals(true, behavior.minHold)
        assertEquals(2.0, behavior.valueScale!!, 0.0)

        val bothOff = written(toggled, AnalogEditorActions.telltaleToggles(null, null))
        assertNull(at(bothOff, "data.peak_hold"))
        assertNull(at(bothOff, "data.min_hold"))

        val peak = AnalogEdits.Telltale(
            shape = "triangle",
            colour = "#ff0000",
            size = 0.04,
            radius = 0.05,
            width = 0.01,
            opacity = 0.8,
        )
        val min = AnalogEdits.Telltale(shape = "dot")
        val telltales = AnalogEdits.Telltales(peak = peak, min = min)
        val withTelltales = written(doc, AnalogEditorActions.telltales(telltales))
        assertEquals(telltales, AnalogEdits.facts(withTelltales).telltales)
        assertTrue(
            refusedMessage(
                doc,
                AnalogEditorActions.telltales(
                    AnalogEdits.Telltales(peak = peak.copy(shape = "star")),
                ),
            ).contains("style.telltales.peak.shape"),
        )
        assertTrue(
            refusedMessage(
                doc,
                AnalogEditorActions.telltales(AnalogEdits.Telltales(min = min.copy(opacity = 2.0))),
            ).contains("style.telltales.min.opacity"),
        )

        // Adding an all-default style writes the empty object (enabled with defaults).
        val enabledPeak = written(doc, AnalogEditorActions.telltales(AnalogEdits.Telltales(peak = AnalogEdits.Telltale())))
        assertEquals(AnalogEdits.Telltale(), AnalogEdits.facts(enabledPeak).telltales.peak)
        val removed = written(enabledPeak, AnalogEditorActions.telltales(AnalogEdits.Telltales()))
        assertEquals(AnalogEdits.Telltales(), AnalogEdits.facts(removed).telltales)
    }

    // -- needle, hub, indicator -------------------------------------------------

    @Test
    fun `needle actions write locked fields validate and seed remove tail and image`() {
        val withAsset = written(gauge(), AnalogEditorActions.needleImage(asset("needle-art")))
        assertEquals("needle-art", AnalogEdits.facts(withAsset).needle.image)
        assertEquals("image", AnalogEdits.facts(withAsset).needle.shape)
        assertTrue("needle-art" in AnalogEdits.imageIds(withAsset))

        val tail = AnalogEditorActions.DEFAULT_NEEDLE_TAIL
        assertTrue(tail.length > 0.0)
        assertNull(AnalogEdits.needleProblem(withAsset, AnalogEdits.Needle(tail = tail)))

        val needle = AnalogEdits.Needle(
            shape = "image",
            length = 0.9,
            width = 0.08,
            taper = 0.5,
            image = "needle-art",
            glow = 0.5,
            shadow = true,
            hubRadius = 0.07,
            hubFinish = "metallic",
            tail = AnalogEdits.NeedleTail(length = 0.2, width = 0.05, taper = 0.4),
        )
        val withNeedle = written(withAsset, AnalogEditorActions.needle(needle))
        assertEquals(needle, AnalogEdits.facts(withNeedle).needle)

        val seededTail = written(
            gauge(),
            AnalogEditorActions.needle(AnalogEdits.Needle().copy(tail = tail)),
        )
        assertEquals(tail, AnalogEdits.facts(seededTail).needle.tail)

        for ((bad, path) in listOf(
            AnalogEdits.Needle(shape = "pin") to "style.needle.shape",
            AnalogEdits.Needle(length = 0.0) to "style.needle.length",
            AnalogEdits.Needle(taper = 2.0) to "style.needle.taper",
            AnalogEdits.Needle(glow = 2.0) to "style.needle.glow",
            AnalogEdits.Needle(hubRadius = -0.1) to "style.needle.hub_radius",
            AnalogEdits.Needle(hubFinish = "chrome") to "style.needle.hub_finish",
            AnalogEdits.Needle(tail = AnalogEdits.NeedleTail(length = -1.0)) to "style.needle.tail.length",
            AnalogEdits.Needle(tail = AnalogEdits.NeedleTail(length = 0.2, width = 0.0)) to "style.needle.tail.width",
            AnalogEdits.Needle(tail = AnalogEdits.NeedleTail(length = 0.2, taper = 1.5)) to "style.needle.tail.taper",
        )) {
            assertTrue(path, refusedMessage(gauge(), AnalogEditorActions.needle(bad)).contains(path))
        }

        val clearedImage = written(withNeedle, AnalogEditorActions.needleImage(null))
        assertNull(AnalogEdits.facts(clearedImage).needle.image)
        assertNull(AnalogEdits.facts(clearedImage).needle.shape)
        assertEquals(0.5, AnalogEdits.facts(clearedImage).needle.glow!!, 0.0)
        assertFalse("needle-art" in AnalogEdits.imageIds(clearedImage))

        val clearedTail = written(
            seededTail,
            AnalogEditorActions.needle(AnalogEdits.facts(seededTail).needle.copy(tail = null)),
        )
        assertNull(AnalogEdits.facts(clearedTail).needle.tail)
    }

    @Test
    fun `indicator action writes every config group and validates all rules`() {
        val indicator = AnalogEdits.Indicator(
            type = "segments",
            arcFill = AnalogEdits.ArcFill(width = 0.1, inset = 0.02, caps = "round", colour = "#ffffff"),
            orbit = AnalogEdits.Orbit(radius = 0.8, shape = "triangle", size = 0.04, colour = "#00ff00"),
            segments = AnalogEdits.Segments(
                count = 24,
                gap = 0.2,
                startDeg = 90.0,
                symmetric = true,
                width = 0.05,
                radius = 0.9,
                litColour = "#ff0000",
                unlitColour = "#222222",
            ),
        )
        val withIndicator = written(gauge(), AnalogEditorActions.indicator(indicator))
        assertEquals(indicator, AnalogEdits.facts(withIndicator).indicator)

        for ((bad, path) in listOf(
            AnalogEdits.Indicator(type = "clock") to "style.indicator.type",
            AnalogEdits.Indicator(arcFill = AnalogEdits.ArcFill(width = 0.6)) to "style.indicator.arc_fill.width",
            AnalogEdits.Indicator(arcFill = AnalogEdits.ArcFill(inset = 1.5)) to "style.indicator.arc_fill.inset",
            AnalogEdits.Indicator(arcFill = AnalogEdits.ArcFill(caps = "square")) to "style.indicator.arc_fill.caps",
            AnalogEdits.Indicator(orbit = AnalogEdits.Orbit(radius = 1.6)) to "style.indicator.orbit.radius",
            AnalogEdits.Indicator(orbit = AnalogEdits.Orbit(shape = "square")) to "style.indicator.orbit.shape",
            AnalogEdits.Indicator(orbit = AnalogEdits.Orbit(size = 0.6)) to "style.indicator.orbit.size",
            AnalogEdits.Indicator(orbit = AnalogEdits.Orbit(colour = "green")) to "style.indicator.orbit.colour",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(count = 0)) to "style.indicator.segments.count",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(count = 361)) to "style.indicator.segments.count",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(gap = 1.5)) to "style.indicator.segments.gap",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(startDeg = 400.0)) to "style.indicator.segments.start_deg",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(width = 0.6)) to "style.indicator.segments.width",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(radius = 1.6)) to "style.indicator.segments.radius",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(litColour = "red")) to "style.indicator.segments.lit_colour",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(unlitColour = "blue")) to "style.indicator.segments.unlit_colour",
        )) {
            assertTrue(path, refusedMessage(gauge(), AnalogEditorActions.indicator(bad)).contains(path))
        }

        val partial = AnalogEdits.Indicator(type = "arc_fill", arcFill = AnalogEdits.ArcFill(width = 0.12))
        val withPartial = written(gauge(), AnalogEditorActions.indicator(partial))
        assertEquals(partial, AnalogEdits.facts(withPartial).indicator)
        val cleared = written(withPartial, AnalogEditorActions.indicator(AnalogEdits.Indicator()))
        assertEquals(AnalogEdits.Indicator(), AnalogEdits.facts(cleared).indicator)
        assertNull(at(cleared, "style.indicator.type"))
    }

    // -- reset ownership --------------------------------------------------------

    @Test
    fun `each new section reset clears only its owned keys and preserves binding and thresholds`() {
        val doc = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": {
                "channel": "RPM", "range": { "min": 0, "max": 100 }, "units": "rpm", "warn": 80,
                "multiplier": 10, "digits": 2, "peak_hold": true, "min_hold": true,
                "value_scale": 2, "value_offset": 1,
                "inputs": { "boost": { "channel": "MAP" } }
              },
              "renderer": { "id": "analog-dial" },
              "style": {
                "dial": { "shape": "round" },
                "face": { "material": "brushed" },
                "labels": { "every": 2, "size": 0.1, "radius": 0.7 },
                "title": { "text": "Boost", "radius": 0.8 },
                "readout": { "plate": true, "radius": 0.5 },
                "branding": { "image": "logo", "x": 0.1, "y": 0.2, "width": 0.3 },
                "zones": { "width": 0.1, "normal": true },
                "markers": [ { "value": 50, "label": "Mid" } ],
                "telltales": { "peak": { "shape": "triangle" } },
                "needle": { "shape": "sword", "glow": 0.4 },
                "indicator": { "type": "segments" },
                "ticks": { "major": 10 },
                "palette": {
                  "warn": "#ff0000", "crit": "#ff00ff",
                  "label": "#111111", "value": "#222222", "plate": "#123123",
                  "trim": "#321321",
                  "normal": "#00ff00",
                  "needle": "#333333", "hub": "#444444", "glow": "#555555",
                  "face": "#666666"
                }
              },
              "assets": { "images": [ { "id": "logo", "kind": "svg", "data": "PHN2Zy8+" } ] }
            }
            """.trimIndent(),
        )

        val labelsReset = written(doc, AnalogEditorActions.resetLabelsAndText())
        val labelsFacts = AnalogEdits.facts(labelsReset)
        assertEquals(AnalogEdits.Labels(radius = 0.7), labelsFacts.labels)
        assertEquals(AnalogEdits.Title(radius = 0.8), labelsFacts.title)
        assertEquals(AnalogEdits.Readout(radius = 0.5), labelsFacts.readout)
        assertEquals(AnalogEdits.Branding(), labelsFacts.branding)
        assertFalse("logo" in AnalogEdits.imageIds(labelsReset))
        assertNull(labelsFacts.palette["label"])
        assertNull(labelsFacts.palette["value"])
        assertNull(labelsFacts.palette["plate"])
        assertEquals("#321321", labelsFacts.palette["trim"])
        assertEquals("#00ff00", labelsFacts.palette["normal"])
        assertEquals("#333333", labelsFacts.palette["needle"])
        assertEquals("#ff0000", labelsFacts.palette["warn"])
        assertNull(labelsFacts.behavior.multiplier)
        assertNull(at(labelsReset, "data.digits"))
        assertEquals("2", at(labelsReset, "data.value_scale"))
        assertEquals("rpm", at(labelsReset, "data.units"))
        assertEquals(AnalogEdits.Zones(width = 0.1, normal = true), labelsFacts.zones)
        assertEquals("sword", labelsFacts.needle.shape)
        assertEquals(true, labelsFacts.behavior.peakHold)

        val zonesReset = written(doc, AnalogEditorActions.resetZonesAndMarkers())
        val zonesFacts = AnalogEdits.facts(zonesReset)
        assertEquals(AnalogEdits.Zones(), zonesFacts.zones)
        assertTrue(zonesFacts.markers.isEmpty())
        assertEquals(AnalogEdits.Telltales(), zonesFacts.telltales)
        assertNull(zonesFacts.palette["normal"])
        assertNull(zonesFacts.behavior.peakHold)
        assertNull(zonesFacts.behavior.minHold)
        assertEquals(10.0, zonesFacts.behavior.multiplier!!, 0.0)
        assertEquals("2", at(zonesReset, "data.digits"))
        assertEquals("rpm", at(zonesReset, "data.units"))
        assertEquals("sword", zonesFacts.needle.shape)
        assertEquals("Boost", zonesFacts.title.text)
        assertEquals("#111111", zonesFacts.palette["label"])
        assertEquals(AnalogEdits.Zones(), zonesFacts.zones)

        val needleReset = written(doc, AnalogEditorActions.resetNeedleAndIndicator())
        val needleFacts = AnalogEdits.facts(needleReset)
        assertEquals(AnalogEdits.Needle(), needleFacts.needle)
        assertEquals(AnalogEdits.Indicator(), needleFacts.indicator)
        assertNull(needleFacts.palette["needle"])
        assertNull(needleFacts.palette["hub"])
        assertNull(needleFacts.palette["glow"])
        assertEquals("#00ff00", needleFacts.palette["normal"])
        assertEquals("#111111", needleFacts.palette["label"])
        assertEquals(AnalogEdits.Zones(width = 0.1, normal = true), needleFacts.zones)
        assertEquals("Boost", needleFacts.title.text)
        assertEquals("rpm", at(needleReset, "data.units"))
        assertEquals("2", at(needleReset, "data.value_scale"))
        assertEquals(10.0, needleFacts.behavior.multiplier!!, 0.0)
        assertEquals(true, needleFacts.behavior.peakHold)
        assertTrue("logo" in AnalogEdits.imageIds(needleReset))

        // Scale & ticks owns palette.trim and clears only its own tokens.
        val scaleReset = written(doc, AnalogEditorActions.resetScaleAndTicks())
        val scaleFacts = AnalogEdits.facts(scaleReset)
        assertNull(scaleFacts.palette["trim"])
        assertEquals("#111111", scaleFacts.palette["label"])
        assertEquals("#123123", scaleFacts.palette["plate"])
    }
}
