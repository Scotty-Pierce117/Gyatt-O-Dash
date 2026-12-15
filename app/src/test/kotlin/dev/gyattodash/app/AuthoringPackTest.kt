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
 * The authoring pack (issue #69): the shipped markdown asset is the one kit
 * (schema, style/motion vocabulary, `ltgauge-draw/1` painter reference and
 * worked single-gauge examples), the docs copy stays identical, and the
 * chooser's pieces split cleanly. Every worked example's JSON is accepted by
 * the phone's own reader and paste path.
 */
class AuthoringPackTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun assetText(): String {
        val file = File(
            System.getProperty("authoring.pack")
                ?: "src/main/assets/authoring-pack.md",
        )
        assertTrue("authoring pack asset missing: $file", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun docsText(): String {
        val file = File(
            System.getProperty("authoring.pack.doc")
                ?: "../docs/authoring-pack.md",
        )
        assertTrue("authoring pack doc missing: $file", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun `the pack ships as an app asset and mentions the painter API version`() {
        val text = assetText()
        assertTrue(text.isNotBlank())
        assertTrue("the pack names the ltgauge-draw/1 API", text.contains("ltgauge-draw/1"))
        assertTrue(text.contains("\"schema_version\": 2") || text.contains("schema_version"))
        assertTrue(text.contains("low_crit") && text.contains("low_warn"))
        assertTrue(text.contains("analog") && text.contains("racing"))
        assertTrue(
            "the pack ends with the chat reply instruction",
            text.trimEnd().endsWith("reply with the complete .ltgauge JSON and nothing else."),
        )
        // Self-contained: no repo-relative references.
        for (leak in listOf("app/src/", "packages/", "crates/", "docs/", "source_code/")) {
            assertFalse("the pack leaked a repo-relative path: $leak", text.contains(leak))
        }
    }

    @Test
    fun `the docs copy and the shipped asset are the same document`() {
        assertEquals(assetText(), docsText())
    }

    @Test
    fun `the chooser lists the authoring prompt and each worked example`() {
        val contents = AuthoringPack.parse(assetText())
        assertEquals(AuthoringPack.PROMPT_TITLE, contents.prompt.title)
        assertEquals(2, contents.examples.size)
        assertEquals(3, contents.pieces.size)
        // The full prompt carries the whole kit, examples included.
        for (example in contents.examples) {
            assertTrue(example.title, example.title.startsWith("Worked example: "))
            assertTrue(example.title, contents.prompt.text.contains(example.text))
            assertTrue(example.title, example.text.contains("\"schema_version\": 2"))
        }
        assertTrue(contents.prompt.text.contains("# ltgauge-draw/1"))
        assertTrue(contents.prompt.text.contains("Worked example: Oil pressure dial"))
        assertTrue(contents.prompt.text.contains("Worked example: Custom boost bar"))
    }

    @Test
    fun `every worked example's JSON is a gauge document the paste path accepts`() {
        val contents = AuthoringPack.parse(assetText())
        val store = LibraryStore(tmp.newFolder("library"))
        val fence = Regex("```json\\s*\\n(.*?)\\n```", RegexOption.DOT_MATCHES_ALL)
        for (example in contents.examples) {
            val blocks = fence.findAll(example.text).map { it.groupValues[1] }.toList()
            assertEquals("${example.title} has one complete JSON block", 1, blocks.size)
            val text = blocks.single()
            val document = Json.parseToJsonElement(text).jsonObject
            assertNull(example.title, GaugeFiles.problem(document, example.title))
            // The pasted gauge round-trips through the store's own paste path.
            val outcome = store.importPaletteGaugeText(text)
            assertTrue(
                "${example.title} was refused: ${(outcome as? GaugeLibrary.Outcome.Refused)?.message}",
                outcome is GaugeLibrary.Outcome.Ok,
            )
            val entry = (outcome as GaugeLibrary.Outcome.Ok).entry
            assertEquals(document, entry.document)
        }
        assertEquals(2, store.paletteEntries().size)
        assertNotNull(store.paletteEntries().firstOrNull { it.name == "Oil Pressure Dial" })
        assertNotNull(store.paletteEntries().firstOrNull { it.name == "Boost Bar" })
    }
}
