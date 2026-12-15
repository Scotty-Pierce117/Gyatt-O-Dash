package dev.gyattodash.app

import dev.gyattodash.decoder.GaugeFiles
import dev.gyattodash.decoder.GaugeLibrary
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The authoring skill (issue #69 re-scope): the shipped markdown asset is one
 * self-contained SKILL.md-style document (schema, style/motion vocabulary,
 * `ltgauge-draw/1` painter reference and one worked single-gauge example), the
 * docs copy stays identical, and the worked example's JSON is accepted by the
 * phone's own reader and paste path.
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

    private fun workedExampleJson(text: String): String {
        val start = text.indexOf("## Worked example:")
        assertTrue("the skill carries a worked example", start >= 0)
        val fence = Regex("```json\\s*\\n(.*?)\\n```", RegexOption.DOT_MATCHES_ALL)
        val blocks = fence.findAll(text.substring(start)).map { it.groupValues[1] }.toList()
        assertEquals("the worked example has one complete JSON block", 1, blocks.size)
        return blocks.single()
    }

    @Test
    fun `the skill ships as an app asset with the complete kit roster`() {
        val text = assetText()
        assertTrue(text.isNotBlank())
        // SKILL.md-style front matter aimed at an external coding agent.
        assertTrue("has the skill front matter", text.startsWith("---\n"))
        assertTrue(text.contains("\nname:"))
        assertTrue(text.contains("\ndescription:"))
        // Schema and vocabulary.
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
        // Exactly one worked example walking binding, range, thresholds, style.
        assertEquals(1, Regex("(?m)^## Worked example: ").findAll(text).count())
        assertTrue(text.contains("Worked example: Oil pressure dial"))
        assertTrue(
            "the skill ends with the reply instruction",
            text.trimEnd().endsWith("reply with the complete .ltgauge JSON and nothing else."),
        )
        // Self-contained: no repo-relative references.
        for (leak in listOf("app/src/", "packages/", "crates/", "docs/", "source_code/")) {
            assertFalse("the skill leaked a repo-relative path: $leak", text.contains(leak))
        }
        assertEquals("gyatt-authoring-skill.md", AuthoringPack.SUGGESTED_NAME)
        assertEquals("authoring-skill.md", AuthoringPack.ASSET)
    }

    @Test
    fun `the docs copy and the shipped asset are the same document`() {
        assertEquals(assetText(), docsText())
    }

    @Test
    fun `the worked example's JSON is a gauge document the paste path accepts`() {
        val text = workedExampleJson(assetText())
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
}
