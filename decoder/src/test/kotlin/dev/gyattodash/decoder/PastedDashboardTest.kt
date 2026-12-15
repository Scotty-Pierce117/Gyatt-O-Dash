package dev.gyattodash.decoder

import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Whole-dashboard authoring's pure reader (issue #73): structural validation
 * is all-or-nothing and source-independent, names the failing document, and
 * reports unresolved channel bindings as warnings rather than refusals.
 */
class PastedDashboardTest {

    private fun gauge(
        id: String,
        name: String,
        channel: String = "oilPressure",
        renderer: String = "analog-dial",
    ): JsonObject = JsonObject(
        linkedMapOf(
            "schema_version" to JsonPrimitive(2),
            "id" to JsonPrimitive(id),
            "name" to JsonPrimitive(name),
            "data" to JsonObject(
                linkedMapOf(
                    "channel" to JsonPrimitive(channel),
                    "fallbacks" to JsonArray(listOf(JsonPrimitive("oilPress"))),
                    "units" to JsonPrimitive("psi"),
                    "range" to JsonObject(
                        linkedMapOf("min" to JsonPrimitive(0), "max" to JsonPrimitive(120)),
                    ),
                ),
            ),
            "renderer" to JsonObject(mapOf("id" to JsonPrimitive(renderer))),
        ),
    )

    private fun item(
        ref: String,
        x: Any = 0.05,
        y: Any = 0.05,
        w: Any = 0.4,
        h: Any = 0.4,
    ): JsonObject = JsonObject(
        linkedMapOf(
            "gauge_ref" to JsonPrimitive(ref),
            "layout" to JsonObject(
                linkedMapOf(
                    "x" to number(x),
                    "y" to number(y),
                    "w" to number(w),
                    "h" to number(h),
                ),
            ),
        ),
    )

    private fun number(value: Any): JsonPrimitive = when (value) {
        is JsonPrimitive -> value
        is Number -> JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }

    private fun page(id: String, items: List<JsonObject>): JsonObject = JsonObject(
        linkedMapOf(
            "id" to JsonPrimitive(id),
            "name" to JsonPrimitive("Main"),
            "background" to JsonObject(mapOf("color" to JsonPrimitive("#0b0e13"))),
            "items" to JsonArray(items),
        ),
    )

    private fun dash(
        name: String = "Pasted Dash",
        pages: List<JsonObject> = listOf(page("main", listOf(item("g1")))),
    ): JsonObject = JsonObject(
        linkedMapOf(
            "schema_version" to JsonPrimitive(2),
            "name" to JsonPrimitive(name),
            "pages" to JsonArray(pages),
        ),
    )

    private fun bundle(
        dash: JsonObject = dash(),
        gauges: List<JsonObject> = listOf(gauge("g1", "Oil pressure")),
        extra: Map<String, JsonElement> = emptyMap(),
    ): JsonObject = JsonObject(
        linkedMapOf<String, JsonElement>(
            "kind" to JsonPrimitive("gdash"),
            "format_version" to JsonPrimitive(2),
            "min_reader" to JsonPrimitive(2),
            "dashboard_id" to JsonPrimitive("pasted"),
            "orientation" to JsonPrimitive("landscape"),
            "viewport" to JsonObject(
                mapOf(
                    "aspect" to JsonPrimitive(1.5),
                    "safe_insets" to JsonObject(
                        mapOf(
                            "top" to JsonPrimitive(0),
                            "right" to JsonPrimitive(0),
                            "bottom" to JsonPrimitive(0),
                            "left" to JsonPrimitive(0),
                        ),
                    ),
                ),
            ),
            "dash" to dash,
            "gauges" to JsonArray(gauges),
            "channels" to JsonObject(emptyMap()),
        ) + extra,
    )

    private fun validated(root: JsonObject): PastedDashboard {
        val check = PastedDashboards.validate(root.toString())
        assertTrue(check is PastedDashboards.Check.Ok, "expected valid, got $check")
        return (check as PastedDashboards.Check.Ok).dashboard
    }

    private fun refusal(root: JsonObject? = null, text: String? = null): String {
        val check = PastedDashboards.validate(text ?: root!!.toString())
        assertTrue(check is PastedDashboards.Check.Refused, "expected refusal, got $check")
        return (check as PastedDashboards.Check.Refused).message
    }

    private fun without(obj: JsonObject, key: String): JsonObject = JsonObject(obj - key)

    private fun with(obj: JsonObject, key: String, value: JsonElement): JsonObject =
        JsonObject(obj + (key to value))

    // -- envelope ---------------------------------------------------------------

    @Test
    fun `a valid pasted bundle is accepted with its documents and hints`() {
        val root = bundle()
        val dashboard = validated(root)

        assertEquals("Pasted Dash", dashboard.name)
        assertEquals(1, dashboard.gauges.size)
        assertEquals("g1", GaugeFiles.id(dashboard.gauges.single()))
        assertEquals("landscape", dashboard.orientation)
        assertNotNull(dashboard.viewport)
        assertEquals(1.5, Frames.aspectOf(dashboard.viewport)!!, 1e-9)
    }

    @Test
    fun `envelope faults are refused by name`() {
        assertTrue(refusal(text = "not json").contains("not valid JSON"))
        assertTrue(refusal(text = "[]").contains("not a JSON object"))
        assertTrue(refusal(without(bundle(), "kind")).contains("kind"))
        assertTrue(
            refusal(with(bundle(), "kind", JsonPrimitive("gydash"))).contains("v1 `.gydash`"),
        )
        assertTrue(refusal(with(bundle(), "format_version", JsonPrimitive(1))).contains("v1"))
        assertTrue(
            refusal(with(bundle(), "format_version", JsonPrimitive(3))).contains("format_version"),
        )
        assertTrue(
            refusal(with(bundle(), "min_reader", JsonPrimitive(3))).contains("reader"),
        )
        assertTrue(refusal(without(bundle(), "channels")).contains("channels"))
        assertTrue(
            refusal(with(bundle(), "channels", JsonPrimitive("nope"))).contains("channels"),
        )
        assertTrue(
            refusal(with(bundle(), "dash", JsonPrimitive("nope"))).contains("dash"),
        )
        assertTrue(
            refusal(with(bundle(), "gauges", JsonPrimitive("nope"))).contains("gauges"),
        )
        // min_reader absent is fine.
        validated(without(bundle(), "min_reader"))
        // The placeholder channels block is ignored, whatever it holds.
        validated(with(bundle(), "channels", JsonObject(mapOf("placeholder" to JsonPrimitive(true)))))
    }

    @Test
    fun `oversized pasted text is refused with the 4 MB cap`() {
        val huge = bundle().toString() + " ".repeat(PastedDashboards.MAX_BYTES.toInt())
        val message = refusal(text = huge)
        assertTrue(message.contains("4 MB"), message)
    }

    // -- guards -----------------------------------------------------------------

    @Test
    fun `the page, gauge and instance caps are refused by name`() {
        val pages = (1..21).map { page("p$it", emptyList()) }
        assertTrue(refusal(bundle(dash = dash(pages = pages))).contains("21"))
        assertTrue(refusal(bundle(dash = dash(pages = pages))).contains("20"))

        val gauges = (1..201).map { gauge("g${it % 2 + 1}", "Oil $it") }
        val tooManyGauges = refusal(bundle(gauges = gauges))
        assertTrue(tooManyGauges.contains("201"), tooManyGauges)
        assertTrue(tooManyGauges.contains("200"), tooManyGauges)

        val manyItems = (1..501).map { item("g1") }
        val tooManyInstances = refusal(
            bundle(dash = dash(pages = listOf(page("main", manyItems)))),
        )
        assertTrue(tooManyInstances.contains("501"), tooManyInstances)
        assertTrue(tooManyInstances.contains("500"), tooManyInstances)
    }

    // -- gauges -----------------------------------------------------------------

    @Test
    fun `a bad gauge names its document and position`() {
        val good = gauge("g1", "Oil pressure")
        // NaN cannot be serialized by JSON; use a parsed 1e400 (infinite) value.
        val infinite = Json.parseToJsonElement("1e400")
        val broken = gauge("g2", "Bad Gauge").let { g ->
            val data = (g["data"] as JsonObject)
            JsonObject(g + ("data" to JsonObject(data + ("warn" to infinite))))
        }
        val message = refusal(
            bundle(
                dash = dash(pages = listOf(page("main", listOf(item("g1"), item("g2"))))),
                gauges = listOf(good, broken),
            ),
        )
        assertTrue(message.contains("Gauge 2 \"Bad Gauge\""), message)
        assertTrue(message.contains("finite"), message)
    }

    @Test
    fun `duplicate gauge ids are refused`() {
        val message = refusal(
            bundle(
                dash = dash(pages = listOf(page("main", emptyList()))),
                gauges = listOf(gauge("g1", "One"), gauge("g1", "Two")),
            ),
        )
        assertTrue(message.contains("repeats gauge id"), message)
        assertTrue(message.contains("g1"), message)
    }

    @Test
    fun `painter source and gauge assets are sandbox-gated and budgeted`() {
        val painter = gauge("g1", "Painted", renderer = "custom").let { g ->
            JsonObject(
                g + (
                    "renderer" to JsonObject(
                        mapOf(
                            "id" to JsonPrimitive("custom"),
                            "source" to JsonPrimitive("function drawDynamic(ctx) { fetch('x'); }"),
                            "api" to JsonPrimitive("ltgauge-draw/1"),
                        ),
                    )
                    ),
            )
        }
        val painterMessage = refusal(bundle(gauges = listOf(painter)))
        assertTrue(painterMessage.contains("Gauge 1 \"Painted\""), painterMessage)
        assertTrue(painterMessage.contains("fetch"), painterMessage)

        val svg = Base64.getEncoder().encodeToString(
            "<svg><script>alert(1)</script></svg>".toByteArray(Charsets.UTF_8),
        )
        val unsafeSvg = gauge("g1", "Art").let { g ->
            JsonObject(
                g + (
                    "assets" to JsonObject(
                        mapOf(
                            "images" to JsonArray(
                                listOf(
                                    JsonObject(
                                        mapOf(
                                            "id" to JsonPrimitive("a1"),
                                            "kind" to JsonPrimitive("svg"),
                                            "data" to JsonPrimitive(svg),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    )
                    ),
            )
        }
        val svgMessage = refusal(bundle(gauges = listOf(unsafeSvg)))
        assertTrue(svgMessage.contains("active content"), svgMessage)

        val hugeBytes = ByteArray(Backgrounds.MAX_IMAGE_BYTES + 1)
        val huge = Base64.getEncoder().encodeToString(hugeBytes)
        val oversized = gauge("g1", "Big").let { g ->
            JsonObject(
                g + (
                    "assets" to JsonObject(
                        mapOf(
                            "images" to JsonArray(
                                listOf(
                                    JsonObject(
                                        mapOf(
                                            "id" to JsonPrimitive("big"),
                                            "kind" to JsonPrimitive("png"),
                                            "data" to JsonPrimitive(huge),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    )
                    ),
            )
        }
        val budgetMessage = refusal(bundle(gauges = listOf(oversized)))
        assertTrue(budgetMessage.contains("budget"), budgetMessage)

        // The same SVG safety/budget rules apply to dashboard page images.
        val dashWithUnsafeSvg = dash().let { d ->
            JsonObject(
                d + (
                    "assets" to JsonObject(
                        mapOf(
                            "images" to JsonArray(
                                listOf(
                                    JsonObject(
                                        mapOf(
                                            "id" to JsonPrimitive("bg"),
                                            "kind" to JsonPrimitive("svg"),
                                            "data" to JsonPrimitive(svg),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    )
                    ),
            )
        }
        val dashSvgMessage = refusal(bundle(dash = dashWithUnsafeSvg))
        assertTrue(dashSvgMessage.contains("active content"), dashSvgMessage)
    }

    // -- dash -------------------------------------------------------------------

    @Test
    fun `dash schema, name, pages and ids are validated`() {
        assertTrue(refusal(bundle(dash = without(dash(), "schema_version"))).contains("schema_version"))
        assertTrue(refusal(bundle(dash = dash(name = "   "))).contains("name"))
        assertTrue(refusal(bundle(dash = dash(pages = emptyList()))).contains("page"))

        val duplicatePages = listOf(page("main", emptyList()), page("main", emptyList()))
        assertTrue(
            refusal(bundle(dash = dash(pages = duplicatePages))).contains("Duplicate page id"),
        )

        val duplicateInstances = listOf(page("main", listOf(item("g1"), item("g1"))))
        val duplicateMessage = refusal(bundle(dash = dash(pages = duplicateInstances)))
        assertTrue(duplicateMessage.contains("g1"), duplicateMessage)
        assertTrue(duplicateMessage.contains("unique"), duplicateMessage)
    }

    @Test
    fun `a dangling gauge ref and non-finite rect fields are refused`() {
        val dangling = refusal(
            bundle(dash = dash(pages = listOf(page("main", listOf(item("missing")))))),
        )
        assertTrue(dangling.contains("missing"), dangling)
        assertTrue(dangling.contains("main"), dangling)

        val infinite = Json.parseToJsonElement("1e400")
        val badRect = bundle(
            dash = dash(pages = listOf(page("main", listOf(item("g1", x = infinite))))),
        )
        val rectMessage = refusal(badRect)
        assertTrue(rectMessage.contains("finite"), rectMessage)
        assertTrue(rectMessage.contains("x"), rectMessage)

        val missingField = bundle(
            dash = dash(
                pages = listOf(
                    page(
                        "main",
                        listOf(
                            JsonObject(
                                mapOf(
                                    "gauge_ref" to JsonPrimitive("g1"),
                                    "layout" to JsonObject(mapOf("x" to JsonPrimitive(0.1))),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertTrue(refusal(missingField).contains("finite"))

        // Out-of-frame rects are allowed: the fixed frame clips them.
        validated(
            bundle(
                dash = dash(
                    pages = listOf(page("main", listOf(item("g1", x = 0.8, y = -0.2, w = 0.5, h = 0.5)))),
                ),
            ),
        )
    }

    @Test
    fun `groups are validated by id, channel, thresholds, jitter and members`() {
        fun groupDash(group: JsonObject): JsonObject =
            JsonObject(
                dash() + ("groups" to JsonArray(listOf(group))),
            )

        val validGroup = JsonObject(
            linkedMapOf(
                "id" to JsonPrimitive("oil"),
                "channel" to JsonPrimitive("oilPressure"),
                "low_crit" to JsonPrimitive(10),
                "low_warn" to JsonPrimitive(20),
                "warn" to JsonPrimitive(90),
                "crit" to JsonPrimitive(110),
                "jitter" to JsonObject(mapOf("warn" to JsonPrimitive(1.5))),
                "members" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "page_id" to JsonPrimitive("main"),
                                "gauge_ref" to JsonPrimitive("g1"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        validated(bundle(dash = groupDash(validGroup)))

        fun groupWith(key: String, value: JsonElement): JsonObject =
            JsonObject(validGroup + (key to value))

        assertTrue(
            refusal(
                bundle(
                    dash = JsonObject(
                        dash() + (
                            "groups" to JsonArray(
                                listOf(validGroup, validGroup),
                            )
                            ),
                    ),
                ),
            ).contains("Duplicate group id"),
        )
        assertTrue(refusal(bundle(dash = groupDash(groupWith("channel", JsonPrimitive(" ")))))
            .contains("channel"))
        assertTrue(
            refusal(bundle(dash = groupDash(groupWith("warn", JsonPrimitive(5)))))
                .contains("ascend"),
        )
        assertTrue(
            refusal(bundle(dash = groupDash(groupWith("crit", Json.parseToJsonElement("1e400")))))
                .contains("finite"),
        )
        assertTrue(
            refusal(
                bundle(
                    dash = groupDash(
                        groupWith("jitter", JsonObject(mapOf("warn" to JsonPrimitive(-1)))),
                    ),
                ),
            ).contains("non-negative"),
        )
        assertTrue(
            refusal(
                bundle(
                    dash = groupDash(
                        groupWith(
                            "members",
                            JsonArray(
                                listOf(
                                    JsonObject(
                                        mapOf(
                                            "page_id" to JsonPrimitive("nowhere"),
                                            "gauge_ref" to JsonPrimitive("g1"),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ).contains("does not exist"),
        )
        // A member whose gauge is not placed on that page is refused.
        val otherRef = JsonObject(
            linkedMapOf(
                "id" to JsonPrimitive("other"),
                "channel" to JsonPrimitive("oilPressure"),
                "members" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "page_id" to JsonPrimitive("main"),
                                "gauge_ref" to JsonPrimitive("g9"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertTrue(
            refusal(bundle(dash = groupDash(otherRef))).contains("not placed"),
        )
    }

    // -- binding warnings -------------------------------------------------------

    @Test
    fun `unresolved gauge and group bindings are warnings, case-insensitive`() {
        val gaugeWithInputs = gauge("g1", "Oil pressure", channel = "oilPressure").let { g ->
            val data = g["data"] as JsonObject
            val nextData = JsonObject(
                data + mapOf(
                    "fallbacks" to JsonArray(
                        listOf(
                            JsonPrimitive("oilPress"),
                            JsonPrimitive("OilSensorMissing"),
                        ),
                    ),
                    "inputs" to JsonObject(
                        mapOf(
                            "fuel" to JsonObject(
                                mapOf(
                                    "channel" to JsonPrimitive("fuelLevelMissing"),
                                    "fallbacks" to JsonArray(listOf(JsonPrimitive("map"))),
                                    "range" to JsonObject(
                                        mapOf(
                                            "min" to JsonPrimitive(0),
                                            "max" to JsonPrimitive(100),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            )
            JsonObject(g + ("data" to nextData))
        }
        val coolant = gauge("g2", "Coolant", channel = "coolant")
        val group = JsonObject(
            linkedMapOf(
                "id" to JsonPrimitive("coolant-group"),
                "channel" to JsonPrimitive("RPMValue"),
                "members" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "page_id" to JsonPrimitive("main"),
                                "gauge_ref" to JsonPrimitive("g1"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val dashWithGroup = JsonObject(dash() + ("groups" to JsonArray(listOf(group))))
        val dashboard = validated(
            bundle(
                dash = dashWithGroup,
                gauges = listOf(gaugeWithInputs, coolant),
            ),
        )
        val manifest = ChannelManifest(
            blockSize = 512,
            entries = listOf(
                ChannelEntry("OilPressure", EntrySource.raw, RawSpec(0, "u16")),
            ),
            catalogue = listOf(
                ChannelEntry("oilPressure", EntrySource.raw, RawSpec(0, "u16")),
                ChannelEntry("oilPress", EntrySource.raw, RawSpec(0, "u16")),
                ChannelEntry("Coolant", EntrySource.raw, RawSpec(2, "u16")),
                ChannelEntry("map", EntrySource.raw, RawSpec(4, "u16")),
            ),
        )
        val warnings = PastedDashboards.bindingWarnings(manifest, dashboard)
        val channels = warnings.map { it.channel }
        assertTrue("OilSensorMissing" in channels, warnings.toString())
        assertTrue("fuelLevelMissing" in channels, warnings.toString())
        assertTrue("RPMValue" in channels, warnings.toString())
        // Resolved case-insensitively from entries/catalogue and inputs fallbacks.
        assertTrue("oilPressure" !in channels, warnings.toString())
        assertTrue("oilPress" !in channels, warnings.toString())
        assertTrue("coolant" !in channels, warnings.toString())
        assertTrue("map" !in channels, warnings.toString())
        // The unresolved bind names the gauge/input/group it came from.
        assertEquals(
            "Oil pressure input \"fuel\"",
            warnings.first { it.channel == "fuelLevelMissing" }.subject,
        )
        assertEquals(
            "Group \"coolant-group\"",
            warnings.first { it.channel == "RPMValue" }.subject,
        )
    }

    @Test
    fun `bundle detection recognises the dashboard reply shapes`() {
        assertTrue(PastedDashboards.isBundle(Json.parseToJsonElement("""{"kind":"gdash"}""").jsonObject))
        assertTrue(
            PastedDashboards.isBundle(
                Json.parseToJsonElement("""{"pages":[{"id":"main"}]}""").jsonObject,
            ),
        )
        assertTrue(
            !PastedDashboards.isBundle(
                Json.parseToJsonElement("""{"schema_version":2,"data":{}}""").jsonObject,
            ),
        )
    }
}
