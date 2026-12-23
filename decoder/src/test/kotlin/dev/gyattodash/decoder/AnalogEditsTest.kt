package dev.gyattodash.decoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The analog editor's pure decoder seam (issue #197): read facts, writes,
 * validation and section resets for the six analog sections and the behavior
 * controls. Nothing here touches Android or the store.
 */
class AnalogEditsTest {

    private fun gauge(json: String = BASE): JsonObject =
        Json.parseToJsonElement(json).jsonObject

    private fun at(gauge: JsonObject, path: String): JsonPrimitive? {
        val parts = path.split(".")
        var node: JsonObject = gauge
        for (part in parts.dropLast(1)) {
            node = node[part] as? JsonObject ?: return null
        }
        return node[parts.last()] as? JsonPrimitive
    }

    private fun atRaw(gauge: JsonObject, vararg path: String): JsonObject? {
        var node: JsonObject = gauge
        for (part in path) {
            node = node[part] as? JsonObject ?: return null
        }
        return node
    }

    // -- read model -------------------------------------------------------------

    @Test
    fun `a plain gauge reads the default analog facts`() {
        assertEquals(AnalogEdits.AnalogFacts(), AnalogEdits.facts(gauge()))
    }

    @Test
    fun `malformed analog blocks are tolerated and read as defaults`() {
        val malformed = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": "oops", "multiplier": "x", "inputs": [] },
              "renderer": { "id": "analog-dial" },
              "style": {
                "dial": "oops", "face": [], "ticks": 4, "labels": true,
                "palette": "bad", "markers": {}, "motion": 3
              },
              "motion": "bad"
            }
            """.trimIndent(),
        )
        val facts = AnalogEdits.facts(malformed)
        assertEquals(AnalogEdits.AnalogFacts(), facts)
        assertEquals("oops", at(malformed, "style.dial")?.content, "input must stay untouched")
    }

    // -- geometry (dial) --------------------------------------------------------

    @Test
    fun `every dial field writes its locked path reads back and clears as an override`() {
        val cases = listOf(
            Triple("style.dial.shape", "partial", AnalogEdits.Dial(shape = "partial")),
            Triple("style.dial.face_deg", "240.0", AnalogEdits.Dial(faceDeg = 240.0)),
            Triple("style.dial.start_deg", "90.0", AnalogEdits.Dial(startDeg = 90.0)),
            Triple("style.dial.sweep_deg", "90.0", AnalogEdits.Dial(sweepDeg = 90.0)),
            Triple(
                "style.dial.counter_clockwise",
                "true",
                AnalogEdits.Dial(counterClockwise = true),
            ),
            Triple("style.dial.center_x", "0.1", AnalogEdits.Dial(centerX = 0.1)),
            Triple("style.dial.center_y", "-0.2", AnalogEdits.Dial(centerY = -0.2)),
            Triple("style.dial.margin", "0.05", AnalogEdits.Dial(margin = 0.05)),
        )
        for ((path, expected, dial) in cases) {
            val start = gauge()
            assertEquals(AnalogEdits.Dial(), AnalogEdits.facts(start).dial, "baseline")
            val next = AnalogEdits.withDial(start, dial)
            assertEquals(expected, at(next, path)?.content, "$path did not land")
            assertEquals(dial, AnalogEdits.facts(next).dial, "$path did not read back")
            val cleared = AnalogEdits.withDial(next, AnalogEdits.Dial())
            assertNull(at(cleared, path), "$path stayed as an empty override")
            assertNull(cleared["style"], "an emptied dial leaves no style shell behind")
            assertEquals(AnalogEdits.Dial(), AnalogEdits.facts(cleared).dial)
        }
    }

    @Test
    fun `a dial edit never mutates its input and preserves sibling blocks and data`() {
        val start = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 }, "units": "rpm" },
              "renderer": { "id": "analog-dial" },
              "style": {
                "dial": { "start_deg": 225, "sweep_deg": 270 },
                "face": { "material": "brushed" },
                "palette": { "needle": "#ff0000" }
              }
            }
            """.trimIndent(),
        )
        val before = start.toString()
        val next = AnalogEdits.withDial(
            start,
            AnalogEdits.Dial(shape = "round", startDeg = 180.0, sweepDeg = 180.0),
        )
        assertEquals(before, start.toString(), "input was mutated")
        assertEquals("180.0", at(next, "style.dial.start_deg")?.content)
        assertEquals("round", at(next, "style.dial.shape")?.content)
        assertNull(at(next, "style.dial.face_deg"), "an unset field must not be written")
        assertEquals("brushed", at(next, "style.face.material")?.content)
        assertEquals("#ff0000", at(next, "style.palette.needle")?.content)
        assertEquals("rpm", at(next, "data.units")?.content)
    }

    @Test
    fun `editing geometry and radii keeps unchanged integer number tokens`() {
        val start = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 } },
              "renderer": { "id": "analog-dial" },
              "style": {
                "dial": { "shape": "round", "face_deg": 180, "start_deg": 90, "sweep_deg": 270, "margin": 0 },
                "face": { "material": "brushed", "radius": 0 },
                "labels": { "every": 2, "radius": 1 },
                "title": { "radius": 1, "transform": "as_is" },
                "readout": { "radius": 1, "plate": true }
              }
            }
            """.trimIndent(),
        )
        val dial = AnalogEdits.facts(start).dial
        val nextDial = AnalogEdits.withDial(start, dial.copy(shape = "partial"))
        assertEquals("partial", at(nextDial, "style.dial.shape")?.content)
        assertEquals("180", at(nextDial, "style.dial.face_deg")?.content)
        assertEquals("90", at(nextDial, "style.dial.start_deg")?.content)
        assertEquals("270", at(nextDial, "style.dial.sweep_deg")?.content)

        val nextFace = AnalogEdits.withFace(nextDial, AnalogEdits.facts(nextDial).face.copy(material = "gradient"))
        assertEquals("0", at(nextFace, "style.face.radius")?.content)

        val labelsDoc = AnalogEdits.facts(nextFace).labels
        val nextLabels = AnalogEdits.withLabels(nextFace, labelsDoc.copy(size = 0.12))
        assertEquals("1", at(nextLabels, "style.labels.radius")?.content)
        assertEquals("2", at(nextLabels, "style.labels.every")?.content)

        val titleDoc = AnalogEdits.facts(nextLabels).title
        val nextTitle = AnalogEdits.withTitle(nextLabels, titleDoc.copy(size = 0.2))
        assertEquals("1", at(nextTitle, "style.title.radius")?.content)

        val readoutDoc = AnalogEdits.facts(nextTitle).readout
        val nextReadout = AnalogEdits.withReadout(nextTitle, readoutDoc.copy(size = 0.3))
        assertEquals("1", at(nextReadout, "style.readout.radius")?.content)
        assertTrue(nextReadout.toString().contains("\"face_deg\":180"), "raw token keeps the integer form")
    }

    @Test
    fun `dial validation mirrors the locked enums and bounds`() {
        val cases = listOf(
            AnalogEdits.Dial(shape = "hexagon") to "style.dial.shape",
            AnalogEdits.Dial(faceDeg = 29.0) to "style.dial.face_deg",
            AnalogEdits.Dial(faceDeg = 361.0) to "style.dial.face_deg",
            AnalogEdits.Dial(faceDeg = Double.NaN) to "style.dial.face_deg",
            AnalogEdits.Dial(startDeg = -0.1) to "style.dial.start_deg",
            AnalogEdits.Dial(startDeg = 360.0) to "style.dial.start_deg",
            AnalogEdits.Dial(startDeg = 360.1) to "style.dial.start_deg",
            AnalogEdits.Dial(sweepDeg = 29.9) to "style.dial.sweep_deg",
            AnalogEdits.Dial(sweepDeg = 361.0) to "style.dial.sweep_deg",
            AnalogEdits.Dial(centerX = -0.6) to "style.dial.center_x",
            AnalogEdits.Dial(centerX = 0.6) to "style.dial.center_x",
            AnalogEdits.Dial(centerY = 0.6) to "style.dial.center_y",
            AnalogEdits.Dial(margin = -0.1) to "style.dial.margin",
            AnalogEdits.Dial(margin = 0.6) to "style.dial.margin",
            AnalogEdits.Dial(margin = Double.POSITIVE_INFINITY) to "style.dial.margin",
        )
        for ((dial, path) in cases) {
            val message = AnalogEdits.dialProblem(dial)
            assertTrue(message != null, "expected a refusal for $dial")
            assertTrue(message.contains(path), "message \"$message\" should name $path")
        }
        assertNull(
            AnalogEdits.dialProblem(
                AnalogEdits.Dial(
                    shape = "round",
                    faceDeg = 360.0,
                    startDeg = 359.9,
                    sweepDeg = 360.0,
                    counterClockwise = false,
                    centerX = -0.5,
                    centerY = 0.5,
                    margin = 0.5,
                ),
            ),
            "start_deg < 360 plus sweep_deg <= 360 is always below the sum <= 720 cap",
        )
        assertEquals(
            "style.dial.start_deg must be within 0..<360.",
            AnalogEdits.dialProblem(AnalogEdits.Dial(startDeg = 360.0)),
        )
        assertEquals(
            "style.dial.start_deg must be within 0..<360.",
            AnalogEdits.dialProblem(AnalogEdits.Dial(startDeg = -0.1)),
        )
        assertNull(
            AnalogEdits.dialProblem(AnalogEdits.Dial(startDeg = 359.999)),
            "start_deg is exclusive of 360",
        )
    }

    @Test
    fun `a refused dial edit writes nothing and returns the message`() {
        val before = gauge()
        val snapshot = before.toString()
        val invalid = AnalogEdits.Dial(shape = "hexagon")
        val outcome = AnalogEdits.apply(before, AnalogEdits.dialProblem(invalid)) {
            AnalogEdits.withDial(it, invalid)
        }
        assertTrue(outcome is AnalogEdits.Outcome.Refused, "expected refusal")
        assertTrue((outcome as AnalogEdits.Outcome.Refused).message.contains("style.dial.shape"))
        assertEquals(snapshot, before.toString(), "the input document must stay untouched")
        assertEquals(AnalogEdits.Dial(), AnalogEdits.facts(before).dial)
    }

    @Test
    fun `apply returns the written document when the edit is valid`() {
        val dial = AnalogEdits.Dial(shape = "square")
        val outcome = AnalogEdits.apply(gauge(), AnalogEdits.dialProblem(dial)) {
            AnalogEdits.withDial(it, dial)
        }
        assertTrue(outcome is AnalogEdits.Outcome.Written)
        val written = (outcome as AnalogEdits.Outcome.Written).gauge
        assertEquals("square", at(written, "style.dial.shape")?.content)
    }

    @Test
    fun `resetGeometry clears dial and preserves other sections and required data`() {
        val start = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 }, "warn": 80 },
              "renderer": { "id": "analog-dial" },
              "style": {
                "dial": { "shape": "partial", "face_deg": 240, "start_deg": 90 },
                "face": { "material": "brushed" },
                "palette": { "needle": "#ff0000" }
              }
            }
            """.trimIndent(),
        )
        val next = AnalogEdits.resetGeometry(start)
        assertNull(next["style"]?.jsonObject?.get("dial"))
        assertEquals("brushed", at(next, "style.face.material")?.content)
        assertEquals("#ff0000", at(next, "style.palette.needle")?.content)
        assertEquals("RPM", at(next, "data.channel")?.content)
        assertEquals("80", at(next, "data.warn")?.content)
    }

    // -- face (style.face) ------------------------------------------------------

    @Test
    fun `resetGeometry clears dial and its owned radii while preserving siblings and data`() {
        val start = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 }, "warn": 80 },
              "renderer": { "id": "analog-dial" },
              "style": {
                "dial": { "shape": "partial", "face_deg": 240, "start_deg": 90 },
                "face": { "material": "brushed", "radius": 0.4 },
                "labels": { "size": 0.1, "radius": 0.7 },
                "title": { "radius": 0.8, "size": 0.12 },
                "readout": { "radius": 0.5, "plate": true },
                "ticks": { "radius": 0.9 },
                "track": { "radius": 0.95 },
                "palette": { "needle": "#ff0000" }
              }
            }
            """.trimIndent(),
        )
        val next = AnalogEdits.resetGeometry(start)
        val style = next["style"]!!.jsonObject
        assertNull(style["dial"])
        assertNull(at(next, "style.face.radius"))
        assertNull(at(next, "style.labels.radius"))
        assertNull(at(next, "style.title.radius"))
        assertNull(at(next, "style.readout.radius"))
        assertEquals("brushed", at(next, "style.face.material")?.content)
        assertEquals("0.1", at(next, "style.labels.size")?.content)
        assertEquals("0.12", at(next, "style.title.size")?.content)
        assertEquals("true", at(next, "style.readout.plate")?.content)
        assertEquals("0.9", at(next, "style.ticks.radius")?.content)
        assertEquals("0.95", at(next, "style.track.radius")?.content)
        assertEquals("#ff0000", at(next, "style.palette.needle")?.content)
        assertEquals("RPM", at(next, "data.channel")?.content)
        assertEquals("80", at(next, "data.warn")?.content)
    }

    @Test
    fun `every face field writes its locked path reads back and clears as an override`() {
        val ring = AnalogEdits.InsetRing(0.1, 0.02, colour = "#ffffff", opacity = 0.5)
        val cases = listOf(
            Triple("style.face.material", "gradient", AnalogEdits.Face(material = "gradient")),
            Triple("style.face.radius", "0.25", AnalogEdits.Face(radius = 0.25)),
            Triple("style.face.inset", "0.1", AnalogEdits.Face(inset = 0.1)),
            Triple("style.face.image", "face-art", AnalogEdits.Face(image = "face-art")),
            Triple("style.face.image_fit", "cover", AnalogEdits.Face(imageFit = "cover")),
            Triple(
                "style.face.image_align",
                "top_right",
                AnalogEdits.Face(imageAlign = "top_right"),
            ),
            Triple(
                "style.face.inset_rings",
                null,
                AnalogEdits.Face(insetRings = listOf(ring)),
            ),
        )
        for ((path, expected, face) in cases) {
            val start = gauge()
            val next = AnalogEdits.withFace(start, face)
            if (expected == null) {
                val array = (atRaw(next, "style", "face")?.get("inset_rings")) as kotlinx.serialization.json.JsonArray
                assertEquals(1, array.size)
                assertEquals(ring, AnalogEdits.facts(next).face.insetRings.single())
            } else {
                assertEquals(expected, at(next, path)?.content, "$path did not land")
            }
            assertEquals(face, AnalogEdits.facts(next).face, "$path did not read back")
            val cleared = AnalogEdits.withFace(next, AnalogEdits.Face())
            assertNull(at(cleared, path), "$path stayed as an empty override")
            assertNull(cleared["style"], "an emptied face leaves no style shell behind")
            assertEquals(AnalogEdits.Face(), AnalogEdits.facts(cleared).face)
        }
    }

    @Test
    fun `inset ring list operations add update remove and preserve sibling face fields`() {
        val start = AnalogEdits.withFace(gauge(), AnalogEdits.Face(material = "brushed"))
        val first = AnalogEdits.InsetRing(0.1, 0.02, colour = "#ffffff")
        val second = AnalogEdits.InsetRing(0.2, 0.03, opacity = 0.4)

        val added = AnalogEdits.addInsetRing(AnalogEdits.addInsetRing(start, first), second)
        assertEquals(listOf(first, second), AnalogEdits.facts(added).face.insetRings)
        assertEquals("brushed", at(added, "style.face.material")?.content)

        val updated = AnalogEdits.updateInsetRing(added, 1, AnalogEdits.InsetRing(0.3, 0.04))
        assertEquals(
            listOf(first, AnalogEdits.InsetRing(0.3, 0.04)),
            AnalogEdits.facts(updated).face.insetRings,
        )
        assertEquals(updated, AnalogEdits.updateInsetRing(updated, 99, second), "out-of-range update is a no-op")

        val removed = AnalogEdits.removeInsetRing(updated, 0)
        assertEquals(listOf(AnalogEdits.InsetRing(0.3, 0.04)), AnalogEdits.facts(removed).face.insetRings)
        val empty = AnalogEdits.removeInsetRing(removed, 0)
        assertNull(atRaw(empty, "style", "face")?.get("inset_rings"))
        assertEquals("brushed", at(empty, "style.face.material")?.content)
        assertEquals(removed, AnalogEdits.removeInsetRing(removed, 5), "out-of-range remove is a no-op")
    }

    @Test
    fun `face image helper upserts prunes and keeps an asset shared with another slot`() {
        val first = JsonObject(
            mapOf(
                "id" to JsonPrimitive("face-art"),
                "kind" to JsonPrimitive("svg"),
                "data" to JsonPrimitive("PHN2Zy8+"),
            ),
        )
        val second = JsonObject(
            mapOf(
                "id" to JsonPrimitive("face-art-2"),
                "kind" to JsonPrimitive("svg"),
                "data" to JsonPrimitive("PHN2Zy8+"),
            ),
        )
        val set = AnalogEdits.withFaceImage(gauge(), first)
        assertEquals("face-art", at(set, "style.face.image")?.content)
        assertTrue(imageIds(set).contains("face-art"))

        val replaced = AnalogEdits.withFaceImage(set, second)
        assertEquals("face-art-2", at(replaced, "style.face.image")?.content)
        assertTrue("face-art-2" in imageIds(replaced))
        assertTrue("face-art" !in imageIds(replaced), "the unreferenced replaced asset is pruned")

        val shared = GaugeEdits.withStateColour(replaced, "warn", "#ff0000")
        val needleRef = JsonObject(
            shared + ("style" to JsonObject(
                (shared["style"] as JsonObject) + (
                    "needle" to JsonObject(
                        mapOf(
                            "image" to JsonPrimitive("face-art-2"),
                            "shape" to JsonPrimitive("image"),
                        ),
                    )
                )
            )),
        )
        val removed = AnalogEdits.withFaceImage(needleRef, null)
        assertNull(at(removed, "style.face.image"))
        assertTrue("face-art-2" in imageIds(removed), "an asset still referenced elsewhere stays")
    }

    @Test
    fun `face validation mirrors locked enums bounds colours and asset references`() {
        val withArt = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"},"assets":{"images":[{"id":"art","kind":"svg","data":"PHN2Zy8+"}]}}""",
        )
        val cases = listOf(
            AnalogEdits.Face(material = "wood") to "style.face.material",
            AnalogEdits.Face(radius = 0.51) to "style.face.radius",
            AnalogEdits.Face(radius = -0.1) to "style.face.radius",
            AnalogEdits.Face(inset = -0.1) to "style.face.inset",
            AnalogEdits.Face(inset = 0.46) to "style.face.inset",
            AnalogEdits.Face(imageFit = "stretch") to "style.face.image_fit",
            AnalogEdits.Face(imageAlign = "middle") to "style.face.image_align",
            AnalogEdits.Face(image = "missing") to "style.face.image",
            AnalogEdits.Face(
                insetRings = listOf(AnalogEdits.InsetRing(0.1, 0.6)),
            ) to "style.face.inset_rings[0].width",
            AnalogEdits.Face(
                insetRings = List(AnalogEdits.MAX_INSET_RINGS + 1) { AnalogEdits.InsetRing(0.1, 0.02) },
            ) to "style.face.inset_rings",
            AnalogEdits.Face(insetRings = listOf(AnalogEdits.InsetRing(-0.1, 0.02))) to "inset_rings[0].inset",
            AnalogEdits.Face(
                insetRings = listOf(AnalogEdits.InsetRing(0.1, 0.02, colour = "red")),
            ) to "inset_rings[0].colour",
            AnalogEdits.Face(
                insetRings = listOf(AnalogEdits.InsetRing(0.1, 0.02, opacity = 1.2)),
            ) to "inset_rings[0].opacity",
        )
        for ((face, path) in cases) {
            val message = AnalogEdits.faceProblem(withArt, face)
            assertTrue(message != null, "expected a refusal for $face")
            assertTrue(message.contains(path), "message \"$message\" should name $path")
        }
        assertNull(
            AnalogEdits.faceProblem(
                withArt,
                AnalogEdits.Face(
                    material = "image",
                    radius = 0.5,
                    inset = 0.0,
                    image = "art",
                    imageFit = "contain",
                    imageAlign = "center",
                    insetRings = listOf(AnalogEdits.InsetRing(0.1, 0.02, "#ff0000", 1.0)),
                ),
            ),
        )
    }

    @Test
    fun `zero widths and segment gap boundaries follow the shared schema bounds`() {
        val withArt = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"},"assets":{"images":[{"id":"art","kind":"svg","data":"PHN2Zy8+"}]}}""",
        )
        assertNull(
            AnalogEdits.faceProblem(
                withArt,
                AnalogEdits.Face(insetRings = listOf(AnalogEdits.InsetRing(0.1, 0.0))),
            ),
        )
        assertNull(AnalogEdits.bezelProblem(AnalogEdits.Bezel(width = 0.0, innerRing = AnalogEdits.InnerRing(0.0))))
        assertNull(AnalogEdits.markerProblem(withArt, AnalogEdits.Marker(value = 5.0, width = 0.0)))
        assertNull(AnalogEdits.telltalesProblem(AnalogEdits.Telltales(peak = AnalogEdits.Telltale(size = 0.0, width = 0.0))))
        assertNull(
            AnalogEdits.indicatorProblem(
                AnalogEdits.Indicator(
                    orbit = AnalogEdits.Orbit(size = 0.0),
                    segments = AnalogEdits.Segments(gap = 1.0, width = 0.0),
                ),
            ),
        )
        assertTrue(AnalogEdits.faceProblem(withArt, AnalogEdits.Face(insetRings = listOf(AnalogEdits.InsetRing(0.1, 0.51)))) != null)
        assertTrue(AnalogEdits.bezelProblem(AnalogEdits.Bezel(innerRing = AnalogEdits.InnerRing(0.51))) != null)
        assertTrue(AnalogEdits.markerProblem(withArt, AnalogEdits.Marker(value = 5.0, width = 0.51)) != null)
        assertTrue(AnalogEdits.telltalesProblem(AnalogEdits.Telltales(peak = AnalogEdits.Telltale(size = 1.1))) != null)
        assertTrue(AnalogEdits.telltalesProblem(AnalogEdits.Telltales(peak = AnalogEdits.Telltale(width = 0.51))) != null)
        assertTrue(AnalogEdits.indicatorProblem(AnalogEdits.Indicator(orbit = AnalogEdits.Orbit(size = 0.51))) != null)
        assertTrue(AnalogEdits.indicatorProblem(AnalogEdits.Indicator(segments = AnalogEdits.Segments(width = 0.51))) != null)
        assertTrue(AnalogEdits.indicatorProblem(AnalogEdits.Indicator(segments = AnalogEdits.Segments(gap = 1.01))) != null)
    }

    // -- bezel + palette (style.bezel / style.palette) --------------------------

    @Test
    fun `every bezel field writes its locked path reads back and clears`() {
        val inner = AnalogEdits.InnerRing(0.02, colour = "#ffffff", inset = 0.01)
        val bezel = AnalogEdits.Bezel(
            style = "metallic",
            profile = "beveled",
            finish = "brushed",
            width = 0.08,
            highlight = true,
            innerRing = inner,
        )
        val next = AnalogEdits.withBezel(gauge(), bezel)
        assertEquals("metallic", at(next, "style.bezel.style")?.content)
        assertEquals("beveled", at(next, "style.bezel.profile")?.content)
        assertEquals("brushed", at(next, "style.bezel.finish")?.content)
        assertEquals("0.08", at(next, "style.bezel.width")?.content)
        assertEquals("true", at(next, "style.bezel.highlight")?.content)
        assertEquals("0.02", at(next, "style.bezel.inner_ring.width")?.content)
        assertEquals("#ffffff", at(next, "style.bezel.inner_ring.colour")?.content)
        assertEquals("0.01", at(next, "style.bezel.inner_ring.inset")?.content)
        assertEquals(bezel, AnalogEdits.facts(next).bezel)
        val cleared = AnalogEdits.withBezel(next, AnalogEdits.Bezel())
        assertNull(cleared["style"])
        assertEquals(AnalogEdits.Bezel(), AnalogEdits.facts(cleared).bezel)
    }

    @Test
    fun `bezel validation mirrors locked enums and bounds`() {
        val cases = listOf(
            AnalogEdits.Bezel(style = "chrome") to "style.bezel.style",
            AnalogEdits.Bezel(profile = "pointy") to "style.bezel.profile",
            AnalogEdits.Bezel(finish = "matte") to "style.bezel.finish",
            AnalogEdits.Bezel(width = -0.1) to "style.bezel.width",
            AnalogEdits.Bezel(width = 0.51) to "style.bezel.width",
            AnalogEdits.Bezel(width = Double.NaN) to "style.bezel.width",
            AnalogEdits.Bezel(innerRing = AnalogEdits.InnerRing(0.6)) to "style.bezel.inner_ring.width",
            AnalogEdits.Bezel(innerRing = AnalogEdits.InnerRing(0.02, colour = "red")) to "inner_ring.colour",
            AnalogEdits.Bezel(innerRing = AnalogEdits.InnerRing(0.02, inset = -0.1)) to "inner_ring.inset",
            AnalogEdits.Bezel(innerRing = AnalogEdits.InnerRing(0.02, inset = 1.1)) to "inner_ring.inset",
        )
        for ((bezel, path) in cases) {
            val message = AnalogEdits.bezelProblem(bezel)
            assertTrue(message != null, "expected a refusal for $bezel")
            assertTrue(message.contains(path), "message \"$message\" should name $path")
        }
        assertNull(
            AnalogEdits.bezelProblem(
                AnalogEdits.Bezel("double", "rounded", "gloss", 0.0, false, AnalogEdits.InnerRing(0.02)),
            ),
        )
    }

    @Test
    fun `palette token helpers write all tokens preserve siblings and validate colours`() {
        var doc = gauge()
        for (token in AnalogEdits.PALETTE_TOKENS) {
            doc = AnalogEdits.withPaletteToken(doc, token, "#aabbcc")
            assertEquals("#aabbcc", at(doc, "style.palette.$token")?.content)
        }
        assertEquals(AnalogEdits.PALETTE_TOKENS.toSet(), AnalogEdits.facts(doc).palette.keys)
        assertEquals(doc, AnalogEdits.withPaletteToken(doc, "not_a_token", "#ff0000"), "unknown token no-op")

        val removed = AnalogEdits.withPaletteToken(AnalogEdits.withPaletteToken(doc, "bezel", null), "normal", "  ")
        assertNull(AnalogEdits.facts(removed).palette["bezel"])
        assertNull(AnalogEdits.facts(removed).palette["normal"])
        assertEquals("#aabbcc", AnalogEdits.facts(removed).palette["face"])
        assertEquals("#aabbcc", AnalogEdits.facts(removed).palette["warn"])

        var emptied = AnalogEdits.withPaletteToken(gauge(), "bezel_accent", "#123456")
        emptied = AnalogEdits.withPaletteToken(emptied, "bezel_accent", null)
        assertNull(emptied["style"], "an emptied palette leaves no style shell")

        assertNull(AnalogEdits.paletteColourProblem("normal", "#123456"))
        assertNull(AnalogEdits.paletteColourProblem("normal", null))
        assertTrue(
            AnalogEdits.paletteColourProblem("bezel", "red")?.contains("style.palette.bezel") == true,
        )
        assertTrue(
            AnalogEdits.paletteColourProblem("nope", "#123456")?.contains("style.palette") == true,
        )
    }

    // -- effects, stale and range (style.effects / style.stale / style.range) ---

    @Test
    fun `effects stale and range fields round-trip at their locked paths`() {
        val effects = AnalogEdits.Effects(
            outerShadow = 0.5,
            reflection = true,
            vignette = true,
            textShadow = false,
            textOutline = true,
            innerShadow = 0.25,
        )
        val withEffects = AnalogEdits.withEffects(gauge(), effects)
        assertEquals("0.5", at(withEffects, "style.effects.outer_shadow")?.content)
        assertEquals("true", at(withEffects, "style.effects.reflection")?.content)
        assertEquals("true", at(withEffects, "style.effects.vignette")?.content)
        assertEquals("false", at(withEffects, "style.effects.text_shadow")?.content)
        assertEquals("true", at(withEffects, "style.effects.text_outline")?.content)
        assertEquals("0.25", at(withEffects, "style.effects.inner_shadow")?.content)
        assertEquals(effects, AnalogEdits.facts(withEffects).effects)
        assertEquals(AnalogEdits.Effects(), AnalogEdits.facts(AnalogEdits.withEffects(withEffects, AnalogEdits.Effects())).effects)

        val stale = AnalogEdits.Stale(opacity = 0.6, showLabel = false, label = "NO DATA", colour = "#ffffff")
        val withStale = AnalogEdits.withStale(gauge(), stale)
        assertEquals("0.6", at(withStale, "style.stale.opacity")?.content)
        assertEquals("false", at(withStale, "style.stale.show_label")?.content)
        assertEquals("NO DATA", at(withStale, "style.stale.label")?.content)
        assertEquals("#ffffff", at(withStale, "style.stale.colour")?.content)
        assertEquals(stale, AnalogEdits.facts(withStale).stale)
        val staleCleared = AnalogEdits.withStale(withStale, AnalogEdits.Stale())
        assertNull(staleCleared["style"])

        val range = AnalogEdits.RangeStyle(
            readout = "clamp",
            indicator = "label",
            overColour = "#ff0000",
            underColour = "#0000ff",
        )
        val withRange = AnalogEdits.withRangeStyle(gauge(), range)
        assertEquals("clamp", at(withRange, "style.range.readout")?.content)
        assertEquals("label", at(withRange, "style.range.indicator")?.content)
        assertEquals("#ff0000", at(withRange, "style.range.over_colour")?.content)
        assertEquals("#0000ff", at(withRange, "style.range.under_colour")?.content)
        assertEquals(range, AnalogEdits.facts(withRange).range)
        assertNull(AnalogEdits.withRangeStyle(withRange, AnalogEdits.RangeStyle())["style"])
    }

    @Test
    fun `effects stale and range validation mirror the locked rules`() {
        val effectsCases = listOf(
            AnalogEdits.Effects(outerShadow = -0.1) to "style.effects.outer_shadow",
            AnalogEdits.Effects(outerShadow = 1.1) to "style.effects.outer_shadow",
            AnalogEdits.Effects(innerShadow = Double.NaN) to "style.effects.inner_shadow",
            AnalogEdits.Effects(innerShadow = 0.5.plus(1.0)) to "style.effects.inner_shadow",
        )
        for ((effects, path) in effectsCases) {
            val message = AnalogEdits.effectsProblem(effects)
            assertTrue(message != null && message.contains(path), "expected $path for $effects, got $message")
        }
        assertNull(AnalogEdits.effectsProblem(AnalogEdits.Effects(0.0, false, true, true, false, 1.0)))

        val staleCases = listOf(
            AnalogEdits.Stale(opacity = 0.14) to "style.stale.opacity",
            AnalogEdits.Stale(opacity = 1.01) to "style.stale.opacity",
            AnalogEdits.Stale(opacity = Double.NaN) to "style.stale.opacity",
            AnalogEdits.Stale(colour = "red") to "style.stale.colour",
        )
        for ((stale, path) in staleCases) {
            val message = AnalogEdits.staleProblem(stale)
            assertTrue(message != null && message.contains(path), "expected $path for $stale, got $message")
        }
        assertNull(AnalogEdits.staleProblem(AnalogEdits.Stale(0.15, true, "OLD", "#ffffff")))
        assertNull(AnalogEdits.staleProblem(AnalogEdits.Stale(1.0)))

        val rangeCases = listOf(
            AnalogEdits.RangeStyle(readout = "round") to "style.range.readout",
            AnalogEdits.RangeStyle(indicator = "blink") to "style.range.indicator",
            AnalogEdits.RangeStyle(overColour = "red") to "style.range.over_colour",
            AnalogEdits.RangeStyle(underColour = "#gggggg") to "style.range.under_colour",
        )
        for ((range, path) in rangeCases) {
            val message = AnalogEdits.rangeStyleProblem(range)
            assertTrue(message != null && message.contains(path), "expected $path for $range, got $message")
        }
        assertNull(
            AnalogEdits.rangeStyleProblem(
                AnalogEdits.RangeStyle("raw", "none", "#ff0000", "rgba(0,0,255,0.5)"),
            ),
        )
    }

    @Test
    fun `resetFaceAndBezel clears owned style fields and tokens while preserving geometry face radius`() {
        val start = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 }, "warn": 80 },
              "renderer": { "id": "analog-dial" },
              "style": {
                "dial": { "shape": "round" },
                "face": { "material": "brushed", "radius": 0.4, "inset": 0.1 },
                "bezel": { "style": "metallic" },
                "effects": { "vignette": true },
                "stale": { "opacity": 0.5 },
                "ticks": { "major": 10 },
                "palette": {
                  "face": "#111111", "face_accent": "#222222", "trim": "#333333",
                  "plate": "#444444", "bezel": "#555555", "bezel_accent": "#666666",
                  "warn": "#ff0000", "crit": "#ff00ff", "low_warn": "#00ff00",
                  "low_crit": "#00ffff", "needle": "#ffffff", "hub": "#aaaaaa",
                  "label": "#bbbbbb", "value": "#cccccc", "glow": "#dddddd", "normal": "#eeeeee"
                }
              }
            }
            """.trimIndent(),
        )
        val next = AnalogEdits.resetFaceAndBezel(start)
        val style = next["style"]!!.jsonObject
        assertNull(style["bezel"])
        assertNull(style["effects"])
        assertNull(style["stale"])
        val face = AnalogEdits.facts(next).face
        assertEquals(AnalogEdits.Face(radius = 0.4), face, "Geometry-owned face radius stays")
        assertNull(at(next, "style.face.material"))
        assertNull(at(next, "style.face.inset"))
        assertEquals("round", at(next, "style.dial.shape")?.content)
        assertEquals("10", at(next, "style.ticks.major")?.content)
        val palette = AnalogEdits.facts(next).palette
        for (token in listOf("face", "face_accent", "bezel", "bezel_accent")) {
            assertTrue(token !in palette, "$token should be cleared")
        }
        for (token in listOf("warn", "crit", "low_warn", "low_crit", "needle", "hub", "label", "value", "glow", "normal", "trim", "plate")) {
            assertEquals(start["style"]!!.jsonObject["palette"]!!.jsonObject[token]!!.jsonPrimitive.content, palette[token])
        }
        assertEquals("RPM", at(next, "data.channel")?.content)
        assertEquals("80", at(next, "data.warn")?.content)

        val minimal = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"},"style":{"face":{"material":"brushed"},"palette":{"face":"#111111"}}}""",
        )
        val cleared = AnalogEdits.resetFaceAndBezel(minimal)
        assertNull(cleared["style"])
        assertEquals("RPM", at(cleared, "data.channel")?.content)
    }

    @Test
    fun `resetFaceAndBezel prunes the face image asset only when unreferenced`() {
        val start = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 } },
              "renderer": { "id": "analog-dial" },
              "assets": { "images": [
                { "id": "face-art", "kind": "svg", "data": "PHN2Zy8+" },
                { "id": "logo", "kind": "svg", "data": "PHN2Zy8+" }
              ] },
              "style": {
                "face": { "material": "image", "radius": 0.2, "image": "face-art" },
                "branding": { "image": "logo", "x": 0.1, "y": 0.2, "width": 0.3 }
              }
            }
            """.trimIndent(),
        )
        val next = AnalogEdits.resetFaceAndBezel(start)
        assertTrue("face-art" !in AnalogEdits.imageIds(next), "unreferenced face image is pruned")
        assertTrue("logo" in AnalogEdits.imageIds(next), "another referenced asset is preserved")
        assertEquals("0.2", at(next, "style.face.radius")?.content)

        val shared = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 } },
              "renderer": { "id": "analog-dial" },
              "assets": { "images": [ { "id": "shared-art", "kind": "svg", "data": "PHN2Zy8+" } ] },
              "style": {
                "face": { "image": "shared-art" },
                "needle": { "shape": "image", "image": "shared-art" }
              }
            }
            """.trimIndent(),
        )
        assertTrue("shared-art" in AnalogEdits.imageIds(AnalogEdits.resetFaceAndBezel(shared)))
    }

    // -- behavior data (Spec #190) ---------------------------------------------

    @Test
    fun `every behavior data field writes its locked path reads back and clears`() {
        val behavior = AnalogEdits.Behavior(
            valueScale = 2.5,
            valueOffset = -10.0,
            multiplier = 1000.0,
            peakHold = true,
            minHold = true,
        )
        val start = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"warn":80,"units":"rpm"},"renderer":{"id":"analog-dial"}}""",
        )
        val next = AnalogEdits.withBehavior(start, behavior)
        assertEquals("2.5", at(next, "data.value_scale")?.content)
        assertEquals("-10.0", at(next, "data.value_offset")?.content)
        assertEquals("1000.0", at(next, "data.multiplier")?.content)
        assertEquals("true", at(next, "data.peak_hold")?.content)
        assertEquals("true", at(next, "data.min_hold")?.content)
        assertEquals(behavior, AnalogEdits.facts(next).behavior)
        assertEquals("RPM", at(next, "data.channel")?.content)
        assertEquals("80", at(next, "data.warn")?.content)
        assertEquals("rpm", at(next, "data.units")?.content)

        val cleared = AnalogEdits.withBehavior(next, AnalogEdits.Behavior())
        assertEquals(AnalogEdits.Behavior(), AnalogEdits.facts(cleared).behavior)
        for (key in listOf("value_scale", "value_offset", "multiplier", "peak_hold", "min_hold")) {
            assertNull(at(cleared, "data.$key"), "data.$key stayed as an empty override")
        }
        assertEquals("RPM", at(cleared, "data.channel")?.content)
    }

    @Test
    fun `granular behavior helpers touch only the keys they own`() {
        val start = AnalogEdits.withBehavior(
            gauge(),
            AnalogEdits.Behavior(
                valueScale = 2.0,
                valueOffset = 5.0,
                multiplier = 100.0,
                peakHold = true,
                minHold = true,
            ),
        )
        val scaled = AnalogEdits.withValueScaleOffset(start, 3.0, -1.0)
        assertEquals(3.0, AnalogEdits.facts(scaled).behavior.valueScale)
        assertEquals(-1.0, AnalogEdits.facts(scaled).behavior.valueOffset)
        assertEquals(100.0, AnalogEdits.facts(scaled).behavior.multiplier)
        assertEquals(true, AnalogEdits.facts(scaled).behavior.peakHold)
        assertEquals(true, AnalogEdits.facts(scaled).behavior.minHold)

        val multiplied = AnalogEdits.withMultiplier(scaled, 10.0)
        assertEquals(10.0, AnalogEdits.facts(multiplied).behavior.multiplier)
        assertEquals(3.0, AnalogEdits.facts(multiplied).behavior.valueScale)

        val toggled = AnalogEdits.withTelltaleToggles(multiplied, false, null)
        assertEquals(false, AnalogEdits.facts(toggled).behavior.peakHold)
        assertNull(AnalogEdits.facts(toggled).behavior.minHold)
        assertEquals(3.0, AnalogEdits.facts(toggled).behavior.valueScale)
        assertEquals(10.0, AnalogEdits.facts(toggled).behavior.multiplier)

        val digits = AnalogEdits.withDataDigits(start, 3)
        assertEquals("3", at(digits, "data.digits")?.content)
        assertNull(at(AnalogEdits.withDataDigits(digits, null), "data.digits"))
        assertNull(AnalogEdits.digitsProblem(3))
        assertNull(AnalogEdits.digitsProblem(null))
        assertTrue(AnalogEdits.digitsProblem(7)?.contains("data.digits") == true)

        val reset = AnalogEdits.resetValueTransform(start)
        assertNull(AnalogEdits.facts(reset).behavior.valueScale)
        assertNull(AnalogEdits.facts(reset).behavior.valueOffset)
        assertEquals(100.0, AnalogEdits.facts(reset).behavior.multiplier)
        assertEquals(true, AnalogEdits.facts(reset).behavior.peakHold)
        assertEquals("RPM", at(reset, "data.channel")?.content)
        assertEquals("0", at(reset, "data.range.min")?.content)
        assertEquals("100", at(reset, "data.range.max")?.content)
    }

    @Test
    fun `behavior validation rejects non-finite values and zero multiplier`() {
        val cases = listOf(
            AnalogEdits.Behavior(valueScale = Double.NaN) to "data.value_scale",
            AnalogEdits.Behavior(valueScale = Double.POSITIVE_INFINITY) to "data.value_scale",
            AnalogEdits.Behavior(valueOffset = Double.NaN) to "data.value_offset",
            AnalogEdits.Behavior(multiplier = 0.0) to "data.multiplier",
            AnalogEdits.Behavior(multiplier = Double.NEGATIVE_INFINITY) to "data.multiplier",
        )
        for ((behavior, path) in cases) {
            val message = AnalogEdits.behaviorProblem(gauge(), behavior)
            assertTrue(message != null && message.contains(path), "expected $path for $behavior, got $message")
        }
        assertNull(
            AnalogEdits.behaviorProblem(
                gauge(),
                AnalogEdits.Behavior(valueScale = 0.0, valueOffset = -500.0, multiplier = -1.0),
            ),
        )
    }

    // -- scale (data.scale) -----------------------------------------------------

    @Test
    fun `scale type and breakpoints write read clear and breakpoint edits preserve type`() {
        val custom = AnalogEdits.Scale(
            type = "custom",
            breakpoints = listOf(
                AnalogEdits.ScaleBreakpoint(0.0, 0.0),
                AnalogEdits.ScaleBreakpoint(50.0, 0.25),
                AnalogEdits.ScaleBreakpoint(100.0, 1.0),
            ),
        )
        val written = AnalogEdits.withScale(gauge(), custom)
        assertEquals("custom", at(written, "data.scale.type")?.content)
        val array = atRaw(written, "data", "scale")?.get("breakpoints") as kotlinx.serialization.json.JsonArray
        assertEquals(3, array.size)
        assertEquals(custom, AnalogEdits.facts(written).scale)
        assertEquals(AnalogEdits.Scale(), AnalogEdits.facts(AnalogEdits.withScale(written, AnalogEdits.Scale())).scale)
        assertNull(AnalogEdits.withScale(written, AnalogEdits.Scale()).let { atRaw(it, "data")?.get("scale") })

        val log = AnalogEdits.withScale(gauge(), AnalogEdits.Scale(type = "log"))
        assertEquals("log", at(log, "data.scale.type")?.content)

        val added = AnalogEdits.addBreakpoint(log, AnalogEdits.ScaleBreakpoint(10.0, 0.0))
        assertEquals(1, AnalogEdits.facts(added).scale.breakpoints.size)
        assertEquals("log", AnalogEdits.facts(added).scale.type)
        val updated = AnalogEdits.updateBreakpoint(added, 0, AnalogEdits.ScaleBreakpoint(20.0, 0.5))
        assertEquals(AnalogEdits.ScaleBreakpoint(20.0, 0.5), AnalogEdits.facts(updated).scale.breakpoints.single())
        assertEquals(updated, AnalogEdits.updateBreakpoint(updated, 9, AnalogEdits.ScaleBreakpoint(1.0, 0.1)))
        val removed = AnalogEdits.removeBreakpoint(updated, 0)
        assertTrue(AnalogEdits.facts(removed).scale.breakpoints.isEmpty())
        assertEquals("log", AnalogEdits.facts(removed).scale.type)
        assertEquals(updated, AnalogEdits.removeBreakpoint(updated, 5))

        val onlyPoints = AnalogEdits.withScale(
            gauge(),
            AnalogEdits.Scale(breakpoints = listOf(AnalogEdits.ScaleBreakpoint(0.0, 0.0))),
        )
        val emptied = AnalogEdits.removeBreakpoint(onlyPoints, 0)
        assertNull(atRaw(emptied, "data")?.get("scale"), "an emptied scale leaves no data.scale shell")
        assertEquals("RPM", at(emptied, "data.channel")?.content)
    }

    @Test
    fun `scale validation covers linear log custom monotonicity endpoints and list bounds`() {
        val linearGauge = gauge()
        val positiveGauge = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":1,"max":100}},"renderer":{"id":"analog-dial"}}""",
        )
        fun custom(vararg points: Pair<Double, Double>) = AnalogEdits.Scale(
            type = "custom",
            breakpoints = points.map { AnalogEdits.ScaleBreakpoint(it.first, it.second) },
        )
        val cases = listOf(
            (AnalogEdits.Scale(type = "sqrt") to linearGauge) to "data.scale.type",
            (AnalogEdits.Scale(type = "log") to linearGauge) to "data.scale",
            (AnalogEdits.Scale(type = "log") to positiveGauge) to null,
            (AnalogEdits.Scale(type = "linear", breakpoints = listOf(AnalogEdits.ScaleBreakpoint(0.0, 0.0), AnalogEdits.ScaleBreakpoint(1.0, 1.0))) to linearGauge) to "data.scale.breakpoints",
            (custom(0.0 to 0.0) to linearGauge) to "data.scale.breakpoints",
            (custom(0.0 to 0.0, 10.0 to 1.0, 20.0 to 0.5) to linearGauge) to "data.scale.breakpoints",
            (custom(0.0 to 0.1, 10.0 to 1.0) to linearGauge) to "data.scale.breakpoints",
            (custom(0.0 to 0.0, 10.0 to 0.9) to linearGauge) to "data.scale.breakpoints",
            (custom(0.0 to 0.0, 10.0 to 10.0, 20.0 to 0.5) to linearGauge) to "data.scale.breakpoints",
            (custom(0.0 to 0.0, 10.0 to 0.5, 5.0 to 1.0) to linearGauge) to "data.scale.breakpoints",
            (custom(0.0 to 0.0, Double.NaN to 1.0) to linearGauge) to "data.scale.breakpoints",
            (custom(*Array(AnalogEdits.MAX_BREAKPOINTS + 1) { index ->
                val pct = index.toDouble() / AnalogEdits.MAX_BREAKPOINTS
                index.toDouble() to pct
            }) to linearGauge) to "data.scale.breakpoints",
        )
        for ((pair, path) in cases) {
            val (scale, on) = pair
            val message = AnalogEdits.scaleProblem(on, scale)
            if (path == null) {
                assertNull(message, "expected valid scale $scale, got $message")
            } else {
                assertTrue(message != null && message.contains(path), "expected $path for $scale, got $message")
            }
        }
        val valid = custom(0.0 to 0.0, 10.0 to 0.5, 20.0 to 1.0)
        assertNull(AnalogEdits.scaleProblem(linearGauge, valid))
        assertNull(AnalogEdits.scaleProblem(linearGauge, AnalogEdits.Scale()))
        assertNull(AnalogEdits.scaleProblem(linearGauge, AnalogEdits.Scale(type = "linear")))
    }

    // -- ticks + track ----------------------------------------------------------

    @Test
    fun `every ticks field writes its locked path reads back and clears`() {
        val cases = listOf(
            Triple("style.ticks.major", "12", AnalogEdits.Ticks(major = 12)),
            Triple("style.ticks.minor_per_major", "4", AnalogEdits.Ticks(minorPerMajor = 4)),
            Triple("style.ticks.length", "0.1", AnalogEdits.Ticks(length = 0.1)),
            Triple("style.ticks.width", "0.02", AnalogEdits.Ticks(width = 0.02)),
            Triple("style.ticks.placement", "outside", AnalogEdits.Ticks(placement = "outside")),
            Triple("style.ticks.skip_small", "false", AnalogEdits.Ticks(skipSmall = false)),
            Triple("style.ticks.major_step", "1000.0", AnalogEdits.Ticks(majorStep = 1000.0)),
            Triple("style.ticks.mid_step", "500.0", AnalogEdits.Ticks(midStep = 500.0)),
            Triple("style.ticks.minor_step", "100.0", AnalogEdits.Ticks(minorStep = 100.0)),
            Triple("style.ticks.mid_per_major", "1", AnalogEdits.Ticks(midPerMajor = 1)),
            Triple("style.ticks.mid_length", "0.08", AnalogEdits.Ticks(midLength = 0.08)),
            Triple("style.ticks.mid_width", "0.015", AnalogEdits.Ticks(midWidth = 0.015)),
            Triple("style.ticks.mid_colour", "#ffffff", AnalogEdits.Ticks(midColour = "#ffffff")),
            Triple("style.ticks.minor_length", "0.05", AnalogEdits.Ticks(minorLength = 0.05)),
            Triple("style.ticks.minor_width", "0.01", AnalogEdits.Ticks(minorWidth = 0.01)),
            Triple("style.ticks.minor_colour", "#aaaaaa", AnalogEdits.Ticks(minorColour = "#aaaaaa")),
            Triple("style.ticks.colour", "#00ff00", AnalogEdits.Ticks(colour = "#00ff00")),
            Triple("style.ticks.shape", "wedge", AnalogEdits.Ticks(shape = "wedge")),
            Triple("style.ticks.radius", "0.94", AnalogEdits.Ticks(radius = 0.94)),
            Triple("style.ticks.zone_colours", "true", AnalogEdits.Ticks(zoneColours = true)),
        )
        for ((path, expected, ticks) in cases) {
            val next = AnalogEdits.withTicks(gauge(), ticks)
            assertEquals(expected, at(next, path)?.content, "$path did not land")
            assertEquals(ticks, AnalogEdits.facts(next).ticks, "$path did not read back")
            val cleared = AnalogEdits.withTicks(next, AnalogEdits.Ticks())
            assertNull(at(cleared, path), "$path stayed as an empty override")
            assertNull(cleared["style"])
        }
    }

    @Test
    fun `every track field writes its locked path reads back and clears`() {
        val cases = listOf(
            Triple("style.track.visible", "true", AnalogEdits.Track(visible = true)),
            Triple("style.track.width", "0.1", AnalogEdits.Track(width = 0.1)),
            Triple("style.track.colour", "#ffffff", AnalogEdits.Track(colour = "#ffffff")),
            Triple("style.track.opacity", "0.5", AnalogEdits.Track(opacity = 0.5)),
            Triple("style.track.radius", "0.9", AnalogEdits.Track(radius = 0.9)),
            Triple("style.track.caps", "round", AnalogEdits.Track(caps = "round")),
        )
        for ((path, expected, track) in cases) {
            val next = AnalogEdits.withTrack(gauge(), track)
            assertEquals(expected, at(next, path)?.content, "$path did not land")
            assertEquals(track, AnalogEdits.facts(next).track, "$path did not read back")
            val cleared = AnalogEdits.withTrack(next, AnalogEdits.Track())
            assertNull(at(cleared, path))
            assertNull(cleared["style"])
        }
    }

    @Test
    fun `ticks and track validation mirror locked enums bounds and colours`() {
        val ticksCases = listOf(
            AnalogEdits.Ticks(major = -1) to "style.ticks.major",
            AnalogEdits.Ticks(major = 121) to "style.ticks.major",
            AnalogEdits.Ticks(minorPerMajor = -1) to "style.ticks.minor_per_major",
            AnalogEdits.Ticks(minorPerMajor = 25) to "style.ticks.minor_per_major",
            AnalogEdits.Ticks(midPerMajor = -1) to "style.ticks.mid_per_major",
            AnalogEdits.Ticks(midPerMajor = 25) to "style.ticks.mid_per_major",
            AnalogEdits.Ticks(majorStep = 0.0) to "style.ticks.major_step",
            AnalogEdits.Ticks(majorStep = Double.NaN) to "style.ticks.major_step",
            AnalogEdits.Ticks(midStep = -1.0) to "style.ticks.mid_step",
            AnalogEdits.Ticks(minorStep = 0.0) to "style.ticks.minor_step",
            AnalogEdits.Ticks(length = 1.1) to "style.ticks.length",
            AnalogEdits.Ticks(width = -0.1) to "style.ticks.width",
            AnalogEdits.Ticks(width = 0.6) to "style.ticks.width",
            AnalogEdits.Ticks(midLength = 1.1) to "style.ticks.mid_length",
            AnalogEdits.Ticks(midWidth = 0.6) to "style.ticks.mid_width",
            AnalogEdits.Ticks(minorLength = 1.1) to "style.ticks.minor_length",
            AnalogEdits.Ticks(minorWidth = 0.6) to "style.ticks.minor_width",
            AnalogEdits.Ticks(midColour = "red") to "style.ticks.mid_colour",
            AnalogEdits.Ticks(minorColour = "red") to "style.ticks.minor_colour",
            AnalogEdits.Ticks(colour = "red") to "style.ticks.colour",
            AnalogEdits.Ticks(placement = "middle") to "style.ticks.placement",
            AnalogEdits.Ticks(shape = "square") to "style.ticks.shape",
            AnalogEdits.Ticks(radius = 1.6) to "style.ticks.radius",
        )
        for ((ticks, path) in ticksCases) {
            val message = AnalogEdits.ticksProblem(ticks)
            assertTrue(message != null && message.contains(path), "expected $path for $ticks, got $message")
        }
        assertNull(
            AnalogEdits.ticksProblem(
                AnalogEdits.Ticks(
                    major = 0, minorPerMajor = 0, length = 0.1, width = 0.02,
                    placement = "inside", skipSmall = true, majorStep = 1000.0,
                    midStep = 500.0, minorStep = 100.0, midPerMajor = 1,
                    midLength = 0.08, midWidth = 0.015, midColour = "#ffffff",
                    minorLength = 0.05, minorWidth = 0.01, minorColour = "#aaaaaa",
                    colour = "#00ff00", shape = "dot", radius = 0.94, zoneColours = true,
                ),
            ),
        )

        val trackCases = listOf(
            AnalogEdits.Track(width = 0.6) to "style.track.width",
            AnalogEdits.Track(colour = "red") to "style.track.colour",
            AnalogEdits.Track(opacity = -0.1) to "style.track.opacity",
            AnalogEdits.Track(opacity = 1.1) to "style.track.opacity",
            AnalogEdits.Track(radius = 1.6) to "style.track.radius",
            AnalogEdits.Track(caps = "square") to "style.track.caps",
        )
        for ((track, path) in trackCases) {
            val message = AnalogEdits.trackProblem(track)
            assertTrue(message != null && message.contains(path), "expected $path for $track, got $message")
        }
        assertNull(
            AnalogEdits.trackProblem(
                AnalogEdits.Track(true, 0.1, "#ffffff", 0.5, 0.9, "round"),
            ),
        )
    }

    @Test
    fun `resetScaleAndTicks clears only scale ticks track and range keys`() {
        val start = gauge(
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
                "ticks": { "major": 10 },
                "track": { "visible": true },
                "range": { "readout": "clamp", "indicator": "label" },
                "palette": { "needle": "#ff0000", "trim": "#333333" }
              }
            }
            """.trimIndent(),
        )
        val next = AnalogEdits.resetScaleAndTicks(start)
        assertNull(atRaw(next, "data")?.get("scale"))
        val style = next["style"]!!.jsonObject
        assertNull(style["ticks"])
        assertNull(style["track"])
        assertNull(style["range"])
        assertEquals("round", at(next, "style.dial.shape")?.content)
        assertEquals("#ff0000", at(next, "style.palette.needle")?.content)
        assertNull(at(next, "style.palette.trim"))
        val facts = AnalogEdits.facts(next)
        assertEquals(AnalogEdits.Scale(), facts.scale)
        assertEquals(AnalogEdits.Ticks(), facts.ticks)
        assertEquals(AnalogEdits.Track(), facts.track)
        assertEquals(AnalogEdits.RangeStyle(), facts.range)
        assertEquals(2.0, facts.behavior.valueScale)
        assertEquals(10.0, facts.behavior.multiplier)
        assertEquals(true, facts.behavior.peakHold)
        assertEquals("rpm", at(next, "data.units")?.content)
        assertEquals("80", at(next, "data.warn")?.content)
        assertEquals("1", at(next, "data.digits")?.content)

        val minimal = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"},"style":{"ticks":{"major":10},"track":{"visible":true},"palette":{"trim":"#333333"}}}""",
        )
        assertNull(AnalogEdits.resetScaleAndTicks(minimal)["style"])
    }

    // -- motion primitives, startup sweep (Spec #190) ---------------------------

    @Test
    fun `motion primitives and refresh rate write read and preserve sibling motion keys`() {
        val start = gauge(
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
            riseScale = 1.2,
            fallScale = 0.7,
            maxSlew = 3.0,
            deadband = 0.02,
            refreshHz = 30.0,
        )
        val next = AnalogEdits.withMotion(start, motion)
        assertEquals("spring", at(next, "motion.model")?.content)
        assertEquals("45.0", at(next, "motion.tau_ms")?.content)
        assertEquals("300.0", at(next, "motion.stiffness")?.content)
        assertEquals("0.9", at(next, "motion.damping_ratio")?.content)
        assertEquals("1.2", at(next, "motion.rise_scale")?.content)
        assertEquals("0.7", at(next, "motion.fall_scale")?.content)
        assertEquals("3.0", at(next, "motion.max_slew")?.content)
        assertEquals("0.02", at(next, "motion.deadband")?.content)
        assertEquals("30.0", at(next, "motion.refresh_hz")?.content)
        assertEquals(motion, AnalogEdits.facts(next).motion)
        assertEquals("analog", at(next, "motion.preset")?.content)
        assertEquals("2.0", at(next, "motion.jitter")?.content)
        assertEquals("1.0", at(next, "motion.elements.zone.jitter")?.content)
        assertEquals("250", at(next, "motion.elements.zone.fade_ms")?.content)

        val cleared = AnalogEdits.withMotion(next, AnalogEdits.Motion())
        assertEquals(AnalogEdits.Motion(), AnalogEdits.facts(cleared).motion)
        assertEquals("analog", at(cleared, "motion.preset")?.content)
        assertEquals("250", at(cleared, "motion.elements.zone.fade_ms")?.content)

        val plain = AnalogEdits.withMotion(gauge(), motion)
        val plainCleared = AnalogEdits.withMotion(plain, AnalogEdits.Motion())
        assertNull(plainCleared["motion"], "an emptied motion leaves no shell behind")
    }

    @Test
    fun `startup sweep presence enables default sweep and clearing removes it`() {
        val explicit = AnalogEdits.Motion(
            startupSweep = AnalogEdits.StartupSweep(durationMs = 800.0, easing = "linear"),
        )
        val written = AnalogEdits.withMotion(gauge(), explicit)
        assertEquals("800.0", at(written, "motion.startup_sweep.duration_ms")?.content)
        assertEquals("linear", at(written, "motion.startup_sweep.easing")?.content)
        assertEquals(explicit, AnalogEdits.facts(written).motion)

        val defaults = AnalogEdits.withMotion(gauge(), AnalogEdits.Motion(startupSweep = AnalogEdits.StartupSweep()))
        assertEquals(
            AnalogEdits.StartupSweep(),
            AnalogEdits.facts(defaults).motion.startupSweep,
            "an empty startup_sweep is present (enabled with defaults)",
        )
        assertTrue(atRaw(defaults, "motion")?.get("startup_sweep") is JsonObject)
        assertNull(AnalogEdits.withMotion(defaults, AnalogEdits.Motion())["motion"])

        assertNull(AnalogEdits.withStartupSweep(defaults, null)["motion"])
        val swept = AnalogEdits.withStartupSweep(gauge(), AnalogEdits.StartupSweep(600.0, "ease_out"))
        assertEquals(600.0, AnalogEdits.facts(swept).motion.startupSweep?.durationMs)
        val rated = AnalogEdits.withRefreshHz(
            AnalogEdits.withMotion(swept, AnalogEdits.Motion(model = "ema")),
            25.0,
        )
        assertEquals(25.0, AnalogEdits.facts(rated).motion.refreshHz)
        assertEquals("ema", AnalogEdits.facts(rated).motion.model)
        assertNull(AnalogEdits.facts(AnalogEdits.withRefreshHz(rated, null)).motion.refreshHz)
        assertEquals("ema", AnalogEdits.facts(AnalogEdits.withRefreshHz(rated, null)).motion.model)
    }

    @Test
    fun `motion validation mirrors the validator bounds and startup sweep rules`() {
        val cases = listOf(
            AnalogEdits.Motion(model = "spline") to "motion.model",
            AnalogEdits.Motion(tauMs = 0.0) to "motion.tau_ms",
            AnalogEdits.Motion(tauMs = Double.NaN) to "motion.tau_ms",
            AnalogEdits.Motion(stiffness = 0.0) to "motion.stiffness",
            AnalogEdits.Motion(dampingRatio = -0.1) to "motion.damping_ratio",
            AnalogEdits.Motion(riseScale = 0.0) to "motion.rise_scale",
            AnalogEdits.Motion(fallScale = 0.0) to "motion.fall_scale",
            AnalogEdits.Motion(maxSlew = 0.0) to "motion.max_slew",
            AnalogEdits.Motion(deadband = -0.1) to "motion.deadband",
            AnalogEdits.Motion(deadband = 0.5) to "motion.deadband",
            AnalogEdits.Motion(refreshHz = 0.5) to "motion.refresh_hz",
            AnalogEdits.Motion(refreshHz = 121.0) to "motion.refresh_hz",
            AnalogEdits.Motion(startupSweep = AnalogEdits.StartupSweep(durationMs = 99.0)) to "motion.startup_sweep.duration_ms",
            AnalogEdits.Motion(startupSweep = AnalogEdits.StartupSweep(durationMs = 10001.0)) to "motion.startup_sweep.duration_ms",
            AnalogEdits.Motion(startupSweep = AnalogEdits.StartupSweep(easing = "bounce")) to "motion.startup_sweep.easing",
        )
        for ((motion, path) in cases) {
            val message = AnalogEdits.motionProblem(motion)
            assertTrue(message != null && message.contains(path), "expected $path for $motion, got $message")
        }
        assertNull(
            AnalogEdits.motionProblem(
                AnalogEdits.Motion(
                    model = "ema", tauMs = 0.001, stiffness = 1.0, dampingRatio = 0.001,
                    riseScale = 0.001, fallScale = 10.0, maxSlew = 0.001, deadband = 0.499,
                    refreshHz = 120.0,
                    startupSweep = AnalogEdits.StartupSweep(durationMs = 100.0, easing = "ease_in_out"),
                ),
            ),
        )
        assertNull(AnalogEdits.motionProblem(AnalogEdits.Motion(startupSweep = AnalogEdits.StartupSweep())))
        assertNull(AnalogEdits.motionProblem(AnalogEdits.Motion(model = "instant", refreshHz = 1.0)))
    }

    @Test
    fun `resetMotionPrimitives keeps preset and threshold motion keys`() {
        val start = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 } },
              "renderer": { "id": "analog-dial" },
              "motion": {
                "preset": "analog", "model": "spring", "tau_ms": 45,
                "max_slew": 3, "deadband": 0.02, "refresh_hz": 30,
                "startup_sweep": { "duration_ms": 800 },
                "elements": { "zone": { "jitter": 1.0, "fade_ms": 250 } }
              }
            }
            """.trimIndent(),
        )
        val next = AnalogEdits.resetMotionPrimitives(start)
        assertEquals(AnalogEdits.Motion(), AnalogEdits.facts(next).motion)
        assertEquals("analog", at(next, "motion.preset")?.content)
        assertEquals("1.0", at(next, "motion.elements.zone.jitter")?.content)
        assertEquals("250", at(next, "motion.elements.zone.fade_ms")?.content)

        val onlyPrimitives = gauge(
            """
            {"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"},"motion":{"model":"ema","startup_sweep":{}}}
            """.trimIndent(),
        )
        assertNull(AnalogEdits.resetMotionPrimitives(onlyPrimitives)["motion"])
    }

    // -- labels (style.labels) --------------------------------------------------

    @Test
    fun `every labels field writes its locked path reads back and clears`() {
        val cases = listOf(
            Triple("style.labels.size", "0.1", AnalogEdits.Labels(size = 0.1)),
            Triple("style.labels.rotation", "15.0", AnalogEdits.Labels(rotation = 15.0)),
            Triple("style.labels.every", "2", AnalogEdits.Labels(every = 2)),
            Triple("style.labels.radius", "0.7", AnalogEdits.Labels(radius = 0.7)),
            Triple("style.labels.colour", "#ffffff", AnalogEdits.Labels(colour = "#ffffff")),
            Triple("style.labels.orientation", "radial", AnalogEdits.Labels(orientation = "radial")),
            Triple("style.labels.digits", "3", AnalogEdits.Labels(digits = 3)),
            Triple("style.labels.zone_colours", "true", AnalogEdits.Labels(zoneColours = true)),
        )
        for ((path, expected, labels) in cases) {
            val next = AnalogEdits.withLabels(gauge(), labels)
            assertEquals(expected, at(next, path)?.content, "$path did not land")
            assertEquals(labels, AnalogEdits.facts(next).labels, "$path did not read back")
            val cleared = AnalogEdits.withLabels(next, AnalogEdits.Labels())
            assertNull(at(cleared, path), "$path stayed as an empty override")
            assertNull(cleared["style"])
        }
        val font = AnalogEdits.FontRef("Dash Sans", 700, true, 0.05)
        val withFont = AnalogEdits.withLabels(gauge(), AnalogEdits.Labels(font = font))
        assertEquals("Dash Sans", at(withFont, "style.labels.font.family")?.content)
        assertEquals("700", at(withFont, "style.labels.font.weight")?.content)
        assertEquals("true", at(withFont, "style.labels.font.italic")?.content)
        assertEquals("0.05", at(withFont, "style.labels.font.tracking")?.content)
        assertEquals(AnalogEdits.Labels(font = font), AnalogEdits.facts(withFont).labels)
        assertNull(at(AnalogEdits.withLabels(withFont, AnalogEdits.Labels()), "style.labels.font.family"))
    }

    @Test
    fun `labels validation mirrors enums bounds colours and font rules`() {
        val cases = listOf(
            AnalogEdits.Labels(every = 0) to "style.labels.every",
            AnalogEdits.Labels(every = -1) to "style.labels.every",
            AnalogEdits.Labels(size = 2.1) to "style.labels.size",
            AnalogEdits.Labels(radius = 1.6) to "style.labels.radius",
            AnalogEdits.Labels(colour = "red") to "style.labels.colour",
            AnalogEdits.Labels(orientation = "diagonal") to "style.labels.orientation",
            AnalogEdits.Labels(digits = -1) to "style.labels.digits",
            AnalogEdits.Labels(digits = 7) to "style.labels.digits",
            AnalogEdits.Labels(rotation = Double.NaN) to "style.labels.rotation",
            AnalogEdits.Labels(rotation = 361.0) to "style.labels.rotation",
            AnalogEdits.Labels(font = AnalogEdits.FontRef(weight = 50)) to "style.labels.font.weight",
            AnalogEdits.Labels(font = AnalogEdits.FontRef(weight = 1000)) to "style.labels.font.weight",
            AnalogEdits.Labels(font = AnalogEdits.FontRef(tracking = Double.POSITIVE_INFINITY)) to "style.labels.font.tracking",
            AnalogEdits.Labels(font = AnalogEdits.FontRef(family = "  ")) to "style.labels.font.family",
        )
        for ((labels, path) in cases) {
            val message = AnalogEdits.labelsProblem(labels)
            assertTrue(message != null && message.contains(path), "expected $path for $labels, got $message")
        }
        assertNull(
            AnalogEdits.labelsProblem(
                AnalogEdits.Labels(
                    font = AnalogEdits.FontRef("Dash Sans", 700, true, 0.05),
                    size = 0.12, rotation = 15.0, every = 100, radius = 0.7,
                    colour = "#ffffff", orientation = "upright", digits = 6, zoneColours = true,
                ),
            ),
        )
    }

    // -- title (style.title) ----------------------------------------------------

    @Test
    fun `every title field writes its locked path reads back and clears`() {
        val cases = listOf(
            Triple("style.title.text", "Engine Speed", AnalogEdits.Title(text = "Engine Speed")),
            Triple("style.title.size", "0.2", AnalogEdits.Title(size = 0.2)),
            Triple("style.title.transform", "as_is", AnalogEdits.Title(transform = "as_is")),
            Triple("style.title.position", "bottom", AnalogEdits.Title(position = "bottom")),
            Triple("style.title.radius", "0.65", AnalogEdits.Title(radius = 0.65)),
        )
        for ((path, expected, title) in cases) {
            val next = AnalogEdits.withTitle(gauge(), title)
            assertEquals(expected, at(next, path)?.content, "$path did not land")
            assertEquals(title, AnalogEdits.facts(next).title, "$path did not read back")
            val cleared = AnalogEdits.withTitle(next, AnalogEdits.Title())
            assertNull(at(cleared, path))
            assertNull(cleared["style"])
        }
        val font = AnalogEdits.FontRef("Dash Sans", 600, false, 0.02)
        val withFont = AnalogEdits.withTitle(gauge(), AnalogEdits.Title(font = font))
        assertEquals("Dash Sans", at(withFont, "style.title.font.family")?.content)
        assertEquals("600", at(withFont, "style.title.font.weight")?.content)
        assertEquals("false", at(withFont, "style.title.font.italic")?.content)
        assertEquals("0.02", at(withFont, "style.title.font.tracking")?.content)
        assertEquals(AnalogEdits.Title(font = font), AnalogEdits.facts(withFont).title)

        val blank = AnalogEdits.withTitle(gauge(), AnalogEdits.Title(text = "   "))
        assertEquals(AnalogEdits.Title(), AnalogEdits.facts(blank).title, "a blank title text is no override")
        assertNull(blank["style"])
    }

    @Test
    fun `title validation mirrors enums bounds colours and accepts blank text`() {
        val cases = listOf(
            AnalogEdits.Title(size = 2.1) to "style.title.size",
            AnalogEdits.Title(radius = 1.6) to "style.title.radius",
            AnalogEdits.Title(transform = "lower") to "style.title.transform",
            AnalogEdits.Title(position = "left") to "style.title.position",
            AnalogEdits.Title(font = AnalogEdits.FontRef(weight = 50)) to "style.title.font.weight",
        )
        for ((title, path) in cases) {
            val message = AnalogEdits.titleProblem(title)
            assertTrue(message != null && message.contains(path), "expected $path for $title, got $message")
        }
        // Blank title text is accepted and clears the override (falls back to the gauge name).
        assertNull(AnalogEdits.titleProblem(AnalogEdits.Title(text = "   ")))
        assertNull(
            AnalogEdits.titleProblem(
                AnalogEdits.Title(
                    text = "Engine Speed",
                    font = AnalogEdits.FontRef("Dash Sans", 700, true, 0.02),
                    size = 0.2, transform = "upper", position = "top", radius = 0.65,
                ),
            ),
        )
        assertNull(AnalogEdits.titleProblem(AnalogEdits.Title()))
    }

    // -- readout (style.readout) ------------------------------------------------

    @Test
    fun `every readout field writes its locked path reads back and clears`() {
        val cases = listOf(
            Triple("style.readout.size", "0.3", AnalogEdits.Readout(size = 0.3)),
            Triple("style.readout.tabular", "true", AnalogEdits.Readout(tabular = true)),
            Triple("style.readout.plate", "true", AnalogEdits.Readout(plate = true)),
            Triple("style.readout.plate_radius", "0.25", AnalogEdits.Readout(plateRadius = 0.25)),
            Triple("style.readout.unit_inline", "false", AnalogEdits.Readout(unitInline = false)),
            Triple("style.readout.align", "right", AnalogEdits.Readout(align = "right")),
            Triple("style.readout.radius", "0.55", AnalogEdits.Readout(radius = 0.55)),
        )
        for ((path, expected, readout) in cases) {
            val next = AnalogEdits.withReadout(gauge(), readout)
            assertEquals(expected, at(next, path)?.content, "$path did not land")
            assertEquals(readout, AnalogEdits.facts(next).readout, "$path did not read back")
            val cleared = AnalogEdits.withReadout(next, AnalogEdits.Readout())
            assertNull(at(cleared, path))
            assertNull(cleared["style"])
        }
        val font = AnalogEdits.FontRef("Mono", 500, true, 0.01)
        val withFont = AnalogEdits.withReadout(gauge(), AnalogEdits.Readout(font = font))
        assertEquals("Mono", at(withFont, "style.readout.font.family")?.content)
        assertEquals("500", at(withFont, "style.readout.font.weight")?.content)
        assertEquals("true", at(withFont, "style.readout.font.italic")?.content)
        assertEquals("0.01", at(withFont, "style.readout.font.tracking")?.content)
        assertEquals(AnalogEdits.Readout(font = font), AnalogEdits.facts(withFont).readout)

        val preserving = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"},"style":{"dial":{"shape":"round"},"readout":{"tabular":true,"plate":true},"title":{"size":0.2}}}""",
        )
        val edited = AnalogEdits.withReadout(preserving, AnalogEdits.Readout(size = 0.4))
        assertEquals("0.4", at(edited, "style.readout.size")?.content)
        assertEquals("round", at(edited, "style.dial.shape")?.content)
        assertEquals("0.2", at(edited, "style.title.size")?.content)
    }

    @Test
    fun `readout validation mirrors enums bounds and colours`() {
        val cases = listOf(
            AnalogEdits.Readout(size = 2.1) to "style.readout.size",
            AnalogEdits.Readout(plateRadius = -0.1) to "style.readout.plate_radius",
            AnalogEdits.Readout(plateRadius = 0.51) to "style.readout.plate_radius",
            AnalogEdits.Readout(radius = 1.6) to "style.readout.radius",
            AnalogEdits.Readout(align = "middle") to "style.readout.align",
            AnalogEdits.Readout(font = AnalogEdits.FontRef(weight = 50)) to "style.readout.font.weight",
        )
        for ((readout, path) in cases) {
            val message = AnalogEdits.readoutProblem(readout)
            assertTrue(message != null && message.contains(path), "expected $path for $readout, got $message")
        }
        assertNull(
            AnalogEdits.readoutProblem(
                AnalogEdits.Readout(
                    font = AnalogEdits.FontRef("Mono", 500, true, 0.01),
                    size = 0.3, tabular = true, plate = true, plateRadius = 0.5,
                    unitInline = true, align = "center", radius = 0.55,
                ),
            ),
        )
    }

    // -- branding (style.branding) ----------------------------------------------

    @Test
    fun `every branding field writes its locked path reads back and clears`() {
        val branding = AnalogEdits.Branding(
            image = "logo",
            x = 0.1,
            y = 0.8,
            width = 0.2,
            opacity = 0.75,
        )
        val next = AnalogEdits.withBranding(gauge(), branding)
        assertEquals("logo", at(next, "style.branding.image")?.content)
        assertEquals("0.1", at(next, "style.branding.x")?.content)
        assertEquals("0.8", at(next, "style.branding.y")?.content)
        assertEquals("0.2", at(next, "style.branding.width")?.content)
        assertEquals("0.75", at(next, "style.branding.opacity")?.content)
        assertEquals(branding, AnalogEdits.facts(next).branding)
        val cleared = AnalogEdits.withBranding(next, AnalogEdits.Branding())
        assertNull(cleared["style"])
        assertEquals(AnalogEdits.Branding(), AnalogEdits.facts(cleared).branding)
    }

    @Test
    fun `branding validation requires its geometry asset and valid ranges`() {
        val withArt = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"},"assets":{"images":[{"id":"logo","kind":"svg","data":"PHN2Zy8+"}]}}""",
        )
        val cases = listOf(
            AnalogEdits.Branding(x = 0.1, y = 0.8, width = 0.2) to "style.branding.image",
            AnalogEdits.Branding(image = "logo", y = 0.8, width = 0.2) to "style.branding.x",
            AnalogEdits.Branding(image = "logo", x = 0.1, width = 0.2) to "style.branding.y",
            AnalogEdits.Branding(image = "logo", x = 0.1, y = 0.8) to "style.branding.width",
            AnalogEdits.Branding(image = "missing", x = 0.1, y = 0.8, width = 0.2) to "style.branding.image",
            AnalogEdits.Branding(image = "logo", x = -0.1, y = 0.8, width = 0.2) to "style.branding.x",
            AnalogEdits.Branding(image = "logo", x = 1.1, y = 0.8, width = 0.2) to "style.branding.x",
            AnalogEdits.Branding(image = "logo", x = 0.1, y = 1.1, width = 0.2) to "style.branding.y",
            AnalogEdits.Branding(image = "logo", x = 0.1, y = 0.8, width = 0.0) to "style.branding.width",
            AnalogEdits.Branding(image = "logo", x = 0.1, y = 0.8, width = 1.1) to "style.branding.width",
            AnalogEdits.Branding(image = "logo", x = 0.1, y = 0.8, width = 0.2, opacity = 1.1) to "style.branding.opacity",
        )
        for ((branding, path) in cases) {
            val message = AnalogEdits.brandingProblem(withArt, branding)
            assertTrue(message != null && message.contains(path), "expected $path for $branding, got $message")
        }
        assertNull(AnalogEdits.brandingProblem(withArt, AnalogEdits.Branding()))
        assertNull(
            AnalogEdits.brandingProblem(
                withArt,
                AnalogEdits.Branding("logo", 0.0, 1.0, 0.2, 0.0),
            ),
        )
    }

    @Test
    fun `branding image helper upserts and prunes the replaced asset`() {
        val first = JsonObject(
            mapOf(
                "id" to JsonPrimitive("logo-1"),
                "kind" to JsonPrimitive("svg"),
                "data" to JsonPrimitive("PHN2Zy8+"),
            ),
        )
        val second = JsonObject(
            mapOf(
                "id" to JsonPrimitive("logo-2"),
                "kind" to JsonPrimitive("svg"),
                "data" to JsonPrimitive("PHN2Zy8+"),
            ),
        )
        val start = AnalogEdits.withBranding(
            gauge(),
            AnalogEdits.Branding(x = 0.1, y = 0.8, width = 0.2),
        )
        val set = AnalogEdits.withBrandingImage(start, first)
        assertEquals("logo-1", at(set, "style.branding.image")?.content)
        assertEquals("0.1", at(set, "style.branding.x")?.content)
        assertTrue("logo-1" in imageIds(set))
        val replaced = AnalogEdits.withBrandingImage(set, second)
        assertTrue("logo-2" in imageIds(replaced))
        assertTrue("logo-1" !in imageIds(replaced))
        val removed = AnalogEdits.withBrandingImage(replaced, null)
        assertNull(at(removed, "style.branding.image"))
        assertTrue("logo-2" !in imageIds(removed))
        assertEquals("0.1", at(removed, "style.branding.x")?.content)
    }

    @Test
    fun `resetLabelsAndText clears its style blocks palette tokens and data numbers only`() {
        val start = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": {
                "channel": "RPM", "units": "rpm", "range": { "min": 0, "max": 100 },
                "warn": 80, "digits": 1, "multiplier": 10, "value_scale": 2,
                "value_offset": 1, "peak_hold": true, "min_hold": true
              },
              "renderer": { "id": "analog-dial" },
              "style": {
                "dial": { "shape": "round" },
                "labels": { "every": 2, "radius": 0.7 },
                "title": { "text": "My Tach", "radius": 0.8 },
                "readout": { "plate": true, "radius": 0.5 },
                "branding": { "image": "logo", "x": 0.1, "y": 0.8, "width": 0.2 },
                "label": { "text": "keep me" },
                "lamp": { "text_only": true },
                "palette": {
                  "label": "#ffffff", "value": "#eeeeee", "plate": "#123123",
                  "needle": "#ff0000", "warn": "#ff8800", "normal": "#00ff00"
                }
              }
            }
            """.trimIndent(),
        )
        val next = AnalogEdits.resetLabelsAndText(start)
        val facts = AnalogEdits.facts(next)
        assertEquals(AnalogEdits.Labels(radius = 0.7), facts.labels, "Geometry-owned label radius stays")
        assertEquals(AnalogEdits.Title(radius = 0.8), facts.title, "Geometry-owned title radius stays")
        assertEquals(AnalogEdits.Readout(radius = 0.5), facts.readout, "Geometry-owned readout radius stays")
        assertNull(facts.branding.image)
        assertNull(facts.branding.width)
        assertNull(at(next, "style.labels.every"))
        assertNull(at(next, "style.title.text"))
        assertNull(at(next, "style.readout.plate"))
        assertEquals("round", at(next, "style.dial.shape")?.content)
        assertEquals("keep me", at(next, "style.label.text")?.content)
        assertEquals("true", at(next, "style.lamp.text_only")?.content)
        val palette = facts.palette
        assertTrue("label" !in palette)
        assertTrue("value" !in palette)
        assertTrue("plate" !in palette)
        assertEquals("#ff0000", palette["needle"])
        assertEquals("#ff8800", palette["warn"])
        assertEquals("#00ff00", palette["normal"])
        assertNull(at(next, "data.multiplier"))
        assertNull(at(next, "data.digits"))
        assertEquals("rpm", at(next, "data.units")?.content)
        assertEquals("RPM", at(next, "data.channel")?.content)
        assertEquals("80", at(next, "data.warn")?.content)
        assertEquals("2", at(next, "data.value_scale")?.content)
        assertEquals("1", at(next, "data.value_offset")?.content)
        assertNull(at(next, "data.multiplier"), "data.multiplier belongs to Labels & text")

        // Style shell pruning when only Labels & text owned tokens remain.
        val minimal = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"digits":2,"multiplier":5},"renderer":{"id":"analog-dial"},"style":{"labels":{"size":0.1},"palette":{"label":"#ffffff","plate":"#111111"}}}""",
        )
        val cleared = AnalogEdits.resetLabelsAndText(minimal)
        assertNull(cleared["style"])
        assertNull(at(cleared, "data.digits"))
        assertNull(at(cleared, "data.multiplier"))
        assertEquals("RPM", at(cleared, "data.channel")?.content)
    }

    @Test
    fun `resetLabelsAndText prunes the branding image asset only when unreferenced`() {
        val start = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 } },
              "renderer": { "id": "analog-dial" },
              "assets": { "images": [
                { "id": "logo", "kind": "svg", "data": "PHN2Zy8+" },
                { "id": "needle-art", "kind": "svg", "data": "PHN2Zy8+" }
              ] },
              "style": {
                "branding": { "image": "logo", "x": 0.1, "y": 0.2, "width": 0.3 },
                "needle": { "image": "needle-art", "shape": "image" }
              }
            }
            """.trimIndent(),
        )
        val next = AnalogEdits.resetLabelsAndText(start)
        assertTrue("logo" !in AnalogEdits.imageIds(next), "unreferenced branding asset is pruned")
        assertTrue("needle-art" in AnalogEdits.imageIds(next), "another referenced asset is preserved")

        val shared = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 } },
              "renderer": { "id": "analog-dial" },
              "assets": { "images": [ { "id": "shared", "kind": "svg", "data": "PHN2Zy8+" } ] },
              "style": {
                "branding": { "image": "shared", "x": 0.1, "y": 0.2, "width": 0.3 },
                "face": { "image": "shared" }
              }
            }
            """.trimIndent(),
        )
        assertTrue("shared" in AnalogEdits.imageIds(AnalogEdits.resetLabelsAndText(shared)))
    }

    // -- zones + markers + telltales (style.zones / style.markers / style.telltales) --

    @Test
    fun `every zones field writes its locked path reads back and clears`() {
        val cases = listOf(
            Triple("style.zones.width", "0.06", AnalogEdits.Zones(width = 0.06)),
            Triple("style.zones.inset", "0.04", AnalogEdits.Zones(inset = 0.04)),
            Triple("style.zones.opacity", "0.7", AnalogEdits.Zones(opacity = 0.7)),
            Triple("style.zones.rounded_caps", "true", AnalogEdits.Zones(roundedCaps = true)),
            Triple("style.zones.normal", "true", AnalogEdits.Zones(normal = true)),
            Triple("style.zones.redline", "true", AnalogEdits.Zones(redline = true)),
            Triple("style.zones.redline_width", "0.07", AnalogEdits.Zones(redlineWidth = 0.07)),
        )
        for ((path, expected, zones) in cases) {
            val next = AnalogEdits.withZones(gauge(), zones)
            assertEquals(expected, at(next, path)?.content, "$path did not land")
            assertEquals(zones, AnalogEdits.facts(next).zones, "$path did not read back")
            val cleared = AnalogEdits.withZones(next, AnalogEdits.Zones())
            assertNull(at(cleared, path))
            assertNull(cleared["style"])
        }
    }

    @Test
    fun `zones validation mirrors locked bounds`() {
        val cases = listOf(
            AnalogEdits.Zones(width = 0.6) to "style.zones.width",
            AnalogEdits.Zones(inset = -0.1) to "style.zones.inset",
            AnalogEdits.Zones(inset = 1.1) to "style.zones.inset",
            AnalogEdits.Zones(opacity = -0.1) to "style.zones.opacity",
            AnalogEdits.Zones(opacity = 1.2) to "style.zones.opacity",
            AnalogEdits.Zones(redlineWidth = 0.6) to "style.zones.redline_width",
            AnalogEdits.Zones(width = Double.NaN) to "style.zones.width",
        )
        for ((zones, path) in cases) {
            val message = AnalogEdits.zonesProblem(zones)
            assertTrue(message != null && message.contains(path), "expected $path for $zones, got $message")
        }
        assertNull(
            AnalogEdits.zonesProblem(
                AnalogEdits.Zones(0.06, 0.0, 1.0, false, true, false, 0.06),
            ),
        )
    }

    @Test
    fun `markers write read clear and list operations preserve sibling blocks`() {
        val fixed = AnalogEdits.Marker(
            value = 6500.0,
            label = "Shift",
            colour = "#ff0000",
            shape = "triangle",
            radius = 0.8,
            width = 0.02,
            opacity = 0.9,
        )
        val input = AnalogEdits.Marker(input = "boost", shape = "dot", radius = 0.7)
        val start = AnalogEdits.withZones(gauge(), AnalogEdits.Zones(width = 0.06))
        val written = AnalogEdits.withMarkers(start, listOf(fixed, input))
        val rawMarkers = (atRaw(written, "style")?.get("markers")) as kotlinx.serialization.json.JsonArray
        val first = rawMarkers[0].jsonObject
        assertEquals("6500.0", first["value"]?.jsonPrimitive?.content)
        assertEquals("Shift", first["label"]?.jsonPrimitive?.content)
        assertEquals("#ff0000", first["colour"]?.jsonPrimitive?.content)
        assertEquals("triangle", first["shape"]?.jsonPrimitive?.content)
        assertEquals("0.8", first["radius"]?.jsonPrimitive?.content)
        assertEquals("0.02", first["width"]?.jsonPrimitive?.content)
        assertEquals("0.9", first["opacity"]?.jsonPrimitive?.content)
        assertEquals("boost", rawMarkers[1].jsonObject["input"]?.jsonPrimitive?.content)
        assertEquals(listOf(fixed, input), AnalogEdits.facts(written).markers)
        assertEquals("0.06", at(written, "style.zones.width")?.content)

        val added = AnalogEdits.addMarker(written, AnalogEdits.Marker(value = 100.0, shape = "line"))
        assertEquals(3, AnalogEdits.facts(added).markers.size)
        val updated = AnalogEdits.updateMarker(added, 1, AnalogEdits.Marker(input = "boost", label = "Bug"))
        assertEquals(AnalogEdits.Marker(input = "boost", label = "Bug"), AnalogEdits.facts(updated).markers[1])
        assertEquals(updated, AnalogEdits.updateMarker(updated, 9, fixed))
        val removed = AnalogEdits.removeMarker(updated, 0)
        assertEquals(2, AnalogEdits.facts(removed).markers.size)
        assertTrue(AnalogEdits.facts(removed).markers.none { it.label == "Shift" })
        assertEquals(removed, AnalogEdits.removeMarker(removed, 9))

        val onlyMarkers = AnalogEdits.withMarkers(gauge(), listOf(fixed))
        val emptied = AnalogEdits.withMarkers(onlyMarkers, emptyList())
        assertNull(emptied["style"], "an emptied markers list leaves no style shell")
    }

    @Test
    fun `marker validation enforces exactly one source existing input and field rules`() {
        val withInputs = gauge(
            """
            {"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},
              "inputs":{"boost":{"channel":"MAP","range":{"min":0,"max":300}},"oil":{"channel":"Oil"}}},
              "renderer":{"id":"analog-dial"}}
            """.trimIndent(),
        )
        assertEquals(setOf("boost", "oil"), AnalogEdits.facts(withInputs).inputs)
        assertEquals(setOf("boost", "oil"), AnalogEdits.inputNames(withInputs))

        val cases = listOf(
            listOf(AnalogEdits.Marker(label = "nothing")) to "style.markers[0]",
            listOf(AnalogEdits.Marker(value = 5.0, input = "boost")) to "style.markers[0]",
            listOf(AnalogEdits.Marker(value = Double.NaN)) to "style.markers[0].value",
            listOf(AnalogEdits.Marker(input = "missing")) to "style.markers[0].input",
            listOf(AnalogEdits.Marker(input = "  ")) to "style.markers[0].input",
            listOf(AnalogEdits.Marker(value = 5.0, shape = "star")) to "style.markers[0].shape",
            listOf(AnalogEdits.Marker(value = 5.0, colour = "red")) to "style.markers[0].colour",
            listOf(AnalogEdits.Marker(value = 5.0, radius = 1.6)) to "style.markers[0].radius",
            listOf(AnalogEdits.Marker(value = 5.0, width = 0.6)) to "style.markers[0].width",
            listOf(AnalogEdits.Marker(value = 5.0, opacity = 1.1)) to "style.markers[0].opacity",
            List(AnalogEdits.MAX_MARKERS + 1) { AnalogEdits.Marker(value = it.toDouble()) } to "style.markers",
        )
        for ((markers, path) in cases) {
            val message = AnalogEdits.markersProblem(withInputs, markers)
            assertTrue(message != null && message.contains(path), "expected $path for $markers, got $message")
        }
        assertNull(
            AnalogEdits.markersProblem(
                withInputs,
                listOf(
                    AnalogEdits.Marker(
                        value = 6500.0, label = "Shift", colour = "#ff0000", shape = "triangle",
                        radius = 0.8, width = 0.02, opacity = 0.9,
                    ),
                    AnalogEdits.Marker(input = "boost", shape = "dot"),
                ),
            ),
        )
        assertNull(AnalogEdits.markersProblem(withInputs, emptyList()))
        assertTrue(
            AnalogEdits.markerProblem(withInputs, AnalogEdits.Marker(label = "nothing"))
                ?.contains("exactly one") == true,
        )
        assertTrue(
            AnalogEdits.markerProblem(withInputs, AnalogEdits.Marker(input = "missing"), 3)
                ?.contains("style.markers[3].input") == true,
        )
    }

    @Test
    fun `every telltales field writes its locked path reads back and clears`() {
        val spec = AnalogEdits.Telltale(
            shape = "triangle",
            colour = "#00ff00",
            size = 0.1,
            radius = 0.8,
            width = 0.02,
            opacity = 0.75,
        )
        val telltales = AnalogEdits.Telltales(peak = spec, min = spec.copy(shape = "dot"))
        val next = AnalogEdits.withTelltales(gauge(), telltales)
        assertEquals("triangle", at(next, "style.telltales.peak.shape")?.content)
        assertEquals("#00ff00", at(next, "style.telltales.peak.colour")?.content)
        assertEquals("0.1", at(next, "style.telltales.peak.size")?.content)
        assertEquals("0.8", at(next, "style.telltales.peak.radius")?.content)
        assertEquals("0.02", at(next, "style.telltales.peak.width")?.content)
        assertEquals("0.75", at(next, "style.telltales.peak.opacity")?.content)
        assertEquals("dot", at(next, "style.telltales.min.shape")?.content)
        assertEquals(telltales, AnalogEdits.facts(next).telltales)

        val peakOnly = AnalogEdits.withTelltales(next, AnalogEdits.Telltales(peak = spec))
        assertNull(atRaw(peakOnly, "style", "telltales")?.get("min"))
        assertEquals(AnalogEdits.Telltales(peak = spec), AnalogEdits.facts(peakOnly).telltales)
        assertNull(AnalogEdits.withTelltales(peakOnly, AnalogEdits.Telltales())["style"])
    }

    @Test
    fun `telltales validation mirrors enums bounds and colours`() {
        val cases = listOf(
            AnalogEdits.Telltales(peak = AnalogEdits.Telltale(shape = "star")) to "style.telltales.peak.shape",
            AnalogEdits.Telltales(peak = AnalogEdits.Telltale(colour = "red")) to "style.telltales.peak.colour",
            AnalogEdits.Telltales(min = AnalogEdits.Telltale(size = 1.1)) to "style.telltales.min.size",
            AnalogEdits.Telltales(min = AnalogEdits.Telltale(radius = -0.1)) to "style.telltales.min.radius",
            AnalogEdits.Telltales(min = AnalogEdits.Telltale(radius = 1.6)) to "style.telltales.min.radius",
            AnalogEdits.Telltales(peak = AnalogEdits.Telltale(width = 0.6)) to "style.telltales.peak.width",
            AnalogEdits.Telltales(min = AnalogEdits.Telltale(opacity = 1.5)) to "style.telltales.min.opacity",
        )
        for ((telltales, path) in cases) {
            val message = AnalogEdits.telltalesProblem(telltales)
            assertTrue(message != null && message.contains(path), "expected $path for $telltales, got $message")
        }
        assertNull(
            AnalogEdits.telltalesProblem(
                AnalogEdits.Telltales(
                    peak = AnalogEdits.Telltale("wedge", "#ffffff", 0.1, 0.8, 0.02, 1.0),
                    min = AnalogEdits.Telltale("line", "#00ff00", 0.05, 0.7, 0.01, 0.0),
                ),
            ),
        )
        assertNull(AnalogEdits.telltalesProblem(AnalogEdits.Telltales()))
        assertNull(AnalogEdits.telltalesProblem(AnalogEdits.Telltales(peak = AnalogEdits.Telltale())))
    }

    @Test
    fun `resetZonesAndMarkers clears only its own blocks toggles and palette normal token`() {
        val start = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": {
                "channel": "RPM", "range": { "min": 0, "max": 100 },
                "low_crit": 5, "low_warn": 10, "warn": 80, "crit": 95,
                "value_scale": 2, "multiplier": 10, "peak_hold": true, "min_hold": true,
                "inputs": { "boost": { "channel": "MAP" } }
              },
              "renderer": { "id": "analog-dial" },
              "style": {
                "dial": { "shape": "round" },
                "zones": { "width": 0.06, "normal": true, "redline": true },
                "markers": [ { "value": 50 } ],
                "telltales": { "peak": { "shape": "dot" } },
                "palette": { "normal": "#00ff00", "warn": "#ff8800", "crit": "#ff0000",
                  "low_warn": "#00aaff", "low_crit": "#0000ff", "needle": "#ffffff" }
              }
            }
            """.trimIndent(),
        )
        val next = AnalogEdits.resetZonesAndMarkers(start)
        val style = next["style"]!!.jsonObject
        assertNull(style["zones"])
        assertNull(style["markers"])
        assertNull(style["telltales"])
        assertEquals("round", at(next, "style.dial.shape")?.content)
        val facts = AnalogEdits.facts(next)
        assertEquals(AnalogEdits.Zones(), facts.zones)
        assertTrue(facts.markers.isEmpty())
        assertEquals(AnalogEdits.Telltales(), facts.telltales)
        assertNull(facts.behavior.peakHold)
        assertNull(facts.behavior.minHold)
        assertEquals(2.0, facts.behavior.valueScale)
        assertEquals(10.0, facts.behavior.multiplier)
        assertTrue("normal" !in facts.palette)
        assertEquals("#ff8800", facts.palette["warn"])
        assertEquals("#ff0000", facts.palette["crit"])
        assertEquals("#00aaff", facts.palette["low_warn"])
        assertEquals("#0000ff", facts.palette["low_crit"])
        assertEquals("80", at(next, "data.warn")?.content)
        assertEquals("95", at(next, "data.crit")?.content)
        assertEquals("5", at(next, "data.low_crit")?.content)
        assertEquals("10", at(next, "data.low_warn")?.content)
        assertTrue("boost" in facts.inputs)

        val minimal = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"peak_hold":true},"renderer":{"id":"analog-dial"},"style":{"zones":{"width":0.06},"palette":{"normal":"#00ff00"}}}""",
        )
        val cleared = AnalogEdits.resetZonesAndMarkers(minimal)
        assertNull(cleared["style"])
        assertNull(at(cleared, "data.peak_hold"))
        assertEquals("RPM", at(cleared, "data.channel")?.content)
    }

    // -- needle + indicator (style.needle / style.indicator) --------------------

    @Test
    fun `every needle field writes its locked path reads back and clears`() {
        val tail = AnalogEdits.NeedleTail(0.15, width = 0.03, taper = 0.4)
        val needle = AnalogEdits.Needle(
            shape = "sword",
            length = 0.9,
            width = 0.05,
            taper = 0.5,
            image = "needle-art",
            glow = 0.4,
            shadow = true,
            hubRadius = 0.12,
            hubFinish = "metallic",
            tail = tail,
        )
        val next = AnalogEdits.withNeedle(gauge(), needle)
        assertEquals("sword", at(next, "style.needle.shape")?.content)
        assertEquals("0.9", at(next, "style.needle.length")?.content)
        assertEquals("0.05", at(next, "style.needle.width")?.content)
        assertEquals("0.5", at(next, "style.needle.taper")?.content)
        assertEquals("needle-art", at(next, "style.needle.image")?.content)
        assertEquals("0.4", at(next, "style.needle.glow")?.content)
        assertEquals("true", at(next, "style.needle.shadow")?.content)
        assertEquals("0.12", at(next, "style.needle.hub_radius")?.content)
        assertEquals("metallic", at(next, "style.needle.hub_finish")?.content)
        assertEquals("0.15", at(next, "style.needle.tail.length")?.content)
        assertEquals("0.03", at(next, "style.needle.tail.width")?.content)
        assertEquals("0.4", at(next, "style.needle.tail.taper")?.content)
        assertEquals(needle, AnalogEdits.facts(next).needle)

        val bareTail = AnalogEdits.Needle(tail = AnalogEdits.NeedleTail(0.1))
        val bareDoc = AnalogEdits.withNeedle(gauge(), bareTail)
        assertEquals(AnalogEdits.NeedleTail(0.1), AnalogEdits.facts(bareDoc).needle.tail)
        assertNull(atRaw(bareDoc, "style", "needle")?.get("tail")?.let { (it as JsonObject)["width"] })

        val cleared = AnalogEdits.withNeedle(next, AnalogEdits.Needle())
        assertNull(cleared["style"])
        assertEquals(AnalogEdits.Needle(), AnalogEdits.facts(cleared).needle)
    }

    @Test
    fun `needle validation mirrors enums bounds and asset references`() {
        val withArt = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"},"assets":{"images":[{"id":"needle-art","kind":"svg","data":"PHN2Zy8+"}]}}""",
        )
        val cases = listOf(
            AnalogEdits.Needle(shape = "plank") to "style.needle.shape",
            AnalogEdits.Needle(length = 0.0) to "style.needle.length",
            AnalogEdits.Needle(width = 0.0) to "style.needle.width",
            AnalogEdits.Needle(taper = -0.1) to "style.needle.taper",
            AnalogEdits.Needle(taper = 1.1) to "style.needle.taper",
            AnalogEdits.Needle(glow = -0.1) to "style.needle.glow",
            AnalogEdits.Needle(glow = 1.1) to "style.needle.glow",
            AnalogEdits.Needle(hubRadius = -0.1) to "style.needle.hub_radius",
            AnalogEdits.Needle(hubFinish = "chrome") to "style.needle.hub_finish",
            AnalogEdits.Needle(image = "missing") to "style.needle.image",
            AnalogEdits.Needle(tail = AnalogEdits.NeedleTail(-0.1)) to "style.needle.tail.length",
            AnalogEdits.Needle(tail = AnalogEdits.NeedleTail(0.1, width = 0.0)) to "style.needle.tail.width",
            AnalogEdits.Needle(tail = AnalogEdits.NeedleTail(0.1, taper = 1.2)) to "style.needle.tail.taper",
        )
        for ((needle, path) in cases) {
            val message = AnalogEdits.needleProblem(withArt, needle)
            assertTrue(message != null && message.contains(path), "expected $path for $needle, got $message")
        }
        assertNull(
            AnalogEdits.needleProblem(
                withArt,
                AnalogEdits.Needle(
                    shape = "image", length = 1.4, width = 0.3, taper = 1.0, image = "needle-art",
                    glow = 1.0, shadow = false, hubRadius = 0.0, hubFinish = "flat",
                    tail = AnalogEdits.NeedleTail(0.0, 0.01, 0.0),
                ),
            ),
        )
        assertNull(AnalogEdits.needleProblem(withArt, AnalogEdits.Needle()))
    }

    @Test
    fun `needle image helper upserts and prunes the replaced asset`() {
        val first = JsonObject(
            mapOf(
                "id" to JsonPrimitive("needle-1"),
                "kind" to JsonPrimitive("svg"),
                "data" to JsonPrimitive("PHN2Zy8+"),
            ),
        )
        val second = JsonObject(
            mapOf(
                "id" to JsonPrimitive("needle-2"),
                "kind" to JsonPrimitive("svg"),
                "data" to JsonPrimitive("PHN2Zy8+"),
            ),
        )
        val start = AnalogEdits.withNeedle(gauge(), AnalogEdits.Needle(length = 0.9))
        val set = AnalogEdits.withNeedleImage(start, first)
        assertEquals("needle-1", at(set, "style.needle.image")?.content)
        assertEquals("image", at(set, "style.needle.shape")?.content, "picking an image seeds the image shape")
        assertEquals("0.9", at(set, "style.needle.length")?.content)
        assertTrue("needle-1" in imageIds(set))
        val replaced = AnalogEdits.withNeedleImage(set, second)
        assertEquals("image", at(replaced, "style.needle.shape")?.content)
        assertTrue("needle-2" in imageIds(replaced))
        assertTrue("needle-1" !in imageIds(replaced))
        val removed = AnalogEdits.withNeedleImage(replaced, null)
        assertNull(at(removed, "style.needle.image"))
        assertNull(at(removed, "style.needle.shape"), "removing the image clears the auto-seeded Image shape")
        assertTrue("needle-2" !in imageIds(removed))
        assertEquals("0.9", at(removed, "style.needle.length")?.content)

        val blade = AnalogEdits.withNeedle(set, AnalogEdits.facts(set).needle.copy(shape = "blade"))
        val removedBlade = AnalogEdits.withNeedleImage(blade, null)
        assertNull(at(removedBlade, "style.needle.image"))
        assertEquals("blade", at(removedBlade, "style.needle.shape")?.content)
    }

    @Test
    fun `marker edits keep unchanged integer number tokens`() {
        val start = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 10000 } },
              "renderer": { "id": "analog-dial" },
              "style": {
                "markers": [
                  { "value": 5000, "label": "Shift", "radius": 1, "width": 0, "opacity": 1 },
                  { "value": 7000, "radius": 1 }
                ]
              }
            }
            """.trimIndent(),
        )
        val marker = AnalogEdits.facts(start).markers.first()
        val updated = AnalogEdits.updateMarker(start, 0, marker.copy(label = "Move"))
        val updatedArray = atRaw(updated, "style")!!["markers"] as kotlinx.serialization.json.JsonArray
        assertEquals("5000", updatedArray[0].jsonObject["value"]?.jsonPrimitive?.content)
        assertEquals("1", updatedArray[0].jsonObject["radius"]?.jsonPrimitive?.content)
        assertEquals("0", updatedArray[0].jsonObject["width"]?.jsonPrimitive?.content)
        assertEquals("1", updatedArray[0].jsonObject["opacity"]?.jsonPrimitive?.content)
        assertEquals("Move", updatedArray[0].jsonObject["label"]?.jsonPrimitive?.content)
        assertEquals("7000", updatedArray[1].jsonObject["value"]?.jsonPrimitive?.content)

        val added = AnalogEdits.addMarker(updated, AnalogEdits.Marker(value = 8000.0))
        val addedArray = atRaw(added, "style")!!["markers"] as kotlinx.serialization.json.JsonArray
        assertEquals(3, addedArray.size)
        assertEquals("5000", addedArray[0].jsonObject["value"]?.jsonPrimitive?.content)
        assertEquals("7000", addedArray[1].jsonObject["value"]?.jsonPrimitive?.content)
        assertEquals("8000.0", addedArray[2].jsonObject["value"]?.jsonPrimitive?.content)

        val removed = AnalogEdits.removeMarker(added, 2)
        val removedArray = atRaw(removed, "style")!!["markers"] as kotlinx.serialization.json.JsonArray
        assertEquals(2, removedArray.size)
        assertEquals("5000", removedArray[0].jsonObject["value"]?.jsonPrimitive?.content)
        assertEquals("7000", removedArray[1].jsonObject["value"]?.jsonPrimitive?.content)

        val removedMiddle = AnalogEdits.removeMarker(added, 1)
        val removedMiddleArray =
            atRaw(removedMiddle, "style")!!["markers"] as kotlinx.serialization.json.JsonArray
        assertEquals("5000", removedMiddleArray[0].jsonObject["value"]?.jsonPrimitive?.content)
        assertEquals("8000.0", removedMiddleArray[1].jsonObject["value"]?.jsonPrimitive?.content)
    }

    @Test
    fun `every indicator field writes its locked path reads back and clears`() {
        val indicator = AnalogEdits.Indicator(
            type = "segments",
            arcFill = AnalogEdits.ArcFill(0.1, 0.04, "round", "#ff0000"),
            orbit = AnalogEdits.Orbit(0.8, "triangle", 0.05, "#00ff00"),
            segments = AnalogEdits.Segments(24, 0.2, 90.0, true, 0.05, 0.85, "#ffffff", "#222222"),
        )
        val next = AnalogEdits.withIndicator(gauge(), indicator)
        assertEquals("segments", at(next, "style.indicator.type")?.content)
        assertEquals("0.1", at(next, "style.indicator.arc_fill.width")?.content)
        assertEquals("0.04", at(next, "style.indicator.arc_fill.inset")?.content)
        assertEquals("round", at(next, "style.indicator.arc_fill.caps")?.content)
        assertEquals("#ff0000", at(next, "style.indicator.arc_fill.colour")?.content)
        assertEquals("0.8", at(next, "style.indicator.orbit.radius")?.content)
        assertEquals("triangle", at(next, "style.indicator.orbit.shape")?.content)
        assertEquals("0.05", at(next, "style.indicator.orbit.size")?.content)
        assertEquals("#00ff00", at(next, "style.indicator.orbit.colour")?.content)
        assertEquals("24", at(next, "style.indicator.segments.count")?.content)
        assertEquals("0.2", at(next, "style.indicator.segments.gap")?.content)
        assertEquals("90.0", at(next, "style.indicator.segments.start_deg")?.content)
        assertEquals("true", at(next, "style.indicator.segments.symmetric")?.content)
        assertEquals("0.05", at(next, "style.indicator.segments.width")?.content)
        assertEquals("0.85", at(next, "style.indicator.segments.radius")?.content)
        assertEquals("#ffffff", at(next, "style.indicator.segments.lit_colour")?.content)
        assertEquals("#222222", at(next, "style.indicator.segments.unlit_colour")?.content)
        assertEquals(indicator, AnalogEdits.facts(next).indicator)

        val orbitOnly = AnalogEdits.withIndicator(
            next,
            AnalogEdits.Indicator(type = "orbit", orbit = AnalogEdits.Orbit(radius = 0.8)),
        )
        assertEquals("orbit", at(orbitOnly, "style.indicator.type")?.content)
        assertNull(atRaw(orbitOnly, "style", "indicator")?.get("arc_fill"))
        assertNull(atRaw(orbitOnly, "style", "indicator")?.get("segments"))

        val typeOnly = AnalogEdits.withIndicator(gauge(), AnalogEdits.Indicator(type = "needle"))
        assertEquals(AnalogEdits.Indicator(type = "needle"), AnalogEdits.facts(typeOnly).indicator)
        val cleared = AnalogEdits.withIndicator(next, AnalogEdits.Indicator())
        assertNull(cleared["style"])
        assertEquals(AnalogEdits.Indicator(), AnalogEdits.facts(cleared).indicator)
    }

    @Test
    fun `indicator validation mirrors enums bounds and colours`() {
        val cases = listOf(
            AnalogEdits.Indicator(type = "spinner") to "style.indicator.type",
            AnalogEdits.Indicator(arcFill = AnalogEdits.ArcFill(width = 0.6)) to "style.indicator.arc_fill.width",
            AnalogEdits.Indicator(arcFill = AnalogEdits.ArcFill(inset = -0.1)) to "style.indicator.arc_fill.inset",
            AnalogEdits.Indicator(arcFill = AnalogEdits.ArcFill(caps = "square")) to "style.indicator.arc_fill.caps",
            AnalogEdits.Indicator(arcFill = AnalogEdits.ArcFill(colour = "red")) to "style.indicator.arc_fill.colour",
            AnalogEdits.Indicator(orbit = AnalogEdits.Orbit(radius = 1.6)) to "style.indicator.orbit.radius",
            AnalogEdits.Indicator(orbit = AnalogEdits.Orbit(shape = "star")) to "style.indicator.orbit.shape",
            AnalogEdits.Indicator(orbit = AnalogEdits.Orbit(size = 0.6)) to "style.indicator.orbit.size",
            AnalogEdits.Indicator(orbit = AnalogEdits.Orbit(colour = "red")) to "style.indicator.orbit.colour",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(count = 0)) to "style.indicator.segments.count",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(count = AnalogEdits.MAX_SEGMENTS + 1)) to "style.indicator.segments.count",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(gap = -1.0)) to "style.indicator.segments.gap",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(gap = 1.5)) to "style.indicator.segments.gap",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(startDeg = 361.0)) to "style.indicator.segments.start_deg",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(width = 0.6)) to "style.indicator.segments.width",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(radius = 1.6)) to "style.indicator.segments.radius",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(litColour = "red")) to "style.indicator.segments.lit_colour",
            AnalogEdits.Indicator(segments = AnalogEdits.Segments(unlitColour = "red")) to "style.indicator.segments.unlit_colour",
        )
        for ((indicator, path) in cases) {
            val message = AnalogEdits.indicatorProblem(indicator)
            assertTrue(message != null && message.contains(path), "expected $path for $indicator, got $message")
        }
        assertNull(
            AnalogEdits.indicatorProblem(
                AnalogEdits.Indicator(
                    type = "segments",
                    arcFill = AnalogEdits.ArcFill(0.1, 0.0, "butt", "#ff0000"),
                    orbit = AnalogEdits.Orbit(0.8, "line", 0.05, "#00ff00"),
                    segments = AnalogEdits.Segments(360, 0.0, 0.0, false, 0.05, 0.85, "#ffffff", "#222222"),
                ),
            ),
        )
        assertNull(AnalogEdits.indicatorProblem(AnalogEdits.Indicator()))
    }

    @Test
    fun `resetNeedleAndIndicator clears only needle indicator and their palette tokens`() {
        val start = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 }, "warn": 80 },
              "renderer": { "id": "analog-dial" },
              "assets": { "images": [ { "id": "needle-art", "kind": "svg", "data": "PHN2Zy8+" } ] },
              "style": {
                "dial": { "shape": "round" },
                "needle": { "shape": "image", "image": "needle-art", "glow": 0.5 },
                "indicator": { "type": "arc_fill" },
                "palette": { "needle": "#ffffff", "hub": "#aaaaaa", "glow": "#dddddd",
                  "trim": "#333333", "warn": "#ff8800" }
              }
            }
            """.trimIndent(),
        )
        val next = AnalogEdits.resetNeedleAndIndicator(start)
        val style = next["style"]!!.jsonObject
        assertNull(style["needle"])
        assertNull(style["indicator"])
        assertEquals("round", at(next, "style.dial.shape")?.content)
        val facts = AnalogEdits.facts(next)
        assertTrue("needle" !in facts.palette)
        assertTrue("hub" !in facts.palette)
        assertTrue("glow" !in facts.palette)
        assertEquals("#333333", facts.palette["trim"])
        assertEquals("#ff8800", facts.palette["warn"])
        assertTrue("needle-art" !in imageIds(next), "unreferenced needle image asset is pruned")

        val sharedStart = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 } },
              "renderer": { "id": "analog-dial" },
              "assets": { "images": [
                { "id": "needle-art", "kind": "svg", "data": "PHN2Zy8+" },
                { "id": "logo", "kind": "svg", "data": "PHN2Zy8+" }
              ] },
              "style": {
                "needle": { "shape": "image", "image": "needle-art" },
                "branding": { "image": "logo", "x": 0.1, "y": 0.2, "width": 0.3 }
              }
            }
            """.trimIndent(),
        )
        val shared = AnalogEdits.resetNeedleAndIndicator(sharedStart)
        assertTrue("needle-art" !in imageIds(shared))
        assertTrue("logo" in imageIds(shared), "another referenced asset is preserved")

        val sharedRef = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": { "channel": "RPM", "range": { "min": 0, "max": 100 } },
              "renderer": { "id": "analog-dial" },
              "assets": { "images": [ { "id": "shared", "kind": "svg", "data": "PHN2Zy8+" } ] },
              "style": {
                "needle": { "shape": "image", "image": "shared" },
                "face": { "image": "shared" }
              }
            }
            """.trimIndent(),
        )
        assertTrue("shared" in AnalogEdits.imageIds(AnalogEdits.resetNeedleAndIndicator(sharedRef)))

        val minimal = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"},"style":{"needle":{"length":0.8},"palette":{"needle":"#ffffff"}}}""",
        )
        assertNull(AnalogEdits.resetNeedleAndIndicator(minimal)["style"])
    }

    // -- aggregate, round-trip and GaugeEdits.Facts integration ----------------

    @Test
    fun `a combined analog document round-trips through facts and serialization`() {
        var doc = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100},"warn":80},"renderer":{"id":"analog-dial"},"assets":{"images":[{"id":"art","kind":"svg","data":"PHN2Zy8+"}]}}""",
        )
        doc = AnalogEdits.withDial(doc, AnalogEdits.Dial(shape = "partial", faceDeg = 240.0, startDeg = 120.0, sweepDeg = 240.0, counterClockwise = true, centerX = 0.05, centerY = -0.05, margin = 0.02))
        doc = AnalogEdits.withFace(doc, AnalogEdits.Face("image", 0.3, 0.02, "art", "cover", "top_left", listOf(AnalogEdits.InsetRing(0.1, 0.02, "#ffffff", 0.5))))
        doc = AnalogEdits.withBezel(doc, AnalogEdits.Bezel("double", "beveled", "brushed", 0.08, true, AnalogEdits.InnerRing(0.02, "#ffffff", 0.01)))
        doc = AnalogEdits.withPaletteToken(doc, "bezel", "#888888")
        doc = AnalogEdits.withPaletteToken(doc, "bezel_accent", "#999999")
        doc = AnalogEdits.withPaletteToken(doc, "normal", "#00ff00")
        doc = AnalogEdits.withEffects(doc, AnalogEdits.Effects(0.5, true, true, true, false, 0.3))
        doc = AnalogEdits.withStale(doc, AnalogEdits.Stale(0.6, false, "NO LINK", "#ffffff"))
        doc = AnalogEdits.withRangeStyle(doc, AnalogEdits.RangeStyle("clamp", "marker", "#ff0000", "#0000ff"))
        doc = AnalogEdits.withBehavior(doc, AnalogEdits.Behavior(2.0, -5.0, 10.0, true, true))
        doc = AnalogEdits.withScale(doc, AnalogEdits.Scale("custom", listOf(AnalogEdits.ScaleBreakpoint(0.0, 0.0), AnalogEdits.ScaleBreakpoint(50.0, 0.5), AnalogEdits.ScaleBreakpoint(100.0, 1.0))))
        doc = AnalogEdits.withTicks(doc, AnalogEdits.Ticks(11, 4, 0.1, 0.02, "outside", true, 1000.0, 500.0, 100.0, 1, 0.08, 0.015, "#ffffff", 0.05, 0.01, "#aaaaaa", "#00ff00", "wedge", 0.94, true))
        doc = AnalogEdits.withTrack(doc, AnalogEdits.Track(true, 0.1, "#ffffff", 0.4, 0.9, "round"))
        doc = AnalogEdits.withLabels(doc, AnalogEdits.Labels(AnalogEdits.FontRef("Mono", 600, true, 0.02), 0.1, 15.0, 2, 0.7, "#ffffff", "radial", 2, true))
        doc = AnalogEdits.withTitle(doc, AnalogEdits.Title("Engine Speed", AnalogEdits.FontRef("Mono", 700, false, 0.0), 0.2, "as_is", "top", 0.65))
        doc = AnalogEdits.withReadout(doc, AnalogEdits.Readout(AnalogEdits.FontRef("Mono", 500, false, 0.0), 0.3, true, true, 0.25, false, "center", 0.55))
        doc = AnalogEdits.withBranding(doc, AnalogEdits.Branding("art", 0.1, 0.8, 0.2, 0.75))
        doc = AnalogEdits.withZones(doc, AnalogEdits.Zones(0.06, 0.04, 0.7, true, true, true, 0.07))
        doc = AnalogEdits.withMarkers(doc, listOf(AnalogEdits.Marker(value = 6500.0, label = "Shift", colour = "#ff0000", shape = "triangle", radius = 0.8, width = 0.02, opacity = 0.9)))
        doc = AnalogEdits.withTelltales(doc, AnalogEdits.Telltales(AnalogEdits.Telltale("wedge", "#ffffff", 0.1, 0.8, 0.02, 1.0), AnalogEdits.Telltale("dot", "#00ff00")))
        doc = AnalogEdits.withNeedle(doc, AnalogEdits.Needle("image", 0.9, 0.05, 0.5, "art", 0.4, true, 0.12, "metallic", AnalogEdits.NeedleTail(0.15, 0.03, 0.4)))
        doc = AnalogEdits.withIndicator(doc, AnalogEdits.Indicator("segments", AnalogEdits.ArcFill(0.1, 0.04, "round", "#ff0000"), AnalogEdits.Orbit(0.8, "triangle", 0.05, "#00ff00"), AnalogEdits.Segments(24, 0.2, 90.0, true, 0.05, 0.85, "#ffffff", "#222222")))
        doc = AnalogEdits.withMotion(doc, AnalogEdits.Motion("spring", 45.0, 300.0, 0.9, 1.2, 0.7, 3.0, 0.02, 30.0, AnalogEdits.StartupSweep(800.0, "ease_in_out")))

        val facts = AnalogEdits.facts(doc)
        val reparsed = Json.parseToJsonElement(doc.toString()).jsonObject
        assertEquals(facts, AnalogEdits.facts(reparsed), "facts must survive a JSON round-trip")
        assertEquals(doc, reparsed, "writing must never mutate the input document")
        assertNull(AnalogEdits.analogProblem(doc), "a fully valid analog document has no problems")
        assertEquals(facts, GaugeEdits.facts(doc).analog, "GaugeEdits.Facts carries the analog read model")
        assertEquals(setOf("art"), AnalogEdits.imageIds(doc))
    }

    @Test
    fun `malformed list entries and partial blocks are tolerated without throwing`() {
        val doc = gauge(
            """
            {
              "schema_version": 2, "id": "g", "name": "G",
              "data": {
                "channel": "RPM", "range": { "min": 0, "max": 100 },
                "inputs": { "boost": { "channel": "MAP" }, "bad": 3 }
              },
              "renderer": { "id": "analog-dial" },
              "style": {
                "face": { "material": "brushed", "inset_rings": [ 3, { "inset": 0.1 }, { "inset": 0.2, "width": 0.03 } ] },
                "markers": [ "oops", { "value": 10 }, { "input": "boost", "shape": "dot" } ],
                "palette": { "bezel": "#123456", "needle": 5 },
                "telltales": { "peak": { "shape": "wedge" }, "min": "bad" }
              }
            }
            """.trimIndent(),
        )
        val facts = AnalogEdits.facts(doc)
        assertEquals("brushed", facts.face.material)
        assertEquals(listOf(AnalogEdits.InsetRing(0.2, 0.03)), facts.face.insetRings)
        assertEquals(2, facts.markers.size)
        assertEquals(10.0, facts.markers[0].value)
        assertEquals("boost", facts.markers[1].input)
        assertEquals(emptySet(), facts.inputs.minus("boost"))
        assertEquals("#123456", facts.palette["bezel"])
        assertNull(facts.palette["needle"])
        assertEquals(AnalogEdits.Telltale(shape = "wedge"), facts.telltales.peak)
        assertNull(facts.telltales.min)
        assertEquals(emptySet(), AnalogEdits.facts(gauge("""{"data":"not-an-object","style":42}""")).let { it.palette.keys })
    }

    @Test
    fun `analogProblem reports path-bearing problems from a document`() {
        assertNull(AnalogEdits.analogProblem(gauge()))
        val badDial = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"},"style":{"dial":{"shape":"hexagon"}}}""",
        )
        assertTrue(AnalogEdits.analogProblem(badDial)?.contains("style.dial.shape") == true)
        val badMarker = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"},"style":{"markers":[{"input":"nope"}]}}""",
        )
        assertTrue(AnalogEdits.analogProblem(badMarker)?.contains("style.markers[0].input") == true)
        val badPalette = gauge(
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"},"style":{"palette":{"normal":"red"}}}""",
        )
        assertTrue(AnalogEdits.analogProblem(badPalette)?.contains("style.palette.normal") == true)
    }

    private fun imageIds(gauge: JsonObject): Set<String> =
        ((gauge["assets"] as? JsonObject)?.get("images") as? kotlinx.serialization.json.JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull }
            ?.toSet()
            .orEmpty()

    private companion object {
        const val BASE =
            """{"schema_version":2,"id":"g","name":"G","data":{"channel":"RPM","range":{"min":0,"max":100}},"renderer":{"id":"analog-dial"}}"""
    }
}
