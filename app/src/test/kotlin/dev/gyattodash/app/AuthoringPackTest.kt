package dev.gyattodash.app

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
 * The authoring skill (issues #69, #73): the shipped markdown asset is one
 * self-contained SKILL.md-style document with two tasks — one `.ltgauge` gauge
 * or one complete `.gdash` v2 dashboard bundle — a worked example for each,
 * and the docs copy stays identical. Both examples are accepted by the phone's
 * own reader and return path; the dashboard example uses every document kind,
 * a five-state group and a page background.
 */
class AuthoringPackTest {

    @get:Rule
    val tmp = TemporaryFolder()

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
        // Task B dashboard envelope and schema.
        assertTrue(text.contains("format_version") && text.contains("gdash"))
        assertTrue(text.contains("min_reader"))
        assertTrue(text.contains("dashboard_id"))
        assertTrue(text.contains("groups") && text.contains("jitter") && text.contains("state_style"))
        assertTrue(text.contains("members") && text.contains("gauge_ref"))
        assertTrue(text.contains("19.5:9") && text.contains("2.1667"))
        assertTrue(text.contains("placeholder"))
        assertTrue(text.contains("2 MiB") && text.contains("base64"))
        // Exactly one worked example per task.
        assertEquals(2, Regex("(?m)^## Worked example: ").findAll(text).count())
        assertTrue(text.contains("Worked example: Oil pressure dial"))
        assertTrue(text.contains("Worked example: Whole dashboard"))
        assertTrue(
            "the skill ends with the reply instruction",
            text.trimEnd().endsWith(
                "reply with the complete JSON object for the task — the .ltgauge gauge " +
                    "document or the .gdash dashboard bundle — and nothing else.",
            ),
        )
        // Self-contained: no repo-relative references.
        for (leak in listOf("app/src/", "packages/", "crates/", "docs/", "source_code/")) {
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

        // The app accepts it end-to-end against an imported Baseline-bearing source.
        val store = LibraryStore(tmp.newFolder("dashboard-library"))
        val fixture = File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()
        val donor = (store.importText(fixture) as ImportResult.Ok).entry
        val staged = store.stagePasted(text, donor.id)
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
}
