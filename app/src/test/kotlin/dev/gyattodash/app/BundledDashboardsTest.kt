package dev.gyattodash.app

import dev.gyattodash.decoder.AnalogEdits
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.ChannelDecoder
import dev.gyattodash.decoder.EntrySource
import dev.gyattodash.decoder.GaugeFiles
import java.io.File
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The bundled starter dashboard set: the real `.gdash` assets in
 * `app/src/main/assets/bundled-dashboards` import through the ordinary thaw
 * path as editable library entries with a Baseline, and seeding is
 * fill-missing only.
 */
class BundledDashboardsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun assetSources(): Map<String, String> {
        val dir = File(System.getProperty("bundled.dashboards") ?: "src/main/assets/bundled-dashboards")
        assertTrue("bundled dashboard asset directory missing: $dir", dir.isDirectory)
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".gdash") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("no bundled dashboard assets", files.isNotEmpty())
        return files.associate { it.name to it.readText(Charsets.UTF_8) }
    }

    @Test
    fun `the bundled dashboard asset set is default and z31_nb`() {
        assertEquals(setOf("default.gdash", "z31-nb.gdash"), assetSources().keys)
    }

    @Test
    fun `the z31_nb bundle seeds as an editable library entry with its baseline`() {
        val sources = assetSources()
        assertTrue(sources.containsKey("z31-nb.gdash"))
        val root = tmp.newFolder("library")
        val store = LibraryStore(root)

        val report = BundledDashboards.seed(store, sources)
        assertTrue("refused: ${report.refused}", report.refused.isEmpty())
        assertEquals(listOf("default", "z31-nb"), report.added)
        assertEquals(2, store.entries().size)

        val entry = store.entry("z31-nb")!!
        assertEquals("Z31_NB", entry.name)
        assertEquals(1, entry.pages)
        assertEquals(24, entry.gauges)
        assertEquals(24, entry.instances)
        assertTrue(store.hasBaseline("z31-nb"))
        assertEquals(24, store.gaugeJsonTexts("z31-nb").size)
        assertNotNull(store.load(entry))
        assertEquals(
            sources["z31-nb.gdash"],
            File(root, "z31-nb.baseline.gdash").readText(Charsets.UTF_8),
        )

        // Every launch seeds again; an existing entry is never duplicated or overwritten.
        val second = BundledDashboards.seed(store, sources)
        assertTrue(second.added.isEmpty())
        assertTrue(second.refused.isEmpty())
        assertEquals(2, store.entries().size)

        // A user's own edit to the seeded dashboard survives re-seeding.
        store.rename("z31-nb", "My Z31")
        val third = BundledDashboards.seed(store, sources)
        assertTrue(third.added.isEmpty())
        assertTrue(third.refused.isEmpty())
        assertEquals("My Z31", store.entry("z31-nb")!!.name)
    }

    @Test
    fun `the default bundle seeds the rx8 tach as an editable entry with its baseline`() {
        val sources = assetSources()
        val root = tmp.newFolder("library-default")
        val store = LibraryStore(root)

        val report = BundledDashboards.seed(store, sources)
        assertTrue("refused: ${report.refused}", report.refused.isEmpty())
        assertEquals(listOf("default", "z31-nb"), report.added)

        val entry = store.entry("default")!!
        assertEquals("default", entry.name)
        assertEquals(1, entry.pages)
        assertEquals(1, entry.gauges)
        assertEquals(1, entry.instances)
        assertTrue(store.hasBaseline("default"))
        assertNotNull(store.load(entry))
        assertEquals(1, store.gaugeJsonTexts("default").size)
        assertEquals(
            sources["default.gdash"],
            File(root, "default.baseline.gdash").readText(Charsets.UTF_8),
        )

        // Editable: an ordinary entry that renames and opens an edit session.
        assertTrue(store.rename("default", "My RX-8") is RenameResult.Ok)
        assertEquals("My RX-8", store.entry("default")!!.name)
        assertNotNull(store.openEditSession("default"))
        store.discardEditSession("default")

        // Re-seeding is fill-missing only: no duplicate and the rename survives.
        val second = BundledDashboards.seed(store, sources)
        assertTrue(second.added.isEmpty())
        assertTrue(second.refused.isEmpty())
        assertEquals(2, store.entries().size)
        assertEquals("My RX-8", store.entry("default")!!.name)
    }

    @Test
    fun `the default bundle is an rx8 tach using only declared analog tokens`() {
        val text = assetSources().getValue("default.gdash")
        val bundle = Json.parseToJsonElement(text).jsonObject

        // Envelope.
        bundle.keysExactly(
            "kind", "format_version", "min_reader", "dashboard_id", "exported_at",
            "exporter", "source", "viewport", "orientation", "dash", "gauges", "channels",
        )
        assertEquals("gdash", bundle.text("kind"))
        assertEquals(2, bundle.int("format_version"))
        assertEquals(2, bundle.int("min_reader"))
        assertEquals("default", bundle.text("dashboard_id"))
        assertEquals("portrait", bundle.text("orientation"))
        assertEquals("1970-01-01T00:00:00Z", bundle.text("exported_at"))
        val exporter = bundle.obj("exporter")
        exporter.keysExactly("app", "version")
        assertTrue(exporter.text("app").isNotBlank())
        assertTrue(exporter.text("version").isNotBlank())
        val source = bundle.obj("source")
        source.keysExactly("ini_file", "ini_signature")
        assertEquals("speeduino.ini", source.text("ini_file"))
        assertEquals("speeduino 202504-dev", source.text("ini_signature"))
        val viewport = bundle.obj("viewport")
        viewport.keysExactly("aspect", "safe_insets")
        assertEquals(0.4615, viewport.num("aspect"), 0.0)
        val insets = viewport.obj("safe_insets")
        insets.keysExactly("top", "right", "bottom", "left")
        for (side in listOf("top", "right", "bottom", "left")) {
            assertEquals(0.0, insets.num(side), 0.0)
        }

        // Dash: one page, one square instance centred in the portrait frame.
        val dash = bundle.obj("dash")
        dash.keysExactly("schema_version", "name", "pages")
        assertEquals(2, dash.int("schema_version"))
        assertEquals("default", dash.text("name"))
        val pages = dash.arr("pages")
        assertEquals(1, pages.size)
        val page = pages.single().jsonObject
        page.keysExactly("id", "name", "background", "items")
        assertEquals("page-main", page.text("id"))
        assertEquals("Main", page.text("name"))
        val background = page.obj("background")
        background.keysExactly("color")
        assertEquals("#000000", background.text("color"))
        val items = page.arr("items")
        assertEquals(1, items.size)
        val item = items.single().jsonObject
        item.keysExactly("gauge_ref", "layout", "z")
        val gaugeId = "01J8DASHRX8TACH00000000000"
        assertEquals(gaugeId, item.text("gauge_ref"))
        val layout = item.obj("layout")
        layout.keysExactly("x", "y", "w", "h")
        assertEquals(0.0, layout.num("x"), 0.0)
        assertEquals(0.2692, layout.num("y"), 0.0)
        assertEquals(1.0, layout.num("w"), 0.0)
        assertEquals(0.4615, layout.num("h"), 0.0)
        assertEquals(1, item.int("z"))

        // Gauge document.
        val gauges = bundle.arr("gauges")
        assertEquals(1, gauges.size)
        val gauge = gauges.single().jsonObject
        gauge.keysExactly("schema_version", "id", "name", "data", "renderer", "style", "motion", "assets")
        assertEquals(2, gauge.int("schema_version"))
        assertEquals(gaugeId, gauge.text("id"))
        assertEquals(26, gaugeId.length)
        assertFalse(gaugeId.startsWith("01J8DASHFG"))
        assertEquals("RX-8 Tachometer", gauge.text("name"))
        assertNull("gauge refused: ${GaugeFiles.problem(gauge)}", GaugeFiles.problem(gauge))
        assertNull("analog fields refused: ${AnalogEdits.analogProblem(gauge)}", AnalogEdits.analogProblem(gauge))

        val renderer = gauge.obj("renderer")
        renderer.keysExactly("id")
        assertEquals("tach", renderer.text("id"))

        val data = gauge.obj("data")
        data.keysExactly("channel", "fallbacks", "units", "range", "warn", "crit", "digits", "multiplier")
        assertEquals("rpm", data.text("channel"))
        assertEquals(
            listOf("RPM", "engineRPM", "RPMValue"),
            data.arr("fallbacks").map { it.jsonPrimitive.content },
        )
        assertEquals("rpm", data.text("units"))
        val range = data.obj("range")
        range.keysExactly("min", "max")
        assertEquals(0.0, range.num("min"), 0.0)
        assertEquals(10000.0, range.num("max"), 0.0)
        assertEquals(8500.0, data.num("warn"), 0.0)
        assertEquals(9000.0, data.num("crit"), 0.0)
        assertEquals(0, data.int("digits"))
        assertEquals(0.001, data.num("multiplier"), 0.0)

        // Declarative analog style: every block and value is one of ours.
        val style = gauge.obj("style")
        style.keysExactly(
            "palette", "dial", "face", "bezel", "effects", "ticks", "labels",
            "title", "zones", "needle", "indicator", "track", "readout",
        )
        val palette = style.obj("palette")
        palette.keysExactly(
            "face", "face_accent", "needle", "hub", "trim", "label", "value",
            "warn", "crit", "plate", "glow", "normal",
        )
        val colours = mapOf(
            "face" to "#000000",
            "face_accent" to "#050505",
            "needle" to "#e10600",
            "hub" to "#160203",
            "trim" to "#f2f2f2",
            "label" to "#f5f5f5",
            "value" to "#f5f5f5",
            "warn" to "rgba(160,0,0,0.65)",
            "crit" to "#e10600",
            "plate" to "#050505",
            "glow" to "#e10600",
            "normal" to "#f5f5f5",
        )
        for ((token, colour) in colours) assertEquals(colour, palette.text(token))

        val dial = style.obj("dial")
        dial.keysExactly("shape", "start_deg", "sweep_deg", "face_deg", "margin")
        assertEquals("round", dial.text("shape"))
        assertEquals(180.0, dial.num("start_deg"), 0.0)
        assertEquals(270.0, dial.num("sweep_deg"), 0.0)
        assertEquals(360.0, dial.num("face_deg"), 0.0)
        assertEquals(0.01, dial.num("margin"), 0.0)

        val face = style.obj("face")
        face.keysExactly("material", "inset")
        assertEquals("flat", face.text("material"))
        assertEquals(0.0, face.num("inset"), 0.0)

        val bezel = style.obj("bezel")
        bezel.keysExactly("style", "width", "highlight")
        assertEquals("none", bezel.text("style"))
        assertEquals(0.0, bezel.num("width"), 0.0)
        assertFalse(bezel.flag("highlight"))

        val effects = style.obj("effects")
        effects.keysExactly(
            "outer_shadow", "reflection", "vignette", "text_shadow", "text_outline", "inner_shadow",
        )
        assertEquals(0.0, effects.num("outer_shadow"), 0.0)
        assertFalse(effects.flag("reflection"))
        assertFalse(effects.flag("vignette"))
        assertFalse(effects.flag("text_shadow"))
        assertFalse(effects.flag("text_outline"))
        assertEquals(0.0, effects.num("inner_shadow"), 0.0)

        val ticks = style.obj("ticks")
        ticks.keysExactly(
            "major_step", "mid_step", "minor_step", "shape", "radius", "placement",
            "skip_small", "zone_colours", "length", "width", "mid_length", "mid_width",
            "minor_length", "minor_width", "colour", "mid_colour", "minor_colour",
        )
        assertEquals(1000.0, ticks.num("major_step"), 0.0)
        assertEquals(500.0, ticks.num("mid_step"), 0.0)
        assertEquals(250.0, ticks.num("minor_step"), 0.0)
        assertEquals("round", ticks.text("shape"))
        assertEquals(0.96, ticks.num("radius"), 0.0)
        assertEquals("inside", ticks.text("placement"))
        assertFalse(ticks.flag("skip_small"))
        assertFalse(ticks.flag("zone_colours"))
        assertEquals(0.12, ticks.num("length"), 0.0)
        assertEquals(0.035, ticks.num("width"), 0.0)
        assertEquals(0.075, ticks.num("mid_length"), 0.0)
        assertEquals(0.024, ticks.num("mid_width"), 0.0)
        assertEquals(0.045, ticks.num("minor_length"), 0.0)
        assertEquals(0.014, ticks.num("minor_width"), 0.0)
        assertEquals("#f5f5f5", ticks.text("colour"))
        assertEquals("#ececec", ticks.text("mid_colour"))
        assertEquals("#dedede", ticks.text("minor_colour"))

        val labels = style.obj("labels")
        labels.keysExactly(
            "every", "digits", "radius", "size", "orientation", "colour", "zone_colours", "font",
        )
        assertEquals(1, labels.int("every"))
        assertEquals(0, labels.int("digits"))
        assertEquals(0.73, labels.num("radius"), 0.0)
        assertEquals(0.17, labels.num("size"), 0.0)
        assertEquals("upright", labels.text("orientation"))
        assertEquals("#f5f5f5", labels.text("colour"))
        assertFalse(labels.flag("zone_colours"))
        val labelFont = labels.obj("font")
        labelFont.keysExactly("family", "weight", "italic", "tracking")
        assertEquals("sans-serif", labelFont.text("family"))
        assertEquals(700, labelFont.int("weight"))
        assertTrue(labelFont.flag("italic"))
        assertEquals(0.0, labelFont.num("tracking"), 0.0)

        val title = style.obj("title")
        title.keysExactly("text", "transform", "position", "radius", "size", "font")
        assertEquals("x1000r/min", title.text("text"))
        assertEquals("as_is", title.text("transform"))
        assertEquals("top", title.text("position"))
        assertEquals(0.42, title.num("radius"), 0.0)
        assertEquals(0.065, title.num("size"), 0.0)
        val titleFont = title.obj("font")
        titleFont.keysExactly("family", "weight", "italic", "tracking")
        assertEquals("sans-serif", titleFont.text("family"))
        assertEquals(600, titleFont.int("weight"))
        assertTrue(titleFont.flag("italic"))
        assertEquals(0.0, titleFont.num("tracking"), 0.0)

        val zones = style.obj("zones")
        zones.keysExactly("width", "inset", "opacity", "rounded_caps", "normal", "redline", "redline_width")
        assertEquals(0.06, zones.num("width"), 0.0)
        assertEquals(0.0, zones.num("inset"), 0.0)
        assertEquals(1.0, zones.num("opacity"), 0.0)
        assertFalse(zones.flag("rounded_caps"))
        assertFalse(zones.flag("normal"))
        assertTrue(zones.flag("redline"))
        assertEquals(0.06, zones.num("redline_width"), 0.0)

        val needle = style.obj("needle")
        needle.keysExactly(
            "shape", "length", "width", "taper", "hub_radius", "glow", "shadow",
            "hub_finish", "tail",
        )
        assertEquals("tapered", needle.text("shape"))
        assertEquals(0.92, needle.num("length"), 0.0)
        assertEquals(0.02, needle.num("width"), 0.0)
        assertEquals(0.8, needle.num("taper"), 0.0)
        assertEquals(0.042, needle.num("hub_radius"), 0.0)
        assertEquals(0.2, needle.num("glow"), 0.0)
        assertFalse(needle.flag("shadow"))
        assertEquals("flat", needle.text("hub_finish"))
        val tail = needle.obj("tail")
        tail.keysExactly("length", "width", "taper")
        assertEquals(0.06, tail.num("length"), 0.0)
        assertEquals(0.015, tail.num("width"), 0.0)
        assertEquals(0.8, tail.num("taper"), 0.0)

        val indicator = style.obj("indicator")
        indicator.keysExactly("type")
        assertEquals("needle", indicator.text("type"))
        val track = style.obj("track")
        track.keysExactly("visible")
        assertFalse(track.flag("visible"))
        val readout = style.obj("readout")
        readout.keysExactly("font", "size", "align", "radius", "unit_inline", "plate", "tabular")
        assertEquals(0.24, readout.num("size"), 0.0)
        assertEquals("right", readout.text("align"))
        assertEquals(0.55, readout.num("radius"), 0.0)
        assertFalse(readout.flag("unit_inline"))
        assertFalse(readout.flag("plate"))
        assertTrue(readout.flag("tabular"))
        val readoutFont = readout.obj("font")
        readoutFont.keysExactly("family", "weight", "italic", "tracking")
        assertEquals("Gyatt Seven Segment", readoutFont.text("family"))
        assertEquals(700, readoutFont.int("weight"))
        assertFalse(readoutFont.flag("italic"))
        assertEquals(0.0, readoutFont.num("tracking"), 0.0)

        val assets = gauge.obj("assets")
        assets.keysExactly("fonts")
        val fonts = assets.arr("fonts")
        assertEquals(1, fonts.size)
        val font = fonts.single().jsonObject
        font.keysExactly("family", "weight", "italic", "data")
        assertEquals("Gyatt Seven Segment", font.text("family"))
        assertEquals(700, font.int("weight"))
        assertFalse(font.flag("italic"))
        val ttf = Base64.getDecoder().decode(font.text("data"))
        assertTrue("embedded seven-segment TTF is missing", ttf.size > 1000)
        assertEquals(0, ttf[0].toInt())
        assertEquals(1, ttf[1].toInt())

        val motion = gauge.obj("motion")
        motion.keysExactly("preset", "elements")
        assertEquals("analog", motion.text("preset"))
        val elements = motion.obj("elements")
        elements.keysExactly("zone")
        val zone = elements.obj("zone")
        zone.keysExactly("jitter")
        assertEquals(90.0, zone.num("jitter"), 0.0)

        // Channels: the bundled Speeduino manifest carries the raw rpm entry.
        val channels = bundle.obj("channels")
        channels.keysExactly(
            "envelope", "byte_order", "block_size", "has_status_byte", "crc", "entries", "catalogue",
        )
        assertEquals("msEnvelope_1.0", channels.text("envelope"))
        assertEquals("big", channels.text("byte_order"))
        assertEquals(139, channels.int("block_size"))
        assertTrue(channels.flag("has_status_byte"))
        assertEquals("crc32-ieee", channels.text("crc"))
        for (key in listOf("entries", "catalogue")) {
            val list = channels.arr(key)
            assertEquals(1, list.size)
            val entry = list.single().jsonObject
            entry.keysExactly("name", "source", "raw", "scale", "translate", "units")
            assertEquals("rpm", entry.text("name"))
            assertEquals("raw", entry.text("source"))
            val raw = entry.obj("raw")
            raw.keysExactly("offset", "type")
            assertEquals(14, raw.int("offset"))
            assertEquals("u16", raw.text("type"))
            assertEquals(1.0, entry.num("scale"), 0.0)
            assertEquals(0.0, entry.num("translate"), 0.0)
            assertEquals("rpm", entry.text("units"))
        }

        val parsed = Bundle.parse(text)
        assertEquals(1, parsed.channels.entries.size)
        val rpm = parsed.channels.entries.single()
        assertEquals("rpm", rpm.name)
        assertEquals(EntrySource.raw, rpm.source)
        assertEquals(14, rpm.raw!!.offset)
        assertEquals("u16", rpm.raw!!.type)
        val block = ByteArray(parsed.channels.blockSize)
        block[14] = 0x1F
        block[15] = 0x40 // big-endian 8000
        assertEquals(8000.0, ChannelDecoder(parsed.channels).decodeBlock(block).value("rpm")!!, 0.0)
    }

    @Test
    fun `a damaged bundled asset is refused without blocking the launch or other entries`() {
        val sources = mapOf(
            "broken.gdash" to "{}",
            "z31-nb.gdash" to assetSources().getValue("z31-nb.gdash"),
        )
        val store = LibraryStore(tmp.newFolder("library"))

        val report = BundledDashboards.seed(store, sources)
        assertTrue(report.added.contains("z31-nb"))
        assertTrue(report.refused.containsKey("broken.gdash"))
        assertEquals(1, store.entries().size)
        assertNotNull(store.entry("z31-nb"))
    }

    private fun JsonObject.keysExactly(vararg keys: String) {
        assertEquals("keys of $this", keys.toSet(), this.keys)
    }

    private fun JsonObject.obj(key: String): JsonObject = getValue(key).jsonObject

    private fun JsonObject.arr(key: String): JsonArray = getValue(key).jsonArray

    private fun JsonObject.text(key: String): String {
        val primitive = getValue(key).jsonPrimitive
        assertTrue("$key must be a string: $primitive", primitive.isString)
        return primitive.content
    }

    private fun JsonObject.num(key: String): Double = getValue(key).jsonPrimitive.double

    private fun JsonObject.int(key: String): Int = getValue(key).jsonPrimitive.int

    private fun JsonObject.flag(key: String): Boolean = getValue(key).jsonPrimitive.boolean
}
