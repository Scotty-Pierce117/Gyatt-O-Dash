package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The local markdown block/inline parser and long-code collapse policy (#76). */
class MarkdownTest {

    @Test
    fun `parses headings paragraphs bullets ordered lists and fenced code`() {
        val text = """
            # Title

            A paragraph with `inline` code.
            Second line.

            - one
            - two

            1. first
            2. second

            ```json
            {"a": 1}
            ```
        """.trimIndent()
        val blocks = parseMarkdownBlocks(text)
        assertEquals(
            listOf(
                MarkdownBlock.Heading(1, "Title"),
                MarkdownBlock.Paragraph("A paragraph with `inline` code.\nSecond line."),
                MarkdownBlock.Bullets(listOf("one", "two")),
                MarkdownBlock.Ordered(listOf("first", "second")),
                MarkdownBlock.Code("json", "{\"a\": 1}"),
            ),
            blocks,
        )
    }

    @Test
    fun `unclosed fence during streaming consumes the remaining lines as code`() {
        val blocks = parseMarkdownBlocks("Here:\n```gdash\n{\"kind\":\"gdash\",\n")
        assertEquals(2, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Paragraph)
        val code = blocks[1] as MarkdownBlock.Code
        assertEquals("gdash", code.language)
        assertTrue(code.code.startsWith("{\"kind\""))
    }

    @Test
    fun `inline parser marks code and bold spans and leaves unmatched markers plain`() {
        val segments = parseInlineMarkdown("Use `oilPressure` and **bold** text")
        assertEquals(
            listOf(
                InlineSegment("Use "),
                InlineSegment("oilPressure", code = true),
                InlineSegment(" and "),
                InlineSegment("bold", bold = true),
                InlineSegment(" text"),
            ),
            segments,
        )
        assertEquals(
            listOf(InlineSegment("unmatched ` tick")),
            parseInlineMarkdown("unmatched ` tick"),
        )
    }

    @Test
    fun `long blocks collapse behind a summary with JSON wording`() {
        val short = "{\"a\":1}"
        assertFalse(MarkdownCodePolicy.shouldCollapse("json", short))
        assertTrue(MarkdownCodePolicy.isJsonLike("json", short))
        assertTrue(MarkdownCodePolicy.isJsonLike("", "  {\"a\":1}"))
        assertFalse(MarkdownCodePolicy.isJsonLike("", "val x = 1"))

        val longJson = "{\n" + (1..100).joinToString("\n") { "\"k$it\": $it," } + "\n\"end\": 0\n}"
        assertTrue(MarkdownCodePolicy.shouldCollapse("json", longJson))
        val summary = MarkdownCodePolicy.summary("json", longJson)
        assertTrue(summary, summary.contains("JSON"))
        assertTrue(summary, summary.contains("lines"))
        assertTrue(summary, summary.contains("characters"))
        assertEquals("Show full JSON", MarkdownCodePolicy.toggleLabel("json", longJson))
        assertEquals("Show full code", MarkdownCodePolicy.toggleLabel("kotlin", "val x = 1"))
        assertEquals("kotlin", MarkdownCodePolicy.displayLanguage("kotlin", "val x = 1"))

        val longChars = "a".repeat(MarkdownCodePolicy.COLLAPSE_CHARS + 1)
        assertTrue(MarkdownCodePolicy.shouldCollapse("text", longChars))
    }
}
