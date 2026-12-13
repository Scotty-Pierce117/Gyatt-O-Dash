package dev.gyattodash.decoder

import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

/**
 * Page backgrounds (#41): the image budget/safety rules mirrored from the
 * desktop validator, the `Page.background` write path, and the dashboard
 * asset upsert/prune rules (several pages may share one image).
 */
class BackgroundTest {

    @TempDir
    lateinit var tmp: File

    private val png = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0,
    )
    private val gif = "GIF89a".toByteArray(Charsets.US_ASCII)

    private fun prepared(check: Backgrounds.Check): Backgrounds.PreparedImage {
        assertTrue(check is Backgrounds.Check.Accepted, "expected acceptance, got $check")
        return (check as Backgrounds.Check.Accepted).image
    }

    private fun refusal(check: Backgrounds.Check): String {
        assertTrue(check is Backgrounds.Check.Refused, "expected a refusal, got $check")
        return (check as Backgrounds.Check.Refused).message
    }

    private fun svg(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    private fun fixtureFile(): File =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")

    private fun store(): DocumentStore = DocumentStore(tmp.resolve("library"))

    private fun thawed(): Pair<DocumentStore, String> {
        val store = store()
        val fixture = Bundle.parse(fixtureFile().readText())
        store.thaw(fixture, fixtureFile().readBytes(), null)
        return store to fixture.dashboardId
    }

    private fun dashOf(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.backgroundOf(pageId: String): JsonObject? =
        (pagesArray().firstOrNull {
            (it as? JsonObject)?.string("id") == pageId
        } as? JsonObject)?.get("background") as? JsonObject

    private fun JsonObject.pagesArray(): List<kotlinx.serialization.json.JsonElement> =
        (this["pages"] as? JsonArray)?.toList().orEmpty()

    private fun JsonObject.imageIds(): List<String> =
        (((this["assets"] as? JsonObject)?.get("images") as? JsonArray)?.toList().orEmpty())
            .mapNotNull { (it as? JsonObject)?.string("id") }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    // -- image budgets ----------------------------------------------------------

    @Test
    fun `png and gif travel byte-for-byte as base64`() {
        val image = prepared(Backgrounds.prepare(png))
        assertEquals("png", image.kind)
        assertEquals(Base64.getEncoder().encodeToString(png), image.data)
        assertEquals(png.size, image.bytes)
        assertNull(image.warning)
        assertTrue(image.id.startsWith("bg-"), "a content-derived id, got ${image.id}")

        val animated = prepared(Backgrounds.prepare(gif))
        assertEquals("gif", animated.kind)
        assertEquals(Base64.getEncoder().encodeToString(gif), animated.data)
    }

    @Test
    fun `the same artwork keeps one asset id`() {
        assertEquals(
            prepared(Backgrounds.prepare(png)).id,
            prepared(Backgrounds.prepare(png)).id,
        )
        assertTrue(
            prepared(Backgrounds.prepare(png)).id != prepared(Backgrounds.prepare(gif)).id,
        )
    }

    @Test
    fun `an image above 256 KiB is accepted with a warning`() {
        val big = png + ByteArray(Backgrounds.IMAGE_WARN_BYTES)
        val image = prepared(Backgrounds.prepare(big))
        assertNotNull(image.warning, "a large image must warn, not refuse")
    }

    @Test
    fun `an image above 2 MiB is refused`() {
        val huge = png + ByteArray(Backgrounds.MAX_IMAGE_BYTES)
        val message = refusal(Backgrounds.prepare(huge))
        assertTrue(message.contains("2097152"), message)
    }

    @Test
    fun `jpeg bytes are refused by the decoder`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0, 1, 2)
        assertTrue(refusal(Backgrounds.prepare(jpeg)).contains("JPEG"))
    }

    // -- SVG safety -------------------------------------------------------------

    @Test
    fun `a safe svg with namespace and inline data is accepted`() {
        val safe = svg(
            """<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10">""" +
                """<rect width="10" height="10" fill="#101820"/>""" +
                """<image href="data:image/png;base64,AAAA"/></svg>""",
        )
        val image = prepared(Backgrounds.prepare(safe))
        assertEquals("svg", image.kind)
    }

    @Test
    fun `every active-content shape the desktop refuses is refused here`() {
        val dangerous = listOf(
            "<svg><script>alert(1)</script></svg>",
            "<svg onload=\"alert(1)\"/>",
            "<svg onload = \"alert(1)\"/>",
            "<svg onerror='alert(1)'/>",
            "<svg><foreignObject/></svg>",
            "<!DOCTYPE svg [<!ENTITY x \"y\">]><svg/>",
            "<svg><iframe src=\"x\"/></svg>",
            "<svg><embed src=\"x\"/></svg>",
            "<svg><object data=\"x\"/></svg>",
            "<svg><use href=\"https://evil/x.svg#a\"/></svg>",
            "<svg><use href = 'https://evil/x.svg#a'/></svg>",
            "<svg><image xlink:href='//evil/x.png'/></svg>",
            "<svg><a href=\"javascript:alert(1)\">x</a></svg>",
            "<svg><rect style=\"fill:url( 'https://evil/p.svg#g' )\"/></svg>",
            "<svg><style>@import url(//evil/x.css);</style></svg>",
        )
        for (payload in dangerous) {
            val check = Backgrounds.prepare(svg(payload))
            assertTrue(
                check is Backgrounds.Check.Refused,
                "must refuse: $payload (got $check)",
            )
        }
    }

    @Test
    fun `a namespace-prefixed element name does not walk past the gate`() {
        // `<svg:script>` contains no `<script`, but a parser reads it as the
        // script element.
        val payloads = listOf(
            "<svg><svg:script>alert(1)</svg:script></svg>",
            "<svg><x:foreignObject/></svg>",
            "<svg><svg:iframe src=\"x\"/></svg>",
            // A stray `<` in text must not hide the tag that follows it.
            "<svg><style>a<b</style><svg:script>alert(1)</svg:script></svg>",
        )
        for (payload in payloads) {
            val check = Backgrounds.prepare(svg(payload))
            assertTrue(check is Backgrounds.Check.Refused, "must refuse: $payload (got $check)")
        }
    }

    @Test
    fun `an external stylesheet import is refused however it is spelled`() {
        // `url(` catches only one spelling; `@import "https://…"` loads the
        // same external document.
        val payloads = listOf(
            """<svg><style>@import "https://evil/x.css";</style></svg>""",
            """<svg><style>@import 'https://evil/x.css';</style></svg>""",
            "<svg><style>@import https://evil/x.css;</style></svg>",
        )
        for (payload in payloads) {
            val check = Backgrounds.prepare(svg(payload))
            assertTrue(check is Backgrounds.Check.Refused, "must refuse: $payload (got $check)")
        }
    }

    @Test
    fun `an entity-encoded javascript url is refused`() {
        // The XML parser expands `&#58;` to `:`, so the literal check on the
        // raw text cannot see the scheme.
        val payloads = listOf(
            """<svg><image href="javascript&#58;alert(1)"/></svg>""",
            """<svg><a xlink:href="javascript&#x3A;alert(1)">x</a></svg>""",
        )
        for (payload in payloads) {
            val check = Backgrounds.prepare(svg(payload))
            assertTrue(check is Backgrounds.Check.Refused, "must refuse: $payload (got $check)")
        }
    }

    @Test
    fun `a relative reference implies an external load and is refused`() {
        val payloads = listOf(
            """<svg><image href="evil.png"/></svg>""",
            """<svg><use href="../x.svg#a"/></svg>""",
            """<svg><rect style="fill:url(evil.png#g)"/></svg>""",
        )
        for (payload in payloads) {
            val check = Backgrounds.prepare(svg(payload))
            assertTrue(check is Backgrounds.Check.Refused, "must refuse: $payload (got $check)")
        }
    }

    @Test
    fun `fragments and inline data stay self-contained`() {
        val safe = svg(
            """<svg xmlns="http://www.w3.org/2000/svg">""" +
                """<defs><linearGradient id="g"/></defs>""" +
                """<rect fill="url(#g)"/><use href="#g"/>""" +
                """<image href="data:image/png;base64,AAAA"/></svg>""",
        )
        val image = prepared(Backgrounds.prepare(safe))
        assertEquals("svg", image.kind)
    }

    @Test
    fun `an svg comment does not turn a reference into a false positive`() {
        val safe = svg("""<svg xmlns="http://www.w3.org/2000/svg"><!-- https://example.com --><rect/></svg>""")
        prepared(Backgrounds.prepare(safe))
    }

    // -- colours ----------------------------------------------------------------

    @Test
    fun `none and blank mean no background colour`() {
        assertEquals(null, (Backgrounds.normalizeColor("") as Backgrounds.ColorCheck.Ok).color)
        assertEquals(null, (Backgrounds.normalizeColor("none") as Backgrounds.ColorCheck.Ok).color)
        assertEquals(null, (Backgrounds.normalizeColor(null) as Backgrounds.ColorCheck.Ok).color)
    }

    @Test
    fun `the narrow css colour vocabulary is accepted`() {
        for (color in listOf("#123", "#1234", "#123456", "#12345678", "rgb(1,2,3)", "rgba(1,2,3,0.5)", "transparent")) {
            assertTrue(
                Backgrounds.normalizeColor(color) is Backgrounds.ColorCheck.Ok,
                "should accept $color",
            )
        }
    }

    @Test
    fun `a malformed colour is refused`() {
        for (color in listOf("#12", "red", "rgb(300,0,0)", "rgb(1,2)", "rgba(1,2,3)")) {
            assertTrue(
                Backgrounds.normalizeColor(color) is Backgrounds.ColorCheck.Invalid,
                "should refuse $color",
            )
        }
    }

    // -- the document shape -----------------------------------------------------

    private fun twoPageDash(): JsonObject = dashOf(
        """{"schema_version":2,"name":"Two","pages":[""" +
            """{"id":"p1","name":"One","items":[]},""" +
            """{"id":"p2","name":"Two","items":[]}]}""",
    )

    @Test
    fun `setting a background writes only the fields that exist`() {
        val color = Backgrounds.withPageBackground(twoPageDash(), "p1", "#123456", null)
        assertEquals("#123456", color.backgroundOf("p1")?.string("color"))
        assertNull(color.backgroundOf("p1")?.get("image"))
        assertNull(color.backgroundOf("p2"))

        val image = Backgrounds.withPageBackground(twoPageDash(), "p1", "#123456", "bg-1")
        assertEquals("bg-1", image.backgroundOf("p1")?.string("image"))

        // Neither field is the model's "no background": the key is absent.
        val cleared = Backgrounds.withPageBackground(twoPageDash(), "p1", null, null)
        assertNull(cleared.backgroundOf("p1"))
    }

    @Test
    fun `an asset upsert replaces the same id instead of duplicating it`() {
        val first = JsonObject(
            mapOf(
                "id" to JsonPrimitive("bg-1"),
                "kind" to JsonPrimitive("png"),
                "data" to JsonPrimitive("AAAA"),
            ),
        )
        val replacement = JsonObject(
            mapOf(
                "id" to JsonPrimitive("bg-1"),
                "kind" to JsonPrimitive("png"),
                "data" to JsonPrimitive("BBBB"),
            ),
        )
        val once = Backgrounds.withImageAsset(twoPageDash(), first)
        val twice = Backgrounds.withImageAsset(once, replacement)
        assertEquals(listOf("bg-1"), twice.imageIds())
        assertEquals(
            "BBBB",
            ((twice["assets"] as JsonObject)["images"] as JsonArray)[0]
                .jsonObject["data"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `removing the only reference prunes the asset`() {
        val image = JsonObject(
            mapOf(
                "id" to JsonPrimitive("bg-1"),
                "kind" to JsonPrimitive("png"),
                "data" to JsonPrimitive("AAAA"),
            ),
        )
        var dash = Backgrounds.withImageAsset(twoPageDash(), image)
        dash = Backgrounds.withPageBackground(dash, "p1", "#000000", "bg-1")

        val cleared = Backgrounds.withoutPageBackgroundImage(dash, "p1")
        assertNull(cleared.backgroundOf("p1")?.get("image"))
        assertEquals("#000000", cleared.backgroundOf("p1")?.string("color"))
        assertTrue(cleared.imageIds().isEmpty(), "the unreferenced asset is pruned")
    }

    @Test
    fun `an asset shared by another page survives the removal`() {
        val image = JsonObject(
            mapOf(
                "id" to JsonPrimitive("bg-shared"),
                "kind" to JsonPrimitive("png"),
                "data" to JsonPrimitive("AAAA"),
            ),
        )
        var dash = Backgrounds.withImageAsset(twoPageDash(), image)
        dash = Backgrounds.withPageBackground(dash, "p1", null, "bg-shared")
        dash = Backgrounds.withPageBackground(dash, "p2", null, "bg-shared")

        val cleared = Backgrounds.withoutPageBackgroundImage(dash, "p1")
        assertEquals(listOf("bg-shared"), cleared.imageIds())
        assertEquals("bg-shared", cleared.backgroundOf("p2")?.string("image"))
    }

    // -- the store write path ---------------------------------------------------

    @Test
    fun `the store writes a colour through the dash document`() {
        val (store, id) = thawed()
        val text = store.setPageBackground(id, "page-main", "#123456", null)!!
        val dash = dashOf(text)
        assertEquals("#123456", dash.backgroundOf("page-main")?.string("color"))
        assertEquals(dash, dashOf(store.dashJson(id)!!))
    }

    @Test
    fun `an imported image is embedded as an asset and cleared with its reference`() {
        val (store, id) = thawed()
        val image = prepared(Backgrounds.prepare(png))

        val written = dashOf(
            store.setPageBackground(id, "page-main", "#101820", image.id, image.toJson())!!,
        )
        assertEquals(image.id, written.backgroundOf("page-main")?.string("image"))
        assertEquals("#101820", written.backgroundOf("page-main")?.string("color"))
        assertEquals(listOf(image.id), written.imageIds())
        val asset = (written["assets"] as JsonObject)["images"] as JsonArray
        assertEquals(1, asset.size)
        assertEquals("png", asset[0].jsonObject.string("kind"))
        assertEquals(image.data, asset[0].jsonObject.string("data"))

        val cleared = dashOf(store.clearPageBackgroundImage(id, "page-main")!!)
        assertNull(cleared.backgroundOf("page-main")?.get("image"))
        assertEquals("#101820", cleared.backgroundOf("page-main")?.string("color"))
        assertTrue(cleared.imageIds().isEmpty())
    }

    @Test
    fun `replacing an image prunes the one only this page used`() {
        val (store, id) = thawed()
        val first = prepared(Backgrounds.prepare(png))
        val second = prepared(Backgrounds.prepare(gif))

        store.setPageBackground(id, "page-main", null, first.id, first.toJson())
        val text = store.setPageBackground(id, "page-main", null, second.id, second.toJson())!!
        val dash = dashOf(text)
        assertEquals(listOf(second.id), dash.imageIds())
        assertEquals(second.id, dash.backgroundOf("page-main")?.string("image"))
    }

    @Test
    fun `clearing one page keeps a shared asset and the other page`() {
        val (store, id) = thawed()
        val image = prepared(Backgrounds.prepare(png))
        store.setPageBackground(id, "page-main", null, image.id, image.toJson())

        // A second page sharing the same image, as a desktop export may carry.
        var dash = dashOf(store.dashJson(id)!!)
        dash = JsonObject(
            dash + (
                "pages" to JsonArray(
                    (dash["pages"] as JsonArray) + JsonObject(
                        mapOf(
                            "id" to JsonPrimitive("page-second"),
                            "name" to JsonPrimitive("Second"),
                            "background" to JsonObject(
                                mapOf("image" to JsonPrimitive(image.id)),
                            ),
                            "items" to JsonArray(emptyList()),
                        ),
                    ),
                )
                ),
        )
        store.dashFile(id).writeText(dash.toString())

        val cleared = dashOf(store.clearPageBackgroundImage(id, "page-main")!!)
        assertEquals(listOf(image.id), cleared.imageIds(), "a shared asset stays")
        assertEquals(image.id, cleared.backgroundOf("page-second")?.string("image"))
        assertNull(cleared.backgroundOf("page-main")?.get("image"))
    }

    @Test
    fun `an unknown page is a no-op`() {
        val (store, id) = thawed()
        val before = store.dashJson(id)
        assertEquals(before, store.setPageBackground(id, "page-missing", "#000000", null))
        assertEquals(before, store.clearPageBackgroundImage(id, "page-missing"))
        assertTrue(dashOf(before!!).imageIds().isEmpty())
    }
}
