package dev.gyattodash.app

import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import dev.gyattodash.decoder.PastedDashboards
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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
 * The authoring skill (issues #69, #73, #75): the shipped markdown asset is one
 * self-contained SKILL.md-style document with two tasks — one `.ltgauge` gauge
 * or one complete `.gdash` v2 dashboard bundle — the complex-painter and
 * cluster assembly patterns, and worked examples for both tasks and complex
 * dashboards; the docs copy stays identical. Every full worked example is
 * accepted by the phone's own reader/validator; the dashboard examples use
 * document kinds, a five-state group, page background and layered placements.
 */
class AuthoringPackTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun activeDefinitionId(store: LibraryStore, entryId: String): String {
        val result = store.deriveDefinition(entryId)
        assertTrue("derived definition failed: $result", result is EcuDefinitionsStore.InstallResult.Ok)
        return (result as EcuDefinitionsStore.InstallResult.Ok).definition.id
    }

    private fun assetText(): String {
        val file = File(
            System.getProperty("authoring.skill")
                ?: "src/main/assets/authoring-skill.md",
        )
        assertTrue("authoring skill asset missing: $file", file.isFile)
        // Normalize at the read boundary: a Windows checkout with
        // core.autocrlf=true expands committed blobs to CRLF on disk, and the
        // front-matter/regex assertions below are about the committed text.
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    private fun docsText(): String {
        val file = File(
            System.getProperty("authoring.skill.doc")
                ?: "../docs/authoring-skill.md",
        )
        assertTrue("authoring skill doc missing: $file", file.isFile)
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    private fun workedExampleJson(text: String, heading: String): String {
        val start = text.indexOf(heading)
        assertTrue("the skill carries the worked example: $heading", start >= 0)
        val after = text.substring(start + heading.length)
        val nextHeading = Regex("(?m)^## ").find(after)?.range?.first ?: after.length
        val section = after.substring(0, nextHeading)
        val fence = Regex("```json\\s*\\n(.*?)\\n```", RegexOption.DOT_MATCHES_ALL)
        val blocks = fence.findAll(section).map { it.groupValues[1] }.toList()
        assertEquals("$heading has one complete JSON block", 1, blocks.size)
        return blocks.single()
    }

    private fun assertGaugeExamplePasteAccepted(heading: String, folder: String): JsonObject {
        val text = workedExampleJson(assetText(), heading)
        val document = Json.parseToJsonElement(text).jsonObject
        assertNull(GaugeFiles.problem(document, "That file"))
        val store = LibraryStore(tmp.newFolder(folder))
        val outcome = store.importPaletteGaugeText(text)
        assertTrue(
            "the worked example was refused: ${(outcome as? GaugeLibrary.Outcome.Refused)?.message}",
            outcome is GaugeLibrary.Outcome.Ok,
        )
        val entry = (outcome as GaugeLibrary.Outcome.Ok).entry
        assertEquals(document, entry.document)
        return document
    }

    @Test
    fun `the skill ships as an app asset with the complete kit roster and two tasks`() {
        val text = assetText()
        assertTrue(text.isNotBlank())
        // SKILL.md-style front matter aimed at an external coding agent.
        assertTrue("has the skill front matter", text.startsWith("---\n"))
        assertTrue(text.contains("\nname:"))
        assertTrue(text.contains("\ndescription:"))
        // Task A gauge schema and vocabulary.
        assertTrue(text.contains("schema_version"))
        assertTrue(text.contains("low_crit") && text.contains("low_warn"))
        assertTrue(text.contains("analog-dial") && text.contains("racing"))
        assertTrue(text.contains("ctx.lamp") && text.contains("text_only"))
        assertTrue(text.contains("ctx.inputs"))
        assertTrue(text.contains("fallbacks"))
        // The ltgauge-draw/1 painter API reference.
        assertTrue("the skill names the ltgauge-draw/1 API", text.contains("ltgauge-draw/1"))
        assertTrue(text.contains("drawStatic(ctx)") && text.contains("drawDynamic(ctx)"))
        assertTrue(text.contains("2000 ops") && text.contains("250 ms"))
        assertTrue(text.contains("measureText"))
        // Complex painter and cluster assembly patterns (issue #75).
        assertTrue(text.contains("Complex dashboards and custom painters"))
        assertTrue(text.contains("data.inputs") && text.contains("input plan"))
        assertTrue(text.contains("ctx.values"))
        assertTrue(text.contains("anchor") && text.contains("motion_overrides"))
        assertTrue(text.contains("`state_style` is a sparse map"))
        assertTrue(text.contains("stroke calls"))
        // Task B dashboard envelope and schema.
        assertTrue(text.contains("format_version") && text.contains("gdash"))
        assertTrue(text.contains("min_reader"))
        assertTrue(text.contains("dashboard_id"))
        assertTrue(text.contains("groups") && text.contains("jitter") && text.contains("state_style"))
        assertTrue(text.contains("members") && text.contains("gauge_ref"))
        assertTrue(text.contains("19.5:9") && text.contains("2.1667"))
        assertTrue(text.contains("placeholder"))
        assertTrue(text.contains("2 MiB") && text.contains("base64"))
        // The two task examples plus three complex worked examples.
        assertEquals(5, Regex("(?m)^## Worked example: ").findAll(text).count())
        assertTrue(text.contains("Worked example: Oil pressure dial"))
        assertTrue(text.contains("Worked example: Whole dashboard"))
        assertTrue(text.contains("Worked example: RPM + MAP tach graph (Z31-style)"))
        assertTrue(text.contains("Worked example: Segmented radial tach (S2000-style)"))
        assertTrue(text.contains("Worked example: Cluster shell with lamps and z-order"))
        assertTrue(
            "the skill ends with the reply instruction",
            text.trimEnd().endsWith(
                "reply with the complete JSON object for the task — the .ltgauge gauge " +
                    "document or the .gdash dashboard bundle — and nothing else.",
            ),
        )
        // Self-contained: no repo-relative references.
        for (leak in listOf(
            "app/src/",
            "packages/",
            "crates/",
            "docs/",
            "source_code/",
            "fixtures/",
            "z31-nb",
            "libre-s2000",
            "see LibreTune",
        )) {
            assertFalse("the skill leaked a repo-relative path: $leak", text.contains(leak))
        }
        assertEquals("gyatt-authoring-skill.md", AuthoringPack.SUGGESTED_NAME)
        assertEquals("authoring-skill.md", AuthoringPack.ASSET)
        assertEquals("Gyatt-O-Dash authoring skill", AuthoringPack.SHARE_SUBJECT)
    }

    @Test
    fun `the docs copy and the shipped asset are the same document`() {
        assertEquals(assetText(), docsText())
    }

    @Test
    fun `the gauge worked example is a gauge document the paste path accepts`() {
        val text = workedExampleJson(assetText(), "## Worked example: Oil pressure dial")
        val document = Json.parseToJsonElement(text).jsonObject
        assertNull(GaugeFiles.problem(document, "That file"))
        val store = LibraryStore(tmp.newFolder("library"))
        val outcome = store.importPaletteGaugeText(text)
        assertTrue(
            "the worked example was refused: ${(outcome as? GaugeLibrary.Outcome.Refused)?.message}",
            outcome is GaugeLibrary.Outcome.Ok,
        )
        val entry = (outcome as GaugeLibrary.Outcome.Ok).entry
        assertEquals(document, entry.document)
        assertNotNull(store.paletteEntries().firstOrNull { it.name == "Oil Pressure Dial" })
    }

    @Test
    fun `every worked example is valid JSON accepted by the matching reader`() {
        val text = assetText()
        val headings = Regex("(?m)^## Worked example: .*$")
            .findAll(text)
            .map { it.value.trim() }
            .toList()
        assertEquals("the skill carries five worked examples", 5, headings.size)
        for (heading in headings) {
            val json = workedExampleJson(text, heading)
            val document = Json.parseToJsonElement(json).jsonObject
            if (document.containsKey("kind")) {
                val check = PastedDashboards.validate(json)
                assertTrue(
                    "$heading was refused: ${(check as? PastedDashboards.Check.Refused)?.message}",
                    check is PastedDashboards.Check.Ok,
                )
            } else {
                assertNull("$heading was refused: ${GaugeFiles.problem(document, heading)}", GaugeFiles.problem(document, heading))
            }
        }
    }

    @Test
    fun `the rpm-map tach example has a named rpm input, MAP binding and a valid painter`() {
        val heading = "## Worked example: RPM + MAP tach graph (Z31-style)"
        val document = assertGaugeExamplePasteAccepted(heading, "rpm-map-library")
        val data = document["data"]!!.jsonObject
        assertEquals("map", data["channel"]!!.jsonPrimitive.content)
        val range = data["range"]!!.jsonObject
        assertEquals(30.0, range["min"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(177.0, range["max"]!!.jsonPrimitive.content.toDouble(), 0.0)
        val rpm = data["inputs"]!!.jsonObject["rpm"]!!.jsonObject
        assertEquals("rpm", rpm["channel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("RPM", "engineRPM"),
            (rpm["fallbacks"] as JsonArray).map { it.jsonPrimitive.content },
        )
        assertEquals(
            8000.0,
            rpm["range"]!!.jsonObject["max"]!!.jsonPrimitive.content.toDouble(),
            0.0,
        )
        val renderer = document["renderer"]!!.jsonObject
        assertEquals("ltgauge-draw/1", renderer["api"]!!.jsonPrimitive.content)
        val source = renderer["source"]!!.jsonPrimitive.content
        assertTrue(source.contains("function drawStatic"))
        assertTrue(source.contains("function drawDynamic"))
        assertTrue(source.contains("ctx.values"))
        assertTrue(source.contains("ctx.inputs"))
        val motion = document["motion"]!!.jsonObject
        assertEquals("ema", motion["model"]!!.jsonPrimitive.content)
        assertEquals(220.0, motion["tau_ms"]!!.jsonPrimitive.content.toDouble(), 0.0)
    }

    @Test
    fun `the segmented radial tach example has the critical threshold, spring motion and a valid painter`() {
        val heading = "## Worked example: Segmented radial tach (S2000-style)"
        val document = assertGaugeExamplePasteAccepted(heading, "segmented-tach-library")
        val data = document["data"]!!.jsonObject
        assertEquals("rpm", data["channel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("RPM"),
            (data["fallbacks"] as JsonArray).map { it.jsonPrimitive.content },
        )
        assertEquals(8100.0, data["crit"]!!.jsonPrimitive.content.toDouble(), 0.0)
        val renderer = document["renderer"]!!.jsonObject
        assertEquals("ltgauge-draw/1", renderer["api"]!!.jsonPrimitive.content)
        val source = renderer["source"]!!.jsonPrimitive.content
        assertTrue(source.contains("function drawStatic"))
        assertTrue(source.contains("function drawDynamic"))
        assertTrue(source.contains("SCALE_ANG"))
        assertEquals(
            "the dynamic phase keeps to four stroke calls",
            4,
            Regex("\\.stroke\\(\\)").findAll(source.substringAfter("function drawDynamic")).count(),
        )
        val motion = document["motion"]!!.jsonObject
        assertEquals("spring", motion["model"]!!.jsonPrimitive.content)
        assertEquals(300.0, motion["stiffness"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(0.9, motion["damping_ratio"]!!.jsonPrimitive.content.toDouble(), 1e-9)
    }

    @Test
    fun `the cluster shell example layers a shell, lamps and labels in an accepted dashboard`() {
        val heading = "## Worked example: Cluster shell with lamps and z-order"
        val text = workedExampleJson(assetText(), heading)
        val check = PastedDashboards.validate(text)
        assertTrue(
            "the cluster example was refused: ${(check as? PastedDashboards.Check.Refused)?.message}",
            check is PastedDashboards.Check.Ok,
        )
        val dashboard = (check as PastedDashboards.Check.Ok).dashboard
        val gauges = dashboard.gauges

        // A static full-page custom painter plus curated gauges, labels and lamps.
        val shell = gauges.firstOrNull { gauge ->
            val renderer = gauge["renderer"] as? JsonObject
            val source = renderer?.get("source")?.jsonPrimitive?.content ?: ""
            renderer?.get("api")?.jsonPrimitive?.content == "ltgauge-draw/1" &&
                source.contains("function drawStatic") &&
                !source.contains("function drawDynamic")
        }
        assertNotNull("the cluster carries a static shell painter", shell)
        val shellId = GaugeFiles.id(shell!!)!!
        val lamps = gauges.filter { (it["renderer"] as? JsonObject)?.get("id")?.jsonPrimitive?.content == "led" }
        assertTrue("the cluster carries artwork and text lamps: ${lamps.size}", lamps.size >= 2)

        val artLamp = lamps.firstOrNull { gauge ->
            val lamp = ((gauge["style"] as? JsonObject)?.get("lamp") as? JsonObject)
            lamp?.get("on_image") != null && lamp["off_image"] != null
        }
        assertNotNull("a lamp embeds on/off images", artLamp)
        val artStyle = (artLamp!!["style"] as JsonObject)["lamp"]!!.jsonObject
        val artAssetIds = (artLamp["assets"]!!.jsonObject["images"] as JsonArray)
            .map { it.jsonObject["id"]!!.jsonPrimitive.content }
            .toSet()
        assertTrue(artStyle["on_image"]!!.jsonPrimitive.content in artAssetIds)
        assertTrue(artStyle["off_image"]!!.jsonPrimitive.content in artAssetIds)

        val textLamp = lamps.firstOrNull { gauge ->
            val lamp = ((gauge["style"] as? JsonObject)?.get("lamp") as? JsonObject)
            lamp?.get("text_only")?.jsonPrimitive?.content == "true"
        }
        assertNotNull("a printed word lamp uses text_only", textLamp)
        assertTrue(
            "a label gauge is present",
            gauges.any { (it["renderer"] as? JsonObject)?.get("id")?.jsonPrimitive?.content == "label" },
        )

        val dash = dashboard.dash
        val page = (dash["pages"] as JsonArray).single().jsonObject
        val items = (page["items"] as JsonArray).map { it.jsonObject }
        val shellItem = items.first { it["gauge_ref"]!!.jsonPrimitive.content == shellId }
        assertEquals(0.0, shellItem["z"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals("fill", shellItem["anchor"]!!.jsonPrimitive.content)
        val shellLayout = shellItem["layout"]!!.jsonObject
        assertEquals(0.0, shellLayout["x"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(0.0, shellLayout["y"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(1.0, shellLayout["w"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(1.0, shellLayout["h"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertTrue(
            "everything layers above the shell",
            items.filter { it !== shellItem }.all { it["z"]!!.jsonPrimitive.content.toInt() > 0 },
        )

        val group = (dash["groups"] as JsonArray).single().jsonObject
        val memberRef = (group["members"] as JsonArray).single().jsonObject["gauge_ref"]!!.jsonPrimitive.content
        val member = items.first { it["gauge_ref"]!!.jsonPrimitive.content == memberRef }
        assertEquals("rpm", member["group"]!!.jsonPrimitive.content)
        val stateStyle = member["state_style"]!!.jsonObject
        for (state in listOf("low_crit", "low_warn", "normal", "warn", "crit")) {
            assertNotNull("the group member styles $state", stateStyle[state])
        }
        val zone = (member["motion_overrides"]!!.jsonObject["elements"] as JsonObject)["zone"] as JsonObject
        assertEquals(180.0, zone["fade_ms"]!!.jsonPrimitive.content.toDouble(), 0.0)

        // The app accepts it end-to-end against the active ECU definition.
        val store = LibraryStore(tmp.newFolder("cluster-library"))
        val fixture = File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()
        val donor = (store.importText(fixture) as ImportResult.Ok).entry
        val activeId = activeDefinitionId(store, donor.id)
        val staged = store.stagePasted(text, activeId)
        assertTrue(
            "the cluster example did not stage: ${(staged as? StageResult.Refused)?.message}",
            staged is StageResult.Ok,
        )
        val accepted = store.acceptStaged((staged as StageResult.Ok).staged)
        assertTrue(
            "the cluster example did not accept: ${(accepted as? AcceptResult.Failed)?.message}",
            accepted is AcceptResult.Ok,
        )
        val entry = (accepted as AcceptResult.Ok).entry
        assertEquals("cluster-shell-demo", entry.id)
        assertEquals("Cluster Shell Demo", entry.name)
        assertEquals(1, entry.pages)
        assertEquals(6, entry.gauges)
        assertEquals(6, entry.instances)
    }

    @Test
    fun `the dashboard worked example uses every document kind and the app accepts it`() {
        val text = workedExampleJson(assetText(), "## Worked example: Whole dashboard")
        val check = PastedDashboards.validate(text)
        assertTrue(
            "the dashboard example was refused: ${(check as? PastedDashboards.Check.Refused)?.message}",
            check is PastedDashboards.Check.Ok,
        )
        val dashboard = (check as PastedDashboards.Check.Ok).dashboard

        val gauges = dashboard.gauges
        val renderers = gauges.mapNotNull { gauge ->
            ((gauge["renderer"] as? JsonObject)?.get("id") as? kotlinx.serialization.json.JsonPrimitive)?.content
        }
        // Dial, bar, readout, indicator, label/pictogram, and a custom painter.
        assertTrue("a dial is present: $renderers", renderers.any { it in setOf("analog-dial", "tach", "arc-sweep", "round", "fuel-meter") })
        assertTrue("a bar is present: $renderers", renderers.any { it in setOf("h-bar", "v-bar", "segmented-bar") })
        assertTrue("a readout is present: $renderers", renderers.contains("digital-readout"))
        assertTrue("an indicator lamp is present: $renderers", renderers.contains("led"))
        assertTrue("a label or pictogram is present: $renderers", renderers.any { it == "label" || it == "pictogram" })
        assertTrue("a custom painter is present", gauges.any { gauge ->
            val renderer = gauge["renderer"] as? JsonObject
            renderer?.get("source") != null && renderer["api"]?.jsonPrimitive?.content == "ltgauge-draw/1"
        })

        val dash = dashboard.dash
        val pages = dash["pages"] as JsonArray
        assertEquals(1, pages.size)
        val page = pages.single().jsonObject
        val background = page["background"]?.jsonObject
        assertNotNull("the example has a page background colour", background?.get("color"))

        val groups = dash["groups"] as JsonArray
        assertEquals(1, groups.size)
        val group = groups.single().jsonObject
        for (boundary in listOf("low_crit", "low_warn", "warn", "crit")) {
            assertNotNull("the group has $boundary", group[boundary])
        }
        assertNotNull(group["jitter"])
        val members = group["members"] as JsonArray
        assertTrue(members.isNotEmpty())
        // The member carries all five states in state_style.
        val memberRef = members.first().jsonObject["gauge_ref"]!!.jsonPrimitive.content
        val item = (page["items"] as JsonArray).map { it.jsonObject }
            .first { it["gauge_ref"]!!.jsonPrimitive.content == memberRef }
        val stateStyle = item["state_style"]!!.jsonObject
        for (state in listOf("low_crit", "low_warn", "normal", "warn", "crit")) {
            assertNotNull("the group member styles $state", stateStyle[state])
        }

        // The app accepts it end-to-end against the active ECU definition.
        val store = LibraryStore(tmp.newFolder("dashboard-library"))
        val fixture = File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()
        val donor = (store.importText(fixture) as ImportResult.Ok).entry
        val activeId = activeDefinitionId(store, donor.id)
        val staged = store.stagePasted(text, activeId)
        assertTrue(
            "the example did not stage: ${(staged as? StageResult.Refused)?.message}",
            staged is StageResult.Ok,
        )
        val accepted = store.acceptStaged((staged as StageResult.Ok).staged)
        assertTrue(
            "the example did not accept: ${(accepted as? AcceptResult.Failed)?.message}",
            accepted is AcceptResult.Ok,
        )
        val entry = (accepted as AcceptResult.Ok).entry
        assertEquals("track-dash", entry.id)
        assertEquals("Track Dash", entry.name)
        assertEquals(1, entry.pages)
        assertEquals(6, entry.gauges)
        assertEquals(6, entry.instances)
    }

    @Test
    fun `the docs copy and the shipped asset are byte-identical`() {
        val assetFile = File(
            System.getProperty("authoring.skill")
                ?: "src/main/assets/authoring-skill.md",
        )
        val docFile = File(
            System.getProperty("authoring.skill.doc")
                ?: "../docs/authoring-skill.md",
        )
        assertTrue("authoring skill asset missing: $assetFile", assetFile.isFile)
        assertTrue("authoring skill doc missing: $docFile", docFile.isFile)
        assertTrue(
            "the shipped asset and the docs copy must be byte-identical",
            assetFile.readBytes().contentEquals(docFile.readBytes()),
        )
    }

    @Test
    fun `the skill catalogues every analog appearance and behavior field`() {
        val text = assetText()
        val flat = text.replace(Regex("\\s+"), " ")
        // Per-cluster catalogue headings (Spec #193 + #190).
        for (heading in listOf(
            "## Style and behavior field catalogue",
            "### Palette (`style.palette`)",
            "### Geometry and rings",
            "### Surround, face, bezel, effects and overlays",
            "### Scale, ticks and track",
            "### Labels, numbers, title, units and branding",
            "### Zones, markers and telltales",
            "### Needle, hub and indicators",
            "### Validation rules",
            "## Behavior fields and lifecycle",
        )) {
            assertTrue("the skill carries the catalogue section: $heading", text.contains(heading))
        }
        // Every locked appearance/behavior field from Specs #193 and #190.
        val fields = listOf(
            // Geometry and rings.
            "dial.shape", "dial.face_deg", "dial.counter_clockwise", "dial.start_deg",
            "dial.sweep_deg", "dial.center_x", "dial.center_y", "dial.margin",
            "ticks.radius", "labels.radius", "title.radius", "readout.radius",
            "track.radius", "zones.inset", "bezel.width",
            // Face, palette, bezel, effects.
            "face.material", "face.radius", "face.inset", "face.image",
            "face.image_fit", "face.image_align", "face.inset_rings",
            "bezel.style", "bezel.profile", "bezel.finish", "bezel.inner_ring",
            "palette.bezel", "palette.bezel_accent", "palette.normal",
            "effects.outer_shadow", "effects.reflection", "effects.vignette",
            "effects.text_shadow", "effects.text_outline", "effects.inner_shadow",
            // Scale, ticks, track.
            "data.scale", "data.scale.type", "data.scale.breakpoints",
            "data.value_scale", "data.value_offset", "data.multiplier",
            "ticks.major_step", "ticks.mid_step", "ticks.minor_step",
            "ticks.mid_per_major", "ticks.mid_length", "ticks.mid_width",
            "ticks.mid_colour", "ticks.minor_length", "ticks.minor_width",
            "ticks.minor_colour", "ticks.colour", "ticks.shape", "ticks.placement",
            "ticks.skip_small", "ticks.zone_colours",
            "track.visible", "track.width", "track.colour", "track.opacity",
            "track.caps",
            // Labels, title, units, branding.
            "labels.every", "labels.colour", "labels.orientation", "labels.digits",
            "labels.zone_colours", "labels.rotation", "title.text", "data.units",
            "style.branding", "branding.image", "branding.x", "branding.y",
            "branding.width", "branding.opacity",
            // Zones, markers, telltales.
            "zones.normal", "zones.redline", "zones.redline_width", "style.markers",
            "markers[].value", "markers[].input", "markers[].label",
            "markers[].colour", "markers[].shape", "markers[].radius",
            "markers[].width", "markers[].opacity", "style.telltales",
            "telltales.peak", "telltales.min",
            // Needle, hub, indicators.
            "needle.tail", "needle.hub_finish", "needle.image",
            "needle.glow", "needle.shadow", "style.indicator", "indicator.type",
            "indicator.arc_fill", "indicator.orbit", "indicator.segments",
            // Behavior fields.
            "data.peak_hold", "data.min_hold", "motion.startup_sweep",
            "startup_sweep", "duration_ms", "easing", "motion.refresh_hz",
            "stale.opacity", "stale.show_label", "stale.label", "stale.colour",
            "range.readout", "range.indicator", "range.over_colour", "range.under_colour",
        )
        for (field in fields) {
            assertTrue("the skill documents the field $field", text.contains(field))
        }
        // Mapping semantics and defaults spelled out, not left implicit.
        for (phrase in listOf(
            "Unknown fields are errors",
            "mapping descriptor",
            "display-only",
            "raw * value_scale + value_offset",
            "before** motion, thresholds/zones and",
            "strictly monotonically increasing",
            "spanning `0..1`",
            "positive domain",
            "volatile",
            "Reset telltales",
            "fail-safe off",
            "default stale treatment",
            "Inapplicable on non-circular families",
            "square face uses `face.radius`",
            "honoured by all five circular renderers",
            "lighting/lens effects are parked",
            "Secondary elements",
        )) {
            assertTrue("the skill states the rule: $phrase", flat.contains(phrase))
        }
    }

    @Test
    fun `the skill carries the photo-to-components method and three breakdowns`() {
        val text = assetText()
        val marker = "## Real-world photo → components method"
        val start = text.indexOf(marker)
        assertTrue("the photo-to-components method section exists", start >= 0)
        val nextHeading = text.indexOf("\n## ", start + marker.length)
        val section = if (nextHeading < 0) text.substring(start) else text.substring(start, nextHeading)
        for (part in listOf(
            "### Ordered observation checklist",
            "Overall form, silhouette and bezel/finish",
            "Face and artwork",
            "Scale and ticks",
            "Labels, title, units and branding",
            "Zones and markers",
            "Needle, hub and indicator type",
            "Geometry, pivot, ring radii and palette",
            "### Estimation heuristics",
            "**Angles**",
            "**Normalized radii**",
            "**Pivot/centre and sizing**",
            "**Marker and threshold values**",
            "**Colours**",
            "**Honest approximations**",
            "### Observation -> field/renderer/assets mapping",
            "Preserve gauge semantics",
            "never bake a tell-tale into face art",
            "### Photo breakdown 1 — Classic needle tach/dial",
            "### Photo breakdown 2 — Arc-fill/LED-style gauge",
            "### Photo breakdown 3 — Photo-derived cluster/custom gauge",
            "`ltgauge-draw/1`",
        )) {
            assertTrue("the photo method carries: $part", section.contains(part))
        }
        // The three breakdowns each map observations to a chosen renderer.
        assertTrue(section.contains("Chosen renderer and fields: `tach`"))
        assertTrue(section.contains("Chosen renderer and fields: `arc-sweep`"))
        assertTrue(section.contains("ship a `.gdash` cluster"))
        // Still five task worked examples; the breakdowns are not JSON examples.
        assertEquals(5, Regex("(?m)^## Worked example: ").findAll(text).count())
    }

    @Test
    fun `the painter API reference documents resolved camelCase tokens and drift fixes`() {
        val text = assetText()
        val flat = text.replace(Regex("\\s+"), " ")
        val apiStart = text.indexOf("## `ltgauge-draw/1` painter API reference")
        assertTrue("the API reference exists", apiStart >= 0)
        val apiEnd = text.indexOf("\n## ", apiStart + 1)
        val api = if (apiEnd < 0) text.substring(apiStart) else text.substring(apiStart, apiEnd)
        // Resolved tokens are camelCase in ctx.style.
        val resolved = listOf(
            "faceAccent", "lowWarn", "lowCrit", "bezelAccent",
            "counterClockwise", "startDeg", "sweepDeg", "faceDeg", "centerX",
            "centerY", "imageFit", "imageAlign", "insetRings", "innerRing",
            "outerShadow", "textShadow", "textOutline", "innerShadow",
            "minorPerMajor", "majorStep", "midStep", "minorStep",
            "midPerMajor", "midLength", "midWidth", "midColour",
            "minorLength", "minorWidth", "minorColour", "zoneColours",
            "skipSmall", "roundedCaps", "redlineWidth", "plateRadius",
            "unitInline", "hubRadius", "hubFinish", "litColour",
            "unlitColour", "showLabel", "overColour", "underColour",
            "onImage", "offImage", "offDim", "textOnly", "minValue", "peakValue",
            "liveValue", "motion", "marginAuthored", "insetAuthored",
            "shadowAuthored", "outerShadowAuthored", "zoneColour", "zoneAware",
            "radius", "readout.radius", "title.radius",
        )
        for (token in resolved) {
            assertTrue("the API reference names the resolved token $token", api.contains(token))
        }
        // Fix follow-ups pinned in the skill and API reference.
        for (phrase in listOf(
            "font-variant-numeric",
            "do not fake it",
            "Named inputs are never transformed by `data.value_scale`/`value_offset`",
            "fraction of each segment's slot, 0..1",
            "blank is never a validation error",
            "Scale & ticks owns `trim`",
            "Labels & text owns `label`,",
            "title.radius` and `readout.radius`",
            "ctx.liveValue",
            "ctx.motion",
        )) {
            assertTrue("the skill pins the review fix: $phrase", flat.contains(phrase))
        }
        assertTrue(api.contains("ctx.style") && api.contains("Resolved `ctx.style` tokens (camelCase"))
        // Drift corrections pinned.
        for (corrected in listOf(
            "Unknown fields are errors",
            "unknown renderer `id` **without** `source` is a validation error",
            "last-resort draw fallback",
            "`digital-readout`",
            "fall back to the `circular` family",
            "applies only to square/rect faces",
            "honoured by all five circular renderers",
            "not suppressed by glow",
            "Secondary elements",
            "lighting/lens effects are parked",
            "not modelled by fields",
        )) {
            assertTrue("the skill states the corrected fact: $corrected", flat.contains(corrected))
        }
        val stale = listOf(
            "Unknown fields are ignored on read",
            "falls back to a generic circular renderer",
            "accepted but ignored",
            "accepted-and-ignored",
            "accepted in schema but ignored",
            "ignored by the circular",
            "no renderer reads",
        )
        for (phrase in stale) {
            assertFalse("stale drift phrase remains: $phrase", text.contains(phrase))
        }
        // Reply-only-JSON contract stays intact.
        assertTrue(
            text.trimEnd().endsWith(
                "reply with the complete JSON object for the task — the .ltgauge gauge " +
                    "document or the .gdash dashboard bundle — and nothing else.",
            ),
        )
    }
}
