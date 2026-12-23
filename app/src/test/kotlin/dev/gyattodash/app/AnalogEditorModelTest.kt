package dev.gyattodash.app

import dev.gyattodash.decoder.AnalogEdits
import dev.gyattodash.decoder.GaugeLibrary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM pins for the analog editor's control -> #197 helper/validator
 * mapping, validation wiring, reset ownership and scale-list ergonomics
 * (ticket #201).
 */
class AnalogEditorModelTest {

    private val base =
        """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"warn":80,"units":"rpm"},"renderer":{"id":"analog-dial"}}"""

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

    // -- draft parsing ---------------------------------------------------------

    @Test
    fun `optional draft parsing accepts comma and dot and treats blank as remove`() {
        assertEquals(AnalogDraftParse.Ok(12.5), parseOptionalNumberDraft("12,5"))
        assertEquals(AnalogDraftParse.Ok(-3.0), parseOptionalNumberDraft(" -3 "))
        assertEquals(AnalogDraftParse.Ok(null), parseOptionalNumberDraft("  "))
        assertEquals(AnalogDraftParse.Invalid, parseOptionalNumberDraft("abc"))
        assertEquals(AnalogDraftParse.Invalid, parseOptionalNumberDraft("NaN"))
        assertEquals(AnalogDraftParse.Ok(12), parseOptionalIntDraft("12"))
        assertEquals(AnalogDraftParse.Ok(null), parseOptionalIntDraft(""))
        assertEquals(AnalogDraftParse.Invalid, parseOptionalIntDraft("1.5"))
    }

    // -- geometry --------------------------------------------------------------

    @Test
    fun `geometry requests write dial fields and radius tokens and validate through AnalogEdits`() {
        val dial = AnalogEdits.Dial(
            shape = "partial",
            faceDeg = 240.0,
            startDeg = 90.0,
            sweepDeg = 180.0,
            counterClockwise = true,
            centerX = 0.1,
            centerY = -0.2,
            margin = 0.05,
        )
        val withDial = written(gauge(), AnalogEditorActions.dial(dial))
        assertEquals(dial, AnalogEdits.facts(withDial).dial)
        assertTrue(refusedMessage(gauge(), AnalogEditorActions.dial(AnalogEdits.Dial(faceDeg = 10.0)))
            .contains("style.dial.face_deg"))

        val radiusGauge = written(
            withDial,
            AnalogEditorActions.face(AnalogEdits.Face(material = "brushed", radius = 0.4)),
        )
        val withLabelsRadius = written(
            radiusGauge,
            AnalogEditorActions.labels(AnalogEdits.Labels(size = 0.1, radius = 0.7)),
        )
        val withTitleRadius = written(
            withLabelsRadius,
            AnalogEditorActions.title(AnalogEdits.Title(size = 0.12, radius = 0.8)),
        )
        val withReadoutRadius = written(
            withTitleRadius,
            AnalogEditorActions.readout(AnalogEdits.Readout(plate = true, radius = 0.5)),
        )
        assertEquals("0.4", at(withReadoutRadius, "style.face.radius"))
        assertEquals("0.7", at(withReadoutRadius, "style.labels.radius"))
        assertEquals("0.8", at(withReadoutRadius, "style.title.radius"))
        assertEquals("0.5", at(withReadoutRadius, "style.readout.radius"))
        assertTrue(
            refusedMessage(withReadoutRadius, AnalogEditorActions.face(AnalogEdits.Face(radius = 0.9)))
                .contains("style.face.radius"),
        )
    }

    @Test
    fun `geometry reset clears dial and owned radii while preserving other sections and data`() {
        val doc = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 }, "warn": 80, "units": "rpm" },
              "renderer": { "id": "analog-dial" },
              "style": {
                "dial": { "shape": "partial", "start_deg": 90 },
                "face": { "material": "brushed", "radius": 0.4 },
                "labels": { "size": 0.1, "radius": 0.7 },
                "title": { "radius": 0.8 },
                "readout": { "radius": 0.5 },
                "ticks": { "major": 10, "radius": 0.9 },
                "track": { "radius": 0.95 },
                "palette": { "needle": "#ff0000", "face": "#111111" }
              }
            }
            """.trimIndent(),
        )
        val next = written(doc, AnalogEditorActions.resetGeometry())
        assertNull(at(next, "style.dial.shape"))
        assertNull(at(next, "style.face.radius"))
        assertNull(at(next, "style.labels.radius"))
        assertNull(at(next, "style.title.radius"))
        assertNull(at(next, "style.readout.radius"))
        assertEquals("brushed", at(next, "style.face.material"))
        assertEquals("0.1", at(next, "style.labels.size"))
        assertEquals("10", at(next, "style.ticks.major"))
        assertEquals("0.9", at(next, "style.ticks.radius"))
        assertEquals("0.95", at(next, "style.track.radius"))
        assertEquals("#111111", at(next, "style.palette.face"))
        assertEquals("80", at(next, "data.warn"))
        assertEquals("rpm", at(next, "data.units"))
        assertEquals(AnalogEditorActions.resetGeometry().edit(doc), AnalogEditorActions.resetGeometry().edit(doc))
    }

    // -- face / bezel / palette / effects / stale ------------------------------

    @Test
    fun `face controls write locked fields and validate enums bounds asset ids and rings`() {
        val asset = JsonObject(
            mapOf(
                "id" to JsonPrimitive("face-art"),
                "kind" to JsonPrimitive("svg"),
                "data" to JsonPrimitive("PHN2Zy8+"),
            ),
        )
        val ring = AnalogEdits.InsetRing(0.1, 0.02, colour = "#ffffff", opacity = 0.5)
        val face = AnalogEdits.Face(
            material = "image",
            radius = 0.4,
            inset = 0.1,
            image = "face-art",
            imageFit = "cover",
            imageAlign = "top_left",
            insetRings = listOf(ring),
        )
        val withAsset = written(gauge(), AnalogEditorActions.faceImage(asset))
        assertEquals("face-art", at(withAsset, "style.face.image"))
        assertTrue(AnalogEdits.imageIds(withAsset).contains("face-art"))

        val withFace = written(withAsset, AnalogEditorActions.face(face))
        assertEquals(face, AnalogEdits.facts(withFace).face)
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.face(AnalogEdits.Face(material = "glass")))
                .contains("style.face.material"),
        )
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.face(AnalogEdits.Face(image = "missing")))
                .contains("style.face.image"),
        )
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.face(AnalogEdits.Face(insetRings = listOf(ring.copy(width = 0.6)))))
                .contains("style.face.inset_rings[0].width"),
        )

        val added = written(gauge(), AnalogEditorActions.addInsetRing(ring))
        assertEquals(listOf(ring), AnalogEdits.facts(added).face.insetRings)
        val updated = written(
            added,
            AnalogEditorActions.updateInsetRing(0, ring.copy(inset = 0.2, width = 0.03)),
        )
        assertEquals(0.2, AnalogEdits.facts(updated).face.insetRings.single().inset, 0.0)
        val removed = written(updated, AnalogEditorActions.removeInsetRing(0))
        assertTrue(AnalogEdits.facts(removed).face.insetRings.isEmpty())
        assertTrue(
            refusedMessage(added, AnalogEditorActions.addInsetRing(ring.copy(inset = 2.0)))
                .contains("style.face.inset_rings[1].inset"),
        )
        val removedImage = written(withAsset, AnalogEditorActions.faceImage(null))
        assertNull(AnalogEdits.facts(removedImage).face.image)
        assertFalse(AnalogEdits.imageIds(removedImage).contains("face-art"))
    }

    @Test
    fun `bezel palette effects and stale controls validate and preserve siblings`() {
        val bezel = AnalogEdits.Bezel(
            style = "double",
            profile = "beveled",
            finish = "brushed",
            width = 0.08,
            highlight = true,
            innerRing = AnalogEdits.InnerRing(width = 0.02, colour = "#ffffff", inset = 0.04),
        )
        val withBezel = written(gauge(), AnalogEditorActions.bezel(bezel))
        assertEquals(bezel, AnalogEdits.facts(withBezel).bezel)
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.bezel(AnalogEdits.Bezel(style = "gloss")))
                .contains("style.bezel.style"),
        )
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.bezel(AnalogEdits.Bezel(innerRing = AnalogEdits.InnerRing(width = 0.6))))
                .contains("style.bezel.inner_ring.width"),
        )

        var palette = gauge()
        val ownedTokens = AnalogEditorActions.FACE_BEZEL_PALETTE_TOKENS +
            AnalogEditorActions.SCALE_TICKS_PALETTE_TOKENS +
            AnalogEditorActions.LABELS_TEXT_PALETTE_TOKENS
        for (token in ownedTokens) {
            palette = written(palette, AnalogEditorActions.palette(token, "#123456"))
        }
        for (token in ownedTokens) {
            assertEquals(token, "#123456", AnalogEdits.facts(palette).palette[token])
        }
        assertTrue(refusedMessage(gauge(), AnalogEditorActions.palette("face", "nope")).contains("style.palette.face"))
        assertTrue(refusedMessage(gauge(), AnalogEditorActions.palette("mystery", "#ffffff")).contains("not a palette token"))

        val effects = AnalogEdits.Effects(
            outerShadow = 0.4,
            reflection = true,
            vignette = false,
            textShadow = true,
            textOutline = true,
            innerShadow = 0.2,
        )
        val withEffects = written(gauge(), AnalogEditorActions.effects(effects))
        assertEquals(effects, AnalogEdits.facts(withEffects).effects)
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.effects(AnalogEdits.Effects(innerShadow = 1.5)))
                .contains("style.effects.inner_shadow"),
        )

        val stale = AnalogEdits.Stale(opacity = 0.5, showLabel = false, label = "OFFLINE", colour = "#ffffff")
        val withStale = written(gauge(), AnalogEditorActions.stale(stale))
        assertEquals(stale, AnalogEdits.facts(withStale).stale)
        // Blank stale label clears the override (falls back to STALE).
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.stale(AnalogEdits.Stale(opacity = 0.1)))
                .contains("style.stale.opacity"),
        )
        val blankStale = written(gauge(), AnalogEditorActions.stale(AnalogEdits.Stale(label = "  ")))
        assertNull(AnalogEdits.facts(blankStale).stale.label)
    }

    @Test
    fun `face and bezel reset clears its own blocks and palette tokens only`() {
        val doc = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 }, "warn": 80, "units": "rpm" },
              "renderer": { "id": "analog-dial" },
              "assets": { "images": [ { "id": "face-art", "kind": "svg", "data": "PHN2Zy8+" } ] },
              "style": {
                "dial": { "shape": "round" },
                "face": { "material": "brushed", "radius": 0.4, "image": "face-art" },
                "bezel": { "style": "metallic" },
                "effects": { "vignette": true },
                "stale": { "opacity": 0.5 },
                "ticks": { "major": 10 },
                "palette": {
                  "face": "#111111", "face_accent": "#222222", "trim": "#333333",
                  "plate": "#444444", "bezel": "#555555", "bezel_accent": "#666666",
                  "warn": "#ff0000", "needle": "#ffffff", "label": "#cccccc", "normal": "#00ff00"
                }
              }
            }
            """.trimIndent(),
        )
        val reset = written(doc, AnalogEditorActions.resetFaceAndBezel())
        val facts = AnalogEdits.facts(reset)
        assertEquals(AnalogEdits.Face(radius = 0.4), facts.face)
        assertEquals(AnalogEdits.Bezel(), facts.bezel)
        assertEquals(AnalogEdits.Effects(), facts.effects)
        assertEquals(AnalogEdits.Stale(), facts.stale)
        assertEquals("round", facts.dial.shape)
        assertEquals(10, facts.ticks.major)
        for (token in AnalogEditorActions.FACE_BEZEL_PALETTE_TOKENS) {
            assertNull("$token should be cleared", facts.palette[token])
        }
        // trim belongs to Scale & ticks and plate to Labels & text: preserved by this reset.
        assertEquals("#333333", facts.palette["trim"])
        assertEquals("#444444", facts.palette["plate"])
        assertEquals("#ff0000", facts.palette["warn"])
        assertEquals("#ffffff", facts.palette["needle"])
        assertEquals("#cccccc", facts.palette["label"])
        assertEquals("#00ff00", facts.palette["normal"])
        assertFalse("face-art" in AnalogEdits.imageIds(reset))
        assertEquals("80", at(reset, "data.warn"))
        assertEquals("rpm", at(reset, "data.units"))
    }

    // -- scale / ticks / track / range -----------------------------------------

    @Test
    fun `scale type switching keeps valid custom breakpoints and clears them otherwise`() {
        val seeded = AnalogEditorActions.scaleForType(
            AnalogEdits.Scale(),
            "custom",
            rangeMin = 10.0,
            rangeMax = 90.0,
        )
        assertEquals("custom", seeded.type)
        assertEquals(
            listOf(
                AnalogEdits.ScaleBreakpoint(10.0, 0.0),
                AnalogEdits.ScaleBreakpoint(90.0, 1.0),
            ),
            seeded.breakpoints,
        )
        val fallback = AnalogEditorActions.defaultCustomScale(null, null)
        assertEquals(listOf(AnalogEdits.ScaleBreakpoint(0.0, 0.0), AnalogEdits.ScaleBreakpoint(100.0, 1.0)), fallback.breakpoints)
        val defaulted = AnalogEditorActions.scaleForType(seeded, null, 10.0, 90.0)
        assertEquals(AnalogEdits.Scale(), defaulted)
        val linear = AnalogEditorActions.scaleForType(seeded, "linear", 10.0, 90.0)
        assertEquals(AnalogEdits.Scale(type = "linear"), linear)
        val kept = AnalogEditorActions.scaleForType(seeded, "custom", 10.0, 90.0)
        assertEquals(seeded, kept)

        val grown = AnalogEditorActions.insertBreakpoint(seeded.breakpoints)!!
        assertEquals(3, grown.size)
        assertEquals(50.0, grown[1].value, 0.0)
        assertEquals(0.5, grown[1].pct, 0.0)
        assertEquals(0.0, grown.first().pct, 0.0)
        assertEquals(1.0, grown.last().pct, 0.0)
        val full = List(AnalogEdits.MAX_BREAKPOINTS) { index ->
            AnalogEdits.ScaleBreakpoint(index.toDouble(), index.toDouble() / (AnalogEdits.MAX_BREAKPOINTS - 1))
        }
        assertNull(AnalogEditorActions.insertBreakpoint(full))
        assertNull(AnalogEditorActions.insertBreakpoint(listOf(AnalogEdits.ScaleBreakpoint(0.0, 0.0))))
    }

    @Test
    fun `scale and breakpoint requests wire validation and round-trip`() {
        val pointA = AnalogEdits.ScaleBreakpoint(0.0, 0.0)
        val pointB = AnalogEdits.ScaleBreakpoint(100.0, 1.0)
        val custom = AnalogEdits.Scale("custom", listOf(pointA, pointB))
        val doc = written(gauge(), AnalogEditorActions.scale(custom))
        assertEquals(custom, AnalogEdits.facts(doc).scale)

        val log = AnalogEditorActions.scale(AnalogEdits.Scale(type = "log"))
        val nonPositive = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"}}""",
        )
        assertTrue(refusedMessage(nonPositive, log).contains("requires a positive data.range"))
        val positive = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":1,"max":100}},"renderer":{"id":"analog-dial"}}""",
        )
        assertEquals("log", AnalogEdits.facts(written(positive, log)).scale.type)
        assertTrue(
            refusedMessage(doc, AnalogEditorActions.scale(AnalogEdits.Scale("linear", listOf(pointA, pointB))))
                .contains("only used by a custom scale"),
        )
        assertTrue(
            refusedMessage(
                gauge(),
                AnalogEditorActions.scale(
                    AnalogEdits.Scale("custom", listOf(pointA, AnalogEdits.ScaleBreakpoint(50.0, 0.5), AnalogEdits.ScaleBreakpoint(100.0, 0.8))),
                ),
            ).contains("span the scale end"),
        )

        val updated = written(
            doc,
            AnalogEditorActions.updateBreakpoint(1, AnalogEdits.ScaleBreakpoint(200.0, 1.0)),
        )
        assertEquals(200.0, AnalogEdits.facts(updated).scale.breakpoints.last().value, 0.0)
        assertTrue(
            refusedMessage(doc, AnalogEditorActions.updateBreakpoint(1, AnalogEdits.ScaleBreakpoint(100.0, 0.5)))
                .contains("span the scale end"),
        )
        val withThird = written(
            doc,
            AnalogEditorActions.scale(custom.copy(breakpoints = AnalogEditorActions.insertBreakpoint(custom.breakpoints)!!)),
        )
        assertEquals(3, AnalogEdits.facts(withThird).scale.breakpoints.size)
        val removedMiddle = written(withThird, AnalogEditorActions.removeBreakpoint(1))
        assertEquals(2, AnalogEdits.facts(removedMiddle).scale.breakpoints.size)
        assertTrue(
            refusedMessage(withThird, AnalogEditorActions.removeBreakpoint(0))
                .contains("span the scale start"),
        )
        assertTrue(
            refusedMessage(doc, AnalogEditorActions.addBreakpoint(AnalogEdits.ScaleBreakpoint(150.0, 1.0)))
                .contains("data.scale.breakpoints[2].pct"),
        )
    }

    @Test
    fun `breakpoint field edits carry local candidate validation and revert refused drafts`() {
        val custom = AnalogEdits.Scale(
            type = "custom",
            breakpoints = listOf(
                AnalogEdits.ScaleBreakpoint(0.0, 0.0),
                AnalogEdits.ScaleBreakpoint(100.0, 1.0),
            ),
        )
        val nonMonotonic = AnalogEditorActions.updateBreakpoint(
            1,
            AnalogEdits.ScaleBreakpoint(-1.0, 1.0),
            custom,
        )
        assertEquals(
            "data.scale.breakpoints[1].value must be strictly greater than the previous breakpoint.",
            nonMonotonic.localProblem,
        )
        val spanEnd = AnalogEditorActions.updateBreakpoint(
            1,
            AnalogEdits.ScaleBreakpoint(100.0, 0.5),
            custom,
        )
        assertEquals(
            "data.scale.breakpoints[1].pct must be 1 to span the scale end.",
            spanEnd.localProblem,
        )
        val pctOutOfRange = AnalogEditorActions.updateBreakpoint(
            1,
            AnalogEdits.ScaleBreakpoint(100.0, 1.5),
            custom,
        )
        assertEquals(
            "data.scale.breakpoints[1].pct must be within 0..1.",
            pctOutOfRange.localProblem,
        )
        val nonFinite = AnalogEditorActions.updateBreakpoint(
            1,
            AnalogEdits.ScaleBreakpoint(Double.NaN, 1.0),
            custom,
        )
        assertEquals(
            "data.scale.breakpoints[1].value must be a finite number.",
            nonFinite.localProblem,
        )
        assertNull(
            "a negative first breakpoint value is valid",
            AnalogEditorActions.updateBreakpoint(
                0,
                AnalogEdits.ScaleBreakpoint(-5.0, 0.0),
                custom,
            ).localProblem,
        )

        var error: String? = null
        var draft = "-1"
        var edited = false
        settleAnalogRequest(
            request = nonMonotonic,
            externalText = "100",
            onInvalid = { error = it },
            onDraft = { draft = it },
            onEdit = { edited = true },
        )
        assertEquals(nonMonotonic.localProblem, error)
        assertEquals("the refused draft reverts to the canonical external value", "100", draft)
        assertFalse("a locally refused breakpoint edit must not reach the store", edited)

        // Required-field blank/invalid drafts use the same revert contract.
        assertEquals("100", revertedInvalidNumberText("", "100", required = true))
        assertEquals("100", revertedInvalidNumberText("abc", "100", required = true))
        assertNull(revertedInvalidNumberText("100", "100", required = true))
    }

    @Test
    fun `negative marker and breakpoint values are accepted through sign-toggle drafts`() {
        val toggled = EditTransform.toggleSign("25,5")
        assertEquals("-25,5", toggled)
        val parsed = parseOptionalNumberDraft(toggled)
        assertTrue(parsed is AnalogDraftParse.Ok)
        val value = (parsed as AnalogDraftParse.Ok).value!!
        assertEquals(-25.5, value, 0.0)

        val markerDoc = written(
            gauge(),
            AnalogEditorActions.addMarker(AnalogEdits.Marker(value = value)),
        )
        assertEquals(-25.5, AnalogEdits.facts(markerDoc).markers.single().value!!, 0.0)

        val custom = AnalogEdits.Scale(
            type = "custom",
            breakpoints = listOf(
                AnalogEdits.ScaleBreakpoint(-100.0, 0.0),
                AnalogEdits.ScaleBreakpoint(100.0, 1.0),
            ),
        )
        val customDoc = written(gauge(), AnalogEditorActions.scale(custom))
        val updatedDoc = written(
            customDoc,
            AnalogEditorActions.updateBreakpoint(
                0,
                AnalogEdits.ScaleBreakpoint(value, 0.0),
                custom,
            ),
        )
        assertEquals(-25.5, AnalogEdits.facts(updatedDoc).scale.breakpoints.first().value, 0.0)
    }

    @Test
    fun `start angle 360 is refused with the exclusive bound message`() {
        val request = AnalogEditorActions.dial(AnalogEdits.Dial(startDeg = 360.0))
        assertEquals(
            "style.dial.start_deg must be within 0..<360.",
            request.localProblem,
        )
        assertNull(AnalogEditorActions.dial(AnalogEdits.Dial(startDeg = 359.9)).localProblem)
    }

    @Test
    fun `range track and ticks requests write every locked field and validate bounds`() {
        val range = AnalogEdits.RangeStyle(
            readout = "clamp",
            indicator = "label",
            overColour = "#ff0000",
            underColour = "#00ff00",
        )
        assertEquals(range, AnalogEdits.facts(written(gauge(), AnalogEditorActions.rangeStyle(range))).range)
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.rangeStyle(AnalogEdits.RangeStyle(readout = "pegged")))
                .contains("style.range.readout"),
        )
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.rangeStyle(AnalogEdits.RangeStyle(overColour = "red")))
                .contains("style.range.over_colour"),
        )

        val track = AnalogEdits.Track(
            visible = true,
            width = 0.08,
            colour = "#112233",
            opacity = 0.6,
            radius = 0.93,
            caps = "round",
        )
        assertEquals(track, AnalogEdits.facts(written(gauge(), AnalogEditorActions.track(track))).track)
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.track(AnalogEdits.Track(width = 0.6)))
                .contains("style.track.width"),
        )
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.track(AnalogEdits.Track(caps = "square")))
                .contains("style.track.caps"),
        )

        val ticks = AnalogEdits.Ticks(
            major = 11,
            minorPerMajor = 5,
            length = 0.1,
            width = 0.02,
            placement = "inside",
            skipSmall = true,
            majorStep = 10.0,
            midStep = 5.0,
            minorStep = 1.0,
            midPerMajor = 2,
            midLength = 0.07,
            midWidth = 0.015,
            midColour = "#abcdef",
            minorLength = 0.04,
            minorWidth = 0.01,
            minorColour = "#123456",
            colour = "#ffffff",
            shape = "wedge",
            radius = 0.92,
            zoneColours = true,
        )
        assertEquals(ticks, AnalogEdits.facts(written(gauge(), AnalogEditorActions.ticks(ticks))).ticks)
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.ticks(AnalogEdits.Ticks(shape = "star")))
                .contains("style.ticks.shape"),
        )
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.ticks(AnalogEdits.Ticks(majorStep = 0.0)))
                .contains("style.ticks.major_step"),
        )
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.ticks(AnalogEdits.Ticks(major = -1)))
                .contains("style.ticks.major"),
        )
        assertTrue(
            refusedMessage(gauge(), AnalogEditorActions.ticks(AnalogEdits.Ticks(colour = "white")))
                .contains("style.ticks.colour"),
        )
    }

    @Test
    fun `scale and ticks reset clears scale ticks track and range but keeps behavior and thresholds`() {
        val doc = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": {
                "channel": "RPM", "units": "rpm", "range": { "min": 0, "max": 100 },
                "warn": 80, "digits": 1, "value_scale": 2, "value_offset": 1,
                "multiplier": 10, "peak_hold": true, "min_hold": true,
                "scale": { "type": "log" }
              },
              "renderer": { "id": "analog-dial" },
              "style": {
                "dial": { "shape": "round" },
                "ticks": { "major": 10 }, "track": { "visible": true },
                "range": { "readout": "clamp" }, "palette": { "needle": "#ff0000", "trim": "#123456" }
              }
            }
            """.trimIndent(),
        )
        val next = written(doc, AnalogEditorActions.resetScaleAndTicks())
        val facts = AnalogEdits.facts(next)
        assertEquals(AnalogEdits.Scale(), facts.scale)
        assertEquals(AnalogEdits.Ticks(), facts.ticks)
        assertEquals(AnalogEdits.Track(), facts.track)
        assertEquals(AnalogEdits.RangeStyle(), facts.range)
        assertEquals("round", facts.dial.shape)
        assertEquals("#ff0000", facts.palette["needle"])
        assertNull(facts.palette["trim"])
        assertEquals(2.0, facts.behavior.valueScale!!, 0.0)
        assertEquals(10.0, facts.behavior.multiplier!!, 0.0)
        assertEquals(true, facts.behavior.peakHold)
        assertEquals("rpm", at(next, "data.units"))
        assertEquals("80", at(next, "data.warn"))
        assertEquals("1", at(next, "data.digits"))
    }

    // -- behavior controls -----------------------------------------------------

    @Test
    fun `value transform requests write only scale and offset and validate non-zero finite scale`() {
        val doc = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"units":"rpm","multiplier":10,"peak_hold":true,"min_hold":true,"digits":2},"renderer":{"id":"analog-dial"}}""",
        )
        val transformed = written(doc, AnalogEditorActions.valueTransform(2.5, -10.0))
        val behavior = AnalogEdits.facts(transformed).behavior
        assertEquals(2.5, behavior.valueScale!!, 0.0)
        assertEquals(-10.0, behavior.valueOffset!!, 0.0)
        assertEquals(10.0, behavior.multiplier!!, 0.0)
        assertEquals(true, behavior.peakHold)
        assertEquals(true, behavior.minHold)
        assertEquals("2", at(transformed, "data.digits"))

        // Desktop accepts value_scale 0 (finite constant transform).
        val zeroScale = written(doc, AnalogEditorActions.valueTransform(0.0, null))
        assertEquals(0.0, AnalogEdits.facts(zeroScale).behavior.valueScale!!, 0.0)
        assertTrue(
            refusedMessage(doc, AnalogEditorActions.valueTransform(Double.NaN, null))
                .contains("data.value_scale"),
        )
        assertTrue(
            refusedMessage(doc, AnalogEditorActions.valueTransform(1.0, Double.POSITIVE_INFINITY))
                .contains("data.value_offset"),
        )
        val cleared = written(transformed, AnalogEditorActions.valueTransform(null, null))
        assertNull(at(cleared, "data.value_scale"))
        assertNull(at(cleared, "data.value_offset"))
        assertEquals(10.0, AnalogEdits.facts(cleared).behavior.multiplier!!, 0.0)

        val reset = written(transformed, AnalogEditorActions.resetValueTransform())
        assertNull(at(reset, "data.value_scale"))
        assertNull(at(reset, "data.value_offset"))
        assertEquals(10.0, AnalogEdits.facts(reset).behavior.multiplier!!, 0.0)
        assertEquals(true, AnalogEdits.facts(reset).behavior.peakHold)
    }

    @Test
    fun `motion refresh and startup sweep requests preserve preset and sibling motion keys`() {
        val doc = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 } },
              "renderer": { "id": "analog-dial" },
              "motion": {
                "preset": "analog",
                "jitter": 2.0,
                "elements": { "zone": { "jitter": 1.0, "fade_ms": 250 } }
              }
            }
            """.trimIndent(),
        )
        val motion = AnalogEdits.Motion(
            model = "spring",
            tauMs = 45.0,
            stiffness = 300.0,
            dampingRatio = 0.9,
            riseScale = 0.8,
            fallScale = 0.7,
            maxSlew = 3.0,
            deadband = 0.02,
            refreshHz = 30.0,
            startupSweep = AnalogEdits.StartupSweep(durationMs = 800.0, easing = "linear"),
        )
        val next = written(doc, AnalogEditorActions.motion(motion))
        assertEquals(motion, AnalogEdits.facts(next).motion)
        assertEquals("analog", at(next, "motion.preset"))
        assertEquals("2.0", at(next, "motion.jitter"))
        assertEquals("250", at(next, "motion.elements.zone.fade_ms"))

        val invalid = listOf(
            AnalogEdits.Motion(model = "bounce") to "motion.model",
            AnalogEdits.Motion(tauMs = 0.0) to "motion.tau_ms",
            AnalogEdits.Motion(stiffness = -1.0) to "motion.stiffness",
            AnalogEdits.Motion(dampingRatio = 0.0) to "motion.damping_ratio",
            AnalogEdits.Motion(riseScale = 0.0) to "motion.rise_scale",
            AnalogEdits.Motion(fallScale = 0.0) to "motion.fall_scale",
            AnalogEdits.Motion(maxSlew = 0.0) to "motion.max_slew",
            AnalogEdits.Motion(deadband = 0.5) to "motion.deadband",
            AnalogEdits.Motion(refreshHz = 0.5) to "motion.refresh_hz",
            AnalogEdits.Motion(refreshHz = 121.0) to "motion.refresh_hz",
            AnalogEdits.Motion(startupSweep = AnalogEdits.StartupSweep(durationMs = 99.0)) to "motion.startup_sweep.duration_ms",
            AnalogEdits.Motion(startupSweep = AnalogEdits.StartupSweep(durationMs = 10001.0)) to "motion.startup_sweep.duration_ms",
            AnalogEdits.Motion(startupSweep = AnalogEdits.StartupSweep(easing = "bounce")) to "motion.startup_sweep.easing",
        )
        for ((bad, path) in invalid) {
            assertTrue(path, refusedMessage(doc, AnalogEditorActions.motion(bad)).contains(path))
        }

        val refresh = written(doc, AnalogEditorActions.refreshHz(60.0))
        assertEquals(60.0, AnalogEdits.facts(refresh).motion.refreshHz!!, 0.0)
        assertEquals("analog", at(refresh, "motion.preset"))
        assertTrue(refusedMessage(doc, AnalogEditorActions.refreshHz(200.0)).contains("motion.refresh_hz"))

        val sweepOn = written(doc, AnalogEditorActions.startupSweep(AnalogEdits.StartupSweep()))
        assertEquals(AnalogEdits.StartupSweep(), AnalogEdits.facts(sweepOn).motion.startupSweep)
        assertEquals(
            JsonObject(emptyMap()),
            (sweepOn["motion"] as JsonObject)["startup_sweep"],
        )
        assertEquals("analog", at(sweepOn, "motion.preset"))
        val sweepDuration = written(
            sweepOn,
            AnalogEditorActions.startupSweep(AnalogEdits.StartupSweep(durationMs = 800.0)),
        )
        assertEquals(800.0, AnalogEdits.facts(sweepDuration).motion.startupSweep!!.durationMs!!, 0.0)
        val sweepOff = written(sweepDuration, AnalogEditorActions.startupSweep(null))
        assertNull(AnalogEdits.facts(sweepOff).motion.startupSweep)
        assertNull(at(sweepOff, "motion.startup_sweep"))

        val reset = written(next, AnalogEditorActions.resetMotionPrimitives())
        assertEquals(AnalogEdits.Motion(), AnalogEdits.facts(reset).motion)
        assertEquals("analog", at(reset, "motion.preset"))
        assertEquals("2.0", at(reset, "motion.jitter"))
        assertEquals("250", at(reset, "motion.elements.zone.fade_ms"))
    }

    @Test
    fun `palette token labels and enum labels are human readable`() {
        assertEquals("Face", paletteTokenLabel("face"))
        assertEquals("Face accent", paletteTokenLabel("face_accent"))
        assertEquals("Bezel", paletteTokenLabel("bezel"))
        assertEquals("Bezel accent", paletteTokenLabel("bezel_accent"))
        assertEquals("Trim", paletteTokenLabel("trim"))
        assertEquals("Plate", paletteTokenLabel("plate"))
        assertEquals("Label", paletteTokenLabel("label"))
        assertEquals("Value", paletteTokenLabel("value"))
        assertEquals("Normal", paletteTokenLabel("normal"))
        assertEquals("Needle", paletteTokenLabel("needle"))
        assertEquals("Hub", paletteTokenLabel("hub"))
        assertEquals("Glow", paletteTokenLabel("glow"))
        assertEquals("Top left", humanOptionLabel("top_left"))
        assertEquals("Ease out", humanOptionLabel("ease_out"))
        assertEquals("Default", enumOptions(listOf("linear")).first().first)
        assertEquals(null, enumOptions(listOf("linear")).first().second)
        assertTrue(enumOptions(AnalogEdits.BEZEL_PROFILES).map { it.first }.contains("Chamfered"))
    }

    @Test
    fun `colour hint titles never double the word colour`() {
        assertEquals("Ring colour", colourHintTitle("Ring colour"))
        assertEquals("Inner ring colour", colourHintTitle("Inner ring colour"))
        assertEquals("Trim colour", colourHintTitle("Trim colour"))
        assertEquals("Marker colour", colourHintTitle("Marker colour"))
        assertEquals("Stale label colour", colourHintTitle("Stale label colour"))
        assertEquals("Peak colour", colourHintTitle("Peak colour"))
        assertEquals("Min colour", colourHintTitle("Min colour"))
        assertEquals("Face colour", colourHintTitle("Face"))
        assertEquals("Lit segment colour", colourHintTitle("Lit segment colour"))
    }

    @Test
    fun `rejected numeric drafts settle locally and revert to the canonical value`() {
        val invalidMotion = AnalogEditorActions.motion(AnalogEdits.Motion(tauMs = 0.0))
        assertEquals(
            "motion.tau_ms must be greater than 0.",
            invalidMotion.localProblem,
        )
        var error: String? = null
        var draft = "0"
        var edited = false
        settleAnalogRequest(
            request = invalidMotion,
            externalText = "",
            onInvalid = { error = it },
            onDraft = { draft = it },
            onEdit = { edited = true },
        )
        assertEquals("motion.tau_ms must be greater than 0.", error)
        assertEquals("the refused draft reverts to the canonical external text", "", draft)
        assertFalse("a locally refused edit must not reach the store", edited)

        val validMotion = AnalogEditorActions.motion(AnalogEdits.Motion(tauMs = 45.0))
        assertNull(validMotion.localProblem)
        var submitted: AnalogEditRequest? = null
        settleAnalogRequest(
            request = validMotion,
            externalText = "",
            onInvalid = { error = it },
            onDraft = { draft = it },
            onEdit = { submitted = it },
        )
        assertEquals(validMotion, submitted)
        assertEquals("", draft)

        assertNull(revertedInvalidNumberText("12.5", "12.5"))
        assertEquals("12.5", revertedInvalidNumberText("abc", "12.5"))
        assertEquals("12.5", revertedInvalidNumberText("", "12.5", required = true))
        assertNull(revertedInvalidNumberText("", "12.5"))
        assertEquals("3", revertedInvalidNumberText("1.5", "3", integer = true))
    }

    @Test
    fun `indicator and face requests carry local validation while asset checks stay with the store`() {
        assertEquals(
            "style.face.inset must be within 0..0.45.",
            AnalogEditorActions.face(AnalogEdits.Face(inset = 0.5)).localProblem,
        )
        assertNull(
            "an unknown asset id is checked against the document by the store",
            AnalogEditorActions.face(AnalogEdits.Face(inset = 0.4, image = "missing")).localProblem,
        )
        assertEquals(
            "style.indicator.segments.gap must be within 0..1.",
            AnalogEditorActions.indicator(AnalogEdits.Indicator(segments = AnalogEdits.Segments(gap = 1.5)))
                .localProblem,
        )
        assertEquals(
            "style.needle.length must be within 0.05..1.4.",
            AnalogEditorActions.needle(AnalogEdits.Needle(length = 0.0)).localProblem,
        )
        assertNull(
            "the needle image asset reference is checked by the store",
            AnalogEditorActions.needle(AnalogEdits.Needle(image = "missing")).localProblem,
        )
        assertEquals(
            "style.markers[1].width must be within 0..0.5.",
            AnalogEditorActions.updateMarker(1, AnalogEdits.Marker(value = 1.0, width = 0.6)).localProblem,
        )
        assertNull(
            AnalogEditorActions.updateMarker(1, AnalogEdits.Marker(value = 0.0, width = 0.0)).localProblem,
        )
    }

    @Test
    fun `debounced face inset and sibling material edits merge without clobbering either order`() {
        val start = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"units":"rpm"},"renderer":{"id":"analog-dial"},"style":{"face":{"material":"brushed","inset":0.05}}}""",
        )
        val snapshot = AnalogEdits.facts(start).face
        val insetRequest = AnalogEditorActions.face(snapshot, snapshot.copy(inset = 0.1))
        val materialRequest = AnalogEditorActions.face(snapshot, snapshot.copy(material = "gradient"))

        // Sibling chip commits first, then the debounced field request fires.
        val chipFirst = written(start, materialRequest)
        val afterPending = written(chipFirst, insetRequest)
        assertEquals("gradient", at(afterPending, "style.face.material"))
        assertEquals("0.1", at(afterPending, "style.face.inset"))

        // Pending field flushes on focus loss first, then the sibling chip
        // commits with its stale composition snapshot.
        val pendingFirst = written(start, insetRequest)
        val afterChip = written(pendingFirst, materialRequest)
        assertEquals("gradient", at(afterChip, "style.face.material"))
        assertEquals("0.1", at(afterChip, "style.face.inset"))
    }

    @Test
    fun `debounced value transform scale and offset merge without clobbering each other`() {
        val start = gauge()
        val snapshot = AnalogEdits.facts(start).behavior
        val scaleRequest = AnalogEditorActions.valueTransform(
            snapshot,
            snapshot.copy(valueScale = 2.5),
        )
        val offsetRequest = AnalogEditorActions.valueTransform(
            snapshot,
            snapshot.copy(valueOffset = -10.0),
        )

        val scaleFirst = written(written(start, scaleRequest), offsetRequest)
        assertEquals(2.5, AnalogEdits.facts(scaleFirst).behavior.valueScale!!, 0.0)
        assertEquals(-10.0, AnalogEdits.facts(scaleFirst).behavior.valueOffset!!, 0.0)

        val offsetFirst = written(written(start, offsetRequest), scaleRequest)
        assertEquals(2.5, AnalogEdits.facts(offsetFirst).behavior.valueScale!!, 0.0)
        assertEquals(-10.0, AnalogEdits.facts(offsetFirst).behavior.valueOffset!!, 0.0)
    }

    @Test
    fun `debounced motion and startup sweep field edits merge onto latest motion`() {
        val start = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"units":"rpm"},"renderer":{"id":"analog-dial"},"motion":{"model":"instant","tau_ms":20.0,"startup_sweep":{"duration_ms":1200.0,"easing":"linear"}}}""",
        )
        val snapshot = AnalogEdits.facts(start).motion
        val sweep = snapshot.startupSweep!!
        val requests = listOf(
            AnalogEditorActions.motion(snapshot, snapshot.copy(tauMs = 45.0)),
            AnalogEditorActions.motion(snapshot, snapshot.copy(model = "ema")),
            AnalogEditorActions.motion(
                snapshot,
                snapshot.copy(startupSweep = sweep.copy(durationMs = 1500.0)),
            ),
            AnalogEditorActions.motion(
                snapshot,
                snapshot.copy(startupSweep = sweep.copy(easing = "ease_out")),
            ),
        )
        var doc = start
        for (request in requests) doc = written(doc, request)
        val motion = AnalogEdits.facts(doc).motion
        assertEquals(45.0, motion.tauMs!!, 0.0)
        assertEquals("ema", motion.model)
        assertEquals(1500.0, motion.startupSweep!!.durationMs!!, 0.0)
        assertEquals("ease_out", motion.startupSweep!!.easing)
    }

    @Test
    fun `debounced ticks marker and inset ring field edits merge onto latest siblings`() {
        val start = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"units":"rpm"},"renderer":{"id":"analog-dial"},"style":{"face":{"inset":0.1,"inset_rings":[{"inset":0.1,"width":0.02}]},"ticks":{"radius":0.5,"major":10},"markers":[{"value":1.0,"label":"old","width":0.1}]}}""",
        )

        val ticksSnapshot = AnalogEdits.facts(start).ticks
        val ticksRequests = listOf(
            AnalogEditorActions.ticks(ticksSnapshot, ticksSnapshot.copy(radius = 0.8)),
            AnalogEditorActions.ticks(ticksSnapshot, ticksSnapshot.copy(major = 12)),
            AnalogEditorActions.ticks(ticksSnapshot, ticksSnapshot.copy(shape = "dot")),
        )
        var doc = start
        for (request in ticksRequests) doc = written(doc, request)
        val ticks = AnalogEdits.facts(doc).ticks
        assertEquals(0.8, ticks.radius!!, 0.0)
        assertEquals(12, ticks.major)
        assertEquals("dot", ticks.shape)

        val markerSnapshot = AnalogEdits.facts(doc).markers.single()
        val markerRequests = listOf(
            AnalogEditorActions.updateMarker(0, markerSnapshot, markerSnapshot.copy(value = 2.0)),
            AnalogEditorActions.updateMarker(0, markerSnapshot, markerSnapshot.copy(label = "new")),
            AnalogEditorActions.updateMarker(0, markerSnapshot, markerSnapshot.copy(width = 0.2)),
        )
        for (request in markerRequests) doc = written(doc, request)
        val marker = AnalogEdits.facts(doc).markers.single()
        assertEquals(2.0, marker.value!!, 0.0)
        assertEquals("new", marker.label)
        assertEquals(0.2, marker.width!!, 0.0)

        val faceSnapshot = AnalogEdits.facts(doc).face
        val ring = faceSnapshot.insetRings.single()
        val ringRequests = listOf(
            AnalogEditorActions.updateInsetRing(0, faceSnapshot, ring.copy(inset = 0.2)),
            AnalogEditorActions.updateInsetRing(0, faceSnapshot, ring.copy(width = 0.04)),
        )
        for (request in ringRequests) doc = written(doc, request)
        val face = AnalogEdits.facts(doc).face
        assertEquals("face inset stays", "0.1", at(doc, "style.face.inset"))
        assertEquals(0.2, face.insetRings.single().inset, 0.0)
        assertEquals(0.04, face.insetRings.single().width, 0.0)
    }

    @Test
    fun `inset ring add remove and face list edits compose with pending field edit in either order`() {
        val start = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"units":"rpm"},"renderer":{"id":"analog-dial"},"style":{"face":{"inset":0.1,"inset_rings":[{"inset":0.1,"width":0.02}]}}}""",
        )
        val face = AnalogEdits.facts(start).face
        val ring = face.insetRings.single()
        val pending = AnalogEditorActions.updateInsetRing(0, face, ring.copy(inset = 0.2))
        val added = AnalogEdits.InsetRing(inset = 0.3, width = 0.04)
        val addRing = AnalogEditorActions.addInsetRing(added)
        val expectedBoth = listOf(ring.copy(inset = 0.2), added)

        assertEquals(
            expectedBoth,
            AnalogEdits.facts(written(written(start, addRing), pending)).face.insetRings,
        )
        assertEquals(
            expectedBoth,
            AnalogEdits.facts(written(written(start, pending), addRing)).face.insetRings,
        )

        val snapshotAddRing = AnalogEditorActions.face(
            face,
            face.copy(insetRings = listOf(ring, added)),
        )
        assertEquals(
            expectedBoth,
            AnalogEdits.facts(written(written(start, snapshotAddRing), pending)).face.insetRings,
        )
        assertEquals(
            expectedBoth,
            AnalogEdits.facts(written(written(start, pending), snapshotAddRing)).face.insetRings,
        )

        val twoRings = written(start, snapshotAddRing)
        val twoSnapshot = AnalogEdits.facts(twoRings).face
        val second = twoSnapshot.insetRings[1]
        val pendingSecond = AnalogEditorActions.updateInsetRing(1, twoSnapshot, second.copy(inset = 0.35))
        val removeFirst = AnalogEditorActions.removeInsetRing(0)
        val expectedSecond = listOf(second.copy(inset = 0.35))
        assertEquals(
            expectedSecond,
            AnalogEdits.facts(written(written(twoRings, removeFirst), pendingSecond)).face.insetRings,
        )
        assertEquals(
            expectedSecond,
            AnalogEdits.facts(written(written(twoRings, pendingSecond), removeFirst)).face.insetRings,
        )

        val snapshotRemoveFirst = AnalogEditorActions.face(
            twoSnapshot,
            twoSnapshot.copy(insetRings = listOf(second)),
        )
        assertEquals(
            expectedSecond,
            AnalogEdits.facts(written(written(twoRings, snapshotRemoveFirst), pendingSecond)).face.insetRings,
        )
        assertEquals(
            expectedSecond,
            AnalogEdits.facts(written(written(twoRings, pendingSecond), snapshotRemoveFirst)).face.insetRings,
        )
    }

    @Test
    fun `breakpoint add remove and scale list edits compose with pending field edit in either order`() {
        val start = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"units":"rpm","scale":{"type":"custom","breakpoints":[{"value":0,"pct":0},{"value":50,"pct":0.5},{"value":100,"pct":1}]}},"renderer":{"id":"analog-dial"}}""",
        )
        val scale = AnalogEdits.facts(start).scale
        val middle = scale.breakpoints[1]
        val pending = AnalogEditorActions.updateBreakpoint(1, scale, middle.copy(value = 60.0))
        val inserted = AnalogEditorActions.insertBreakpoint(scale.breakpoints)!!
        val addRequest = AnalogEditorActions.scale(scale, scale.copy(breakpoints = inserted))
        val expectedAdded = listOf(
            AnalogEdits.ScaleBreakpoint(0.0, 0.0),
            AnalogEdits.ScaleBreakpoint(60.0, 0.5),
            AnalogEdits.ScaleBreakpoint(75.0, 0.75),
            AnalogEdits.ScaleBreakpoint(100.0, 1.0),
        )

        assertEquals(
            expectedAdded,
            AnalogEdits.facts(written(written(start, addRequest), pending)).scale.breakpoints,
        )
        assertEquals(
            expectedAdded,
            AnalogEdits.facts(written(written(start, pending), addRequest)).scale.breakpoints,
        )

        val last = scale.breakpoints[2]
        val pendingLast = AnalogEditorActions.updateBreakpoint(2, scale, last.copy(value = 120.0))
        val removeMiddle = AnalogEditorActions.removeBreakpoint(1)
        val expectedRemoved = listOf(
            AnalogEdits.ScaleBreakpoint(0.0, 0.0),
            AnalogEdits.ScaleBreakpoint(120.0, 1.0),
        )
        assertEquals(
            expectedRemoved,
            AnalogEdits.facts(written(written(start, removeMiddle), pendingLast)).scale.breakpoints,
        )
        assertEquals(
            expectedRemoved,
            AnalogEdits.facts(written(written(start, pendingLast), removeMiddle)).scale.breakpoints,
        )

        val snapshotRemoveMiddle = AnalogEditorActions.scale(
            scale,
            scale.copy(
                breakpoints = listOf(scale.breakpoints[0], scale.breakpoints[2]),
            ),
        )
        assertEquals(
            expectedRemoved,
            AnalogEdits.facts(written(written(start, snapshotRemoveMiddle), pendingLast)).scale.breakpoints,
        )
        assertEquals(
            expectedRemoved,
            AnalogEdits.facts(written(written(start, pendingLast), snapshotRemoveMiddle)).scale.breakpoints,
        )

        val expectedWithoutMiddle = listOf(scale.breakpoints[0], scale.breakpoints[2])
        assertEquals(
            expectedWithoutMiddle,
            AnalogEdits.facts(written(written(start, removeMiddle), pending)).scale.breakpoints,
        )
        assertEquals(
            expectedWithoutMiddle,
            AnalogEdits.facts(written(written(start, pending), removeMiddle)).scale.breakpoints,
        )
    }

    @Test
    fun `marker field edit follows marker identity after structural removals`() {
        val start = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"units":"rpm"},"renderer":{"id":"analog-dial"},"style":{"markers":[{"value":1,"label":"A","width":0.1},{"value":2,"label":"B","width":0.1},{"value":3,"label":"C","width":0.1}]}}""",
        )
        val markers = AnalogEdits.facts(start).markers
        val b = markers[1]
        val pending = AnalogEditorActions.updateMarker(1, b, b.copy(label = "B2", width = 0.2))
        val removeA = AnalogEditorActions.removeMarker(0)
        val expectedAfterRemoveA = listOf(b.copy(label = "B2", width = 0.2), markers[2])

        assertEquals(
            expectedAfterRemoveA,
            AnalogEdits.facts(written(written(start, removeA), pending)).markers,
        )
        assertEquals(
            expectedAfterRemoveA,
            AnalogEdits.facts(written(written(start, pending), removeA)).markers,
        )

        val c = markers[2]
        val pendingC = AnalogEditorActions.updateMarker(2, c, c.copy(label = "C2"))
        assertEquals(
            listOf(markers[1], c.copy(label = "C2")),
            AnalogEdits.facts(written(written(start, removeA), pendingC)).markers,
        )
        assertEquals(
            listOf(markers[1], c.copy(label = "C2")),
            AnalogEdits.facts(written(written(start, pendingC), removeA)).markers,
        )

        // The section passes the full marker snapshot so removing the edited
        // marker itself drops the pending edit instead of patching a sibling.
        val pendingBWithSnapshot = AnalogEditorActions.updateMarker(
            1,
            b,
            b.copy(label = "B2", width = 0.2),
            markers,
        )
        val removeB = AnalogEditorActions.removeMarker(1)
        assertEquals(
            listOf(markers[0], markers[2]),
            AnalogEdits.facts(written(written(start, removeB), pendingBWithSnapshot)).markers,
        )
        assertEquals(
            listOf(markers[0], markers[2]),
            AnalogEdits.facts(written(written(start, pendingBWithSnapshot), removeB)).markers,
        )
    }

    @Test
    fun `empty telltale style added through merge remains present`() {
        val start = gauge()
        val snapshot = AnalogEdits.facts(start).telltales
        val after = written(
            start,
            AnalogEditorActions.telltales(snapshot, snapshot.copy(peak = AnalogEdits.Telltale())),
        )
        assertEquals(AnalogEdits.Telltale(), AnalogEdits.facts(after).telltales.peak)
    }

    @Test
    fun `collapsible subgroup state is visit scoped and keys are unique`() {
        val visitA = AnalogCollapsibleState()
        val visitB = AnalogCollapsibleState()
        val facePalette = analogGroupStateKey("FaceAndBezel", "Palette")
        val labelsPalette = analogGroupStateKey("LabelsAndText", "Palette")
        val needlePalette = analogGroupStateKey("NeedleAndIndicator", "Palette")
        val motion = analogGroupStateKey("GaugeResponse", "Motion primitives")
        assertEquals(
            "section and group must scope the key",
            4,
            setOf(facePalette, labelsPalette, needlePalette, motion).size,
        )
        assertFalse("keys carry no gauge id", facePalette.contains("g"))

        visitA.bindVisit("g", factoryReadOnly = false)
        assertFalse(visitA.expanded(facePalette, false))
        visitA.save(facePalette, true)
        assertTrue(visitA.expanded(facePalette, false))
        assertTrue("unsaved keys use their initial value", visitA.expanded(motion, true))
        assertFalse("sibling Palette stays collapsed", visitA.expanded(labelsPalette, false))
        assertFalse(visitA.expanded(needlePalette, false))
        assertFalse("a fresh visit has no saved expansion", visitB.expanded(facePalette, false))

        // Factory first edit forks to a new gauge id in the same visit: keep expansion.
        visitA.bindVisit("factory-id", factoryReadOnly = true)
        visitA.save(facePalette, true)
        visitA.bindVisit("forked-id", factoryReadOnly = false)
        assertTrue("fork keeps the expanded subgroup", visitA.expanded(facePalette, false))

        // Switching to a different gauge within the composition starts fresh.
        visitA.bindVisit("another-gauge", factoryReadOnly = false)
        assertFalse("gauge switch clears expansion", visitA.expanded(facePalette, false))

        visitA.save(facePalette, false)
        assertFalse(visitA.expanded(facePalette, true))
        val beforeClear = visitA.slotIdentity(facePalette)
        visitA.clear()
        assertNotEquals(
            "clearing saved state invalidates already-composed subgroup slots",
            beforeClear,
            visitA.slotIdentity(facePalette),
        )
        assertTrue("clear drops saved state so the initial value applies", visitA.expanded(facePalette, true))
    }

    @Test
    fun `same composition gauge switch resets a composed collapsible subgroup`() {
        val visit = AnalogCollapsibleState()
        val key = analogGroupStateKey("FaceAndBezel", "Palette")
        visit.bindVisit("factory-id", factoryReadOnly = true)

        // Mirrors CollapsibleSubGroup's rememberSaveable(key, slotIdentity(key)):
        // inputs changing re-run the initializer, otherwise the composed value stays.
        var inputs = listOf<Any?>(key, visit.slotIdentity(key))
        var expanded = visit.expanded(key, initial = false)
        fun recompose() {
            val next = listOf<Any?>(key, visit.slotIdentity(key))
            if (next != inputs) {
                inputs = next
                expanded = visit.expanded(key, initial = false)
            }
        }

        // User expands the subgroup: composed slot and visit holder both record it.
        expanded = true
        visit.save(key, true)

        // Factory first-edit fork changes the gauge id mid-visit: a kept fork
        // must not invalidate the composed slot or drop saved expansion.
        visit.bindVisit("forked-id", factoryReadOnly = false)
        recompose()
        assertTrue("fork keeps the composed subgroup expanded", expanded)
        assertTrue("fork keeps the visit's saved expansion", visit.expanded(key, false))

        // Switching to a different gauge in the same composition clears the
        // holder and changes the slot input, so the already-composed subgroup
        // reinitializes from the new gauge's default instead of staying open.
        visit.bindVisit("another-gauge", factoryReadOnly = false)
        recompose()
        assertFalse("same-composition gauge switch collapses the subgroup", expanded)
        assertFalse("the new gauge starts from its initial expansion", visit.expanded(key, false))

        // Mode/section switch re-entry composes fresh from the visit holder,
        // so saved expansion survives while the visit lasts.
        visit.bindVisit("another-gauge", factoryReadOnly = false)
        visit.save(key, true)
        assertTrue("re-entering a section reads the visit's saved expansion", visit.expanded(key, false))

        // Closing the editor discards the holder; a fresh visit starts collapsed.
        val fresh = AnalogCollapsibleState()
        fresh.bindVisit("another-gauge", factoryReadOnly = false)
        assertFalse("a fresh editor visit starts from the initial expansion", fresh.expanded(key, false))
    }

    @Test
    fun `transient factory first-edit fork keeps expansion while real gauge switches clear it`() {
        val visit = AnalogCollapsibleState()
        val key = analogGroupStateKey("FaceAndBezel", "Palette")
        val factoryId = GaugeLibrary.FACTORY_ID_PREFIX + "tach"
        val forkedId = "01JUSER0000000000000000001"

        // Transient palette editor is always editable (readOnly=false), yet
        // PaletteDraft mints an ordinary id on the first edit of a factory
        // copy. That id change is still a fork in the same visit.
        visit.bindVisit(factoryId, factoryReadOnly = false)
        visit.save(key, true)
        visit.bindVisit(forkedId, factoryReadOnly = false)
        assertTrue("transient factory first edit keeps expansion", visit.expanded(key, false))

        // Editing a genuinely different user gauge still clears expansion.
        visit.bindVisit("01JUSER0000000000000000002", factoryReadOnly = false)
        assertFalse("real gauge switch still clears expansion", visit.expanded(key, false))

        // Switching from one factory gauge to a different factory gauge clears.
        visit.bindVisit(factoryId, factoryReadOnly = false)
        visit.save(key, true)
        visit.bindVisit(GaugeLibrary.FACTORY_ID_PREFIX + "needle", factoryReadOnly = false)
        assertFalse("factory-to-factory gauge switch clears expansion", visit.expanded(key, false))
    }
}
