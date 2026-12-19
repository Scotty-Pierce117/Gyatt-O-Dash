package dev.gyattodash.decoder

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test as JupiterTest

/** Pure per-orientation layout math (Spec #112, Ticket B / issue #114). */
class OrientationLayoutsTest {

    private fun near(expected: Double, actual: Double, tolerance: Double = 1e-5) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "expected $expected but was $actual",
        )
    }

    private fun rect(x: Double, y: Double, w: Double, h: Double): JsonObject =
        OrientationLayouts.rectJson(x, y, w, h)

    private fun numbers(rect: JsonObject): List<Double> = listOf("x", "y", "w", "h").map {
        rect[it]!!.jsonPrimitive.doubleOrNull!!
    }

    private fun dash(vararg items: Pair<String, JsonObject>): JsonObject = JsonObject(
        mapOf(
            "name" to JsonPrimitive("Dash"),
            "pages" to JsonArray(
                listOf(
                    JsonObject(
                        mapOf(
                            "id" to JsonPrimitive("page-main"),
                            "items" to JsonArray(
                                items.map { (ref, layout) ->
                                    JsonObject(
                                        mapOf(
                                            "gauge_ref" to JsonPrimitive(ref),
                                            "layout" to layout,
                                            "z" to JsonPrimitive(1),
                                        ),
                                    )
                                },
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    // -- recorded-orientation ownership ----------------------------------------

    @Test
    fun `an explicit recorded hint owns the document layout regardless of frame shape`() {
        assertEquals(
            OrientationLayouts.LANDSCAPE,
            OrientationLayouts.documentOrientation("landscape", Frames.PORTRAIT),
        )
        assertEquals(
            OrientationLayouts.PORTRAIT,
            OrientationLayouts.documentOrientation("portrait", Frames.LANDSCAPE),
        )
        assertEquals(
            OrientationLayouts.LANDSCAPE,
            OrientationLayouts.documentOrientation(" Landscape ", 0.5),
        )
    }

    @Test
    fun `a sensor or missing hint takes its orientation from the document frame shape`() {
        assertEquals(
            OrientationLayouts.LANDSCAPE,
            OrientationLayouts.documentOrientation("sensor", 19.5 / 9.0),
        )
        assertEquals(
            OrientationLayouts.LANDSCAPE,
            OrientationLayouts.documentOrientation(null, 16.0 / 9.0),
        )
        assertEquals(
            OrientationLayouts.LANDSCAPE,
            OrientationLayouts.documentOrientation("sensor", 1.0),
        )
        assertEquals(
            OrientationLayouts.PORTRAIT,
            OrientationLayouts.documentOrientation("sensor", 9.0 / 19.5),
        )
        assertEquals(
            OrientationLayouts.PORTRAIT,
            OrientationLayouts.documentOrientation("", 0.75),
        )
    }

    @Test
    fun `a missing document frame defaults to landscape`() {
        assertEquals(
            OrientationLayouts.LANDSCAPE,
            OrientationLayouts.documentOrientation(null, 0.0),
        )
        assertEquals(
            OrientationLayouts.LANDSCAPE,
            OrientationLayouts.documentOrientation("sensor", Double.NaN),
        )
    }

    @Test
    fun `the other orientation flips portrait and landscape`() {
        assertEquals(OrientationLayouts.PORTRAIT, OrientationLayouts.other("landscape"))
        assertEquals(OrientationLayouts.LANDSCAPE, OrientationLayouts.other("portrait"))
        assertEquals(OrientationLayouts.LANDSCAPE, OrientationLayouts.other(" PORTRAIT "))
    }

    // -- reciprocal and fit-copy seed ------------------------------------------

    @Test
    fun `the reciprocal frame swaps the reference panel shape both ways`() {
        near(9.0 / 19.5, OrientationLayouts.reciprocal(19.5 / 9.0), 1e-12)
        near(19.5 / 9.0, OrientationLayouts.reciprocal(9.0 / 19.5), 1e-12)
        near(1.0, OrientationLayouts.reciprocal(1.0), 1e-12)
        // Unusable baselines fall back to the reference landscape panel.
        near(9.0 / 19.5, OrientationLayouts.reciprocal(0.0), 1e-12)
        near(9.0 / 19.5, OrientationLayouts.reciprocal(Double.NaN), 1e-12)
    }

    @Test
    fun `19 point 5 by 9 into its reciprocal leaves a centred horizontal strip`() {
        val map = OrientationLayouts.fitMap(19.5 / 9.0, 9.0 / 19.5)
        near(0.0, map.x, 1e-12)
        near(1.0, map.scaleX, 1e-12)
        near(81.0 / 380.25, map.scaleY, 1e-12)
        near((1.0 - 81.0 / 380.25) / 2.0, map.y, 1e-12)

        val copied = OrientationLayouts.fitCopyRect(
            rect(0.2, 0.1, 0.4, 0.2),
            19.5 / 9.0,
            9.0 / 19.5,
        )
        val (x, y, w, h) = numbers(copied)
        near(0.2, x, 1e-6)
        near(map.y + 0.1 * map.scaleY, y, 1e-6)
        near(0.4, w, 1e-6)
        near(0.2 * map.scaleY, h, 1e-6)
        // Gauge pixel shape preserved: (w/h) * frame aspect is unchanged.
        near(
            (0.4 / 0.2) * (19.5 / 9.0),
            (w / h) * (9.0 / 19.5),
            1e-5,
        )
        // A full-page rect becomes the centred strip itself.
        val full = OrientationLayouts.fitCopyRect(rect(0.0, 0.0, 1.0, 1.0), 19.5 / 9.0, 9.0 / 19.5)
        val (fx, fy, fw, fh) = numbers(full)
        near(0.0, fx, 1e-6)
        near(map.y, fy, 1e-6)
        near(1.0, fw, 1e-6)
        near(map.scaleY, fh, 1e-6)
    }

    @Test
    fun `16 by 9 into its reciprocal maps uniformly and preserves shape`() {
        val map = OrientationLayouts.fitMap(16.0 / 9.0, 9.0 / 16.0)
        near(1.0, map.scaleX, 1e-12)
        near(81.0 / 256.0, map.scaleY, 1e-12)
        near(0.0, map.x, 1e-12)
        near((1.0 - 81.0 / 256.0) / 2.0, map.y, 1e-12)
        val copied = OrientationLayouts.fitCopyRect(rect(0.1, 0.2, 0.3, 0.4), 16.0 / 9.0, 9.0 / 16.0)
        val (x, y, w, h) = numbers(copied)
        near(0.1, x, 1e-6)
        near(map.y + 0.2 * map.scaleY, y, 1e-6)
        near(0.3, w, 1e-6)
        near(0.4 * map.scaleY, h, 1e-6)
        near((0.3 / 0.4) * (16.0 / 9.0), (w / h) * (9.0 / 16.0), 1e-5)
    }

    @Test
    fun `4 by 3 into its reciprocal maps uniformly and preserves shape`() {
        val map = OrientationLayouts.fitMap(4.0 / 3.0, 3.0 / 4.0)
        near(1.0, map.scaleX, 1e-12)
        near(9.0 / 16.0, map.scaleY, 1e-12)
        near((1.0 - 9.0 / 16.0) / 2.0, map.y, 1e-12)
        val copied = OrientationLayouts.fitCopyRect(rect(0.25, 0.25, 0.5, 0.5), 4.0 / 3.0, 3.0 / 4.0)
        val (x, y, w, h) = numbers(copied)
        near(0.25, x, 1e-6)
        near(map.y + 0.25 * 9.0 / 16.0, y, 1e-6)
        near(0.5, w, 1e-6)
        near(0.5 * 9.0 / 16.0, h, 1e-6)
        near((0.5 / 0.5) * (4.0 / 3.0), (w / h) * (3.0 / 4.0), 1e-5)
    }

    @Test
    fun `a square frame maps to itself`() {
        val map = OrientationLayouts.fitMap(1.0, 1.0)
        near(0.0, map.x, 1e-12)
        near(0.0, map.y, 1e-12)
        near(1.0, map.scaleX, 1e-12)
        near(1.0, map.scaleY, 1e-12)
        val copied = OrientationLayouts.fitCopyRect(rect(0.3, 0.4, 0.2, 0.1), 1.0, 1.0)
        val (x, y, w, h) = numbers(copied)
        near(0.3, x, 1e-6)
        near(0.4, y, 1e-6)
        near(0.2, w, 1e-6)
        near(0.1, h, 1e-6)
    }

    @Test
    fun `a portrait-authored baseline seeds its landscape alternate into a centred vertical strip`() {
        // The document frame is 9:19.5; its reciprocal alternate is 19.5:9.
        val doc = 9.0 / 19.5
        val alt = OrientationLayouts.reciprocal(doc)
        near(19.5 / 9.0, alt, 1e-12)
        val map = OrientationLayouts.fitMap(doc, alt)
        near(81.0 / 380.25, map.scaleX, 1e-12)
        near(1.0, map.scaleY, 1e-12)
        near((1.0 - 81.0 / 380.25) / 2.0, map.x, 1e-12)
        near(0.0, map.y, 1e-12)
        val copied = OrientationLayouts.fitCopyRect(rect(0.1, 0.2, 0.8, 0.2), doc, alt)
        val (x, y, w, h) = numbers(copied)
        near(map.x + 0.1 * map.scaleX, x, 1e-6)
        near(0.2, y, 1e-6)
        near(0.8 * map.scaleX, w, 1e-6)
        near(0.2, h, 1e-6)
        near((0.8 / 0.2) * doc, (w / h) * alt, 1e-5)
    }

    @Test
    fun `seed alternate copies every instance rect and keeps shared fields`() {
        val source = dash(
            "tach" to rect(0.2, 0.1, 0.4, 0.2),
            "boost" to rect(0.1, 0.5, 0.3, 0.3),
        )
        val seeded = OrientationLayouts.seedAlternate(
            source,
            OrientationLayouts.PORTRAIT,
            documentEffectiveAspect = 19.5 / 9.0,
            alternateDefaultAspect = 9.0 / 19.5,
        )
        assertEquals(OrientationLayouts.PORTRAIT, seeded.orientation)
        assertNull(seeded.frameAspect)
        assertEquals(setOf("tach", "boost"), seeded.pages["page-main"]!!.jsonObject.keys)
        val tach = seeded.pages["page-main"]!!.jsonObject["tach"]!!.jsonObject
        val expected = OrientationLayouts.fitCopyRect(rect(0.2, 0.1, 0.4, 0.2), 19.5 / 9.0, 9.0 / 19.5)
        assertEquals(expected, tach)
    }

    // -- resolution -------------------------------------------------------------

    @Test
    fun `the document orientation shows the document layout and its override`() {
        val source = dash("tach" to rect(0.2, 0.1, 0.4, 0.2))
        val normal = OrientationLayouts.resolve(
            source,
            OrientationLayouts.StoredLayouts(),
            OrientationLayouts.LANDSCAPE,
            19.5 / 9.0,
            "landscape",
        )
        assertTrue(normal.isDocumentLayout)
        assertTrue(normal.edited)
        near(19.5 / 9.0, normal.frameAspect, 1e-12)
        near(19.5 / 9.0, normal.frameAspectDefault, 1e-12)
        assertNull(normal.frameAspectOverride)
        assertEquals(source, normal.dash)

        val overridden = OrientationLayouts.resolve(
            source,
            OrientationLayouts.StoredLayouts(documentFrameAspect = 1.0),
            OrientationLayouts.LANDSCAPE,
            19.5 / 9.0,
            "landscape",
        )
        near(1.0, overridden.frameAspect, 1e-12)
        near(19.5 / 9.0, overridden.frameAspectDefault, 1e-12)
        near(1.0, overridden.frameAspectOverride!!, 1e-12)
    }

    @Test
    fun `the unedited alternate is today's fit view of the document layout`() {
        val source = dash("tach" to rect(0.2, 0.1, 0.4, 0.2))
        val resident = OrientationLayouts.resolve(
            source,
            OrientationLayouts.StoredLayouts(),
            OrientationLayouts.LANDSCAPE,
            19.5 / 9.0,
            "portrait",
        )
        assertFalse(resident.isDocumentLayout)
        assertFalse(resident.edited)
        assertEquals(OrientationLayouts.PORTRAIT, resident.layoutOrientation)
        // Fit view: the document frame aspect is what the host maps today.
        near(19.5 / 9.0, resident.frameAspect, 1e-12)
        near(9.0 / 19.5, resident.frameAspectDefault, 1e-12)
        assertNull(resident.frameAspectOverride)
        assertEquals(source, resident.dash)

        // A document override shapes the fit view just as it did before.
        val overridden = OrientationLayouts.resolve(
            source,
            OrientationLayouts.StoredLayouts(documentFrameAspect = 1.0),
            OrientationLayouts.LANDSCAPE,
            19.5 / 9.0,
            "portrait",
        )
        assertFalse(overridden.edited)
        near(1.0, overridden.frameAspect, 1e-12)
        near(9.0 / 19.5, overridden.frameAspectDefault, 1e-12)
    }

    @Test
    fun `a stored alternate shows its own rects, reciprocal frame and override`() {
        val source = dash(
            "tach" to rect(0.2, 0.1, 0.4, 0.2),
            "boost" to rect(0.1, 0.5, 0.3, 0.3),
        )
        val alternate = OrientationLayouts.AlternateLayout(
            orientation = OrientationLayouts.PORTRAIT,
            pages = JsonObject(
                mapOf(
                    "page-main" to JsonObject(
                        mapOf(
                            "tach" to rect(0.05, 0.4, 0.9, 0.15),
                            "boost" to rect(0.5, 0.7, 0.3, 0.2),
                        ),
                    ),
                ),
            ),
        )
        val resolved = OrientationLayouts.resolve(
            source,
            OrientationLayouts.StoredLayouts(alternate = alternate),
            OrientationLayouts.LANDSCAPE,
            19.5 / 9.0,
            "portrait",
        )
        assertFalse(resolved.isDocumentLayout)
        assertTrue(resolved.edited)
        near(9.0 / 19.5, resolved.frameAspect, 1e-12)
        near(9.0 / 19.5, resolved.frameAspectDefault, 1e-12)
        assertNull(resolved.frameAspectOverride)
        val tach = DocumentStore.instanceOf(resolved.dash, "page-main", "tach")!!
        assertEquals(rect(0.05, 0.4, 0.9, 0.15), tach["layout"])
        // Shared fields survive the overlay; the source document is untouched.
        assertEquals("Dash", resolved.dash["name"]!!.jsonPrimitive.content)
        assertEquals(rect(0.2, 0.1, 0.4, 0.2), DocumentStore.instanceOf(source, "page-main", "tach")!!["layout"])

        val overridden = OrientationLayouts.resolve(
            source,
            OrientationLayouts.StoredLayouts(alternate = alternate.copy(frameAspect = 0.75)),
            OrientationLayouts.LANDSCAPE,
            19.5 / 9.0,
            "portrait",
        )
        near(0.75, overridden.frameAspect, 1e-12)
        near(9.0 / 19.5, overridden.frameAspectDefault, 1e-12)
        near(0.75, overridden.frameAspectOverride!!, 1e-12)
    }

    @Test
    fun `a portrait-authored document resolves its landscape alternate`() {
        val source = dash("tach" to rect(0.2, 0.1, 0.4, 0.2))
        val resolved = OrientationLayouts.resolve(
            source,
            OrientationLayouts.StoredLayouts(),
            OrientationLayouts.PORTRAIT,
            9.0 / 19.5,
            "landscape",
        )
        assertFalse(resolved.isDocumentLayout)
        assertFalse(resolved.edited)
        near(9.0 / 19.5, resolved.frameAspect, 1e-12)
        near(19.5 / 9.0, resolved.frameAspectDefault, 1e-12)
        assertEquals(OrientationLayouts.LANDSCAPE, resolved.layoutOrientation)
    }

    @Test
    fun `an instance missing from the alternate pages falls back to its fit-copied rect`() {
        val source = dash(
            "tach" to rect(0.2, 0.1, 0.4, 0.2),
            "boost" to rect(0.1, 0.5, 0.3, 0.3),
        )
        val alternate = OrientationLayouts.AlternateLayout(
            orientation = OrientationLayouts.PORTRAIT,
            pages = JsonObject(
                mapOf("page-main" to JsonObject(mapOf("tach" to rect(0.0, 0.0, 1.0, 0.1)))),
            ),
        )
        val resolved = OrientationLayouts.resolve(
            source,
            OrientationLayouts.StoredLayouts(alternate = alternate),
            OrientationLayouts.LANDSCAPE,
            19.5 / 9.0,
            "portrait",
        )
        val boost = DocumentStore.instanceOf(resolved.dash, "page-main", "boost")!!
        assertEquals(
            OrientationLayouts.fitCopyRect(rect(0.1, 0.5, 0.3, 0.3), 19.5 / 9.0, 9.0 / 19.5),
            boost["layout"],
        )
    }

    @Test
    fun `pruning drops rects for pages or instances the dash no longer carries`() {
        val source = dash("tach" to rect(0.2, 0.1, 0.4, 0.2))
        val pages = JsonObject(
            mapOf(
                "page-main" to JsonObject(
                    mapOf(
                        "tach" to rect(0.1, 0.1, 0.1, 0.1),
                        "ghost" to rect(0.2, 0.2, 0.2, 0.2),
                    ),
                ),
                "gone-page" to JsonObject(mapOf("tach" to rect(0.3, 0.3, 0.3, 0.3))),
            ),
        )
        val pruned = OrientationLayouts.prunePages(pages, source)
        assertEquals(setOf("page-main"), pruned.keys)
        assertEquals(
            setOf("tach"),
            pruned["page-main"]!!.jsonObject.keys,
        )
        assertEquals(rect(0.1, 0.1, 0.1, 0.1), pruned["page-main"]!!.jsonObject["tach"])
    }

    // -- layout file encode/decode ---------------------------------------------

    @Test
    fun `stored layouts round-trip through the layout file text`() {
        val pages = JsonObject(
            mapOf("page-main" to JsonObject(mapOf("tach" to rect(0.1, 0.2, 0.3, 0.4)))),
        )
        val original = OrientationLayouts.StoredLayouts(
            documentFrameAspect = 16.0 / 9.0,
            alternate = OrientationLayouts.AlternateLayout(
                orientation = OrientationLayouts.PORTRAIT,
                pages = pages,
                frameAspect = 0.5,
            ),
        )
        val text = OrientationLayouts.encodeStored(original)
        assertNotNull(text)
        val decoded = OrientationLayouts.decodeStored(text!!)
        assertEquals(original, decoded)

        // An empty store needs no file.
        assertNull(OrientationLayouts.encodeStored(OrientationLayouts.StoredLayouts()))
        // Alternate without an override round-trips too.
        val bare = OrientationLayouts.StoredLayouts(
            alternate = OrientationLayouts.AlternateLayout(
                orientation = OrientationLayouts.PORTRAIT,
                pages = JsonObject(emptyMap()),
            ),
        )
        assertEquals(bare, OrientationLayouts.decodeStored(OrientationLayouts.encodeStored(bare)!!))
    }

    @Test
    fun `a malformed layout file is refused rather than guessed`() {
        assertNull(OrientationLayouts.decodeStored("not json"))
        assertNull(OrientationLayouts.decodeStored("{}"))
        assertNull(
            OrientationLayouts.decodeStored(
                """{"kind":"other","format_version":1}""",
            ),
        )
        assertNull(
            OrientationLayouts.decodeStored(
                """{"kind":"gyatt-orientation-layouts","format_version":99}""",
            ),
        )
        assertNull(
            OrientationLayouts.decodeStored(
                """{"kind":"gyatt-orientation-layouts","format_version":1,""" +
                    """"document":{"frame_aspect":0}}""",
            ),
        )
        assertNull(
            OrientationLayouts.decodeStored(
                """{"kind":"gyatt-orientation-layouts","format_version":1,""" +
                    """"alternate":{"orientation":"sideways","pages":{}}}""",
            ),
        )
        assertNull(
            OrientationLayouts.decodeStored(
                """{"kind":"gyatt-orientation-layouts","format_version":1,""" +
                    """"alternate":{"orientation":"portrait","pages":[]}}""",
            ),
        )
    }
}
