package dev.gyattodash.app

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** Lightweight, dependency-free markdown model for assistant replies (#76). */
sealed interface MarkdownBlock {
    data class Paragraph(val text: String) : MarkdownBlock
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Bullets(val items: List<String>) : MarkdownBlock
    data class Ordered(val items: List<String>) : MarkdownBlock
    data class Code(val language: String, val code: String) : MarkdownBlock
}

data class InlineSegment(
    val text: String,
    val code: Boolean = false,
    val bold: Boolean = false,
)

/** Code blocks longer than these limits start collapsed behind a summary. */
object MarkdownCodePolicy {
    const val COLLAPSE_CHARS: Int = 4_000
    const val COLLAPSE_LINES: Int = 80

    fun lineCount(code: String): Int =
        if (code.isEmpty()) 0 else code.count { it == '\n' } + 1

    fun isJsonLike(language: String, code: String): Boolean {
        val lang = language.trim().lowercase()
        if (lang in setOf("json", "jsonc", "gdash", "ltgauge")) return true
        val trimmed = code.trimStart()
        return trimmed.startsWith("{") || trimmed.startsWith("[")
    }

    fun shouldCollapse(language: String, code: String): Boolean =
        code.length > COLLAPSE_CHARS || lineCount(code) > COLLAPSE_LINES

    fun displayLanguage(language: String, code: String): String {
        val lang = language.trim()
        return when {
            lang.isNotEmpty() -> if (isJsonLike(lang, code)) "JSON" else lang
            isJsonLike(language, code) -> "JSON"
            else -> "Code"
        }
    }

    fun summary(language: String, code: String): String {
        val label = displayLanguage(language, code)
        val lines = lineCount(code)
        val lineLabel = if (lines == 1) "1 line" else "$lines lines"
        return "$label · $lineLabel · ${code.length} characters"
    }

    fun toggleLabel(language: String, code: String): String =
        if (isJsonLike(language, code)) "Show full JSON" else "Show full code"
}

private val fenceStart = Regex("^```(.*)$")
private val headingLine = Regex("^(#{1,6})\\s+(.*)$")
private val bulletLine = Regex("^\\s*[-*+]\\s+(.*)$")
private val orderedLine = Regex("^\\s*\\d+[.)]\\s+(.*)$")

/** Parses the markdown subset the authoring chat renders into blocks. */
fun parseMarkdownBlocks(text: String): List<MarkdownBlock> {
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val lines = normalized.split('\n')
    val blocks = mutableListOf<MarkdownBlock>()
    var index = 0
    while (index < lines.size) {
        val line = lines[index]
        if (line.isBlank()) {
            index += 1
            continue
        }
        val fence = fenceStart.matchEntire(line.trimStart())
        if (fence != null) {
            val language = fence.groupValues[1].trim()
            index += 1
            val code = mutableListOf<String>()
            while (index < lines.size) {
                val candidate = lines[index]
                if (candidate.trimStart().startsWith("```")) {
                    index += 1
                    break
                }
                code.add(candidate)
                index += 1
            }
            blocks.add(MarkdownBlock.Code(language, code.joinToString("\n")))
            continue
        }
        val heading = headingLine.matchEntire(line)
        if (heading != null) {
            blocks.add(
                MarkdownBlock.Heading(heading.groupValues[1].length, heading.groupValues[2].trim()),
            )
            index += 1
            continue
        }
        if (bulletLine.matches(line)) {
            val items = mutableListOf<String>()
            while (index < lines.size) {
                val match = bulletLine.matchEntire(lines[index]) ?: break
                items.add(match.groupValues[1].trim())
                index += 1
            }
            blocks.add(MarkdownBlock.Bullets(items))
            continue
        }
        if (orderedLine.matches(line)) {
            val items = mutableListOf<String>()
            while (index < lines.size) {
                val match = orderedLine.matchEntire(lines[index]) ?: break
                items.add(match.groupValues[1].trim())
                index += 1
            }
            blocks.add(MarkdownBlock.Ordered(items))
            continue
        }
        val paragraph = mutableListOf<String>()
        while (index < lines.size) {
            val candidate = lines[index]
            if (
                candidate.isBlank() ||
                fenceStart.matches(candidate.trimStart()) ||
                headingLine.matches(candidate) ||
                bulletLine.matches(candidate) ||
                orderedLine.matches(candidate)
            ) {
                break
            }
            paragraph.add(candidate.trim())
            index += 1
        }
        if (paragraph.isNotEmpty()) {
            blocks.add(MarkdownBlock.Paragraph(paragraph.joinToString("\n")))
        }
    }
    return blocks
}

/** Splits text into plain/code/bold spans for inline rendering. */
fun parseInlineMarkdown(text: String): List<InlineSegment> {
    if (text.isEmpty()) return emptyList()
    val out = mutableListOf<InlineSegment>()
    val plain = StringBuilder()
    fun flushPlain() {
        if (plain.isNotEmpty()) {
            out.add(InlineSegment(plain.toString()))
            plain.clear()
        }
    }
    var i = 0
    while (i < text.length) {
        if (text[i] == '`') {
            val end = text.indexOf('`', startIndex = i + 1)
            if (end > i + 1) {
                flushPlain()
                out.add(InlineSegment(text.substring(i + 1, end), code = true))
                i = end + 1
                continue
            }
        }
        if (i + 1 < text.length && text[i] == '*' && text[i + 1] == '*') {
            val end = text.indexOf("**", startIndex = i + 2)
            if (end > i + 2) {
                flushPlain()
                val inner = text.substring(i + 2, end)
                // Inline code inside bold stays code; bold applies to plain pieces.
                for (segment in parseInlineMarkdown(inner)) {
                    out.add(
                        if (segment.code) segment else segment.copy(bold = true),
                    )
                }
                i = end + 2
                continue
            }
        }
        plain.append(text[i])
        i += 1
    }
    flushPlain()
    return out
}

/** Renders assistant markdown (paragraphs, headings, lists, inline code, fenced code). */
@Composable
fun MarkdownContent(
    text: String,
    modifier: Modifier = Modifier,
) {
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (block in blocks) {
            when (block) {
                is MarkdownBlock.Paragraph -> InlineText(block.text)
                is MarkdownBlock.Heading -> InlineText(
                    text = block.text,
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        3 -> MaterialTheme.typography.titleSmall
                        else -> MaterialTheme.typography.labelLarge
                    },
                    fontWeight = FontWeight.SemiBold,
                )
                is MarkdownBlock.Bullets -> Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (item in block.items) {
                        Row {
                            Text("•", modifier = Modifier.width(18.dp))
                            InlineText(item, modifier = Modifier.weight(1f))
                        }
                    }
                }
                is MarkdownBlock.Ordered -> Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    block.items.forEachIndexed { index, item ->
                        Row {
                            Text("${index + 1}.", modifier = Modifier.width(24.dp))
                            InlineText(item, modifier = Modifier.weight(1f))
                        }
                    }
                }
                is MarkdownBlock.Code -> CodeBlockView(
                    language = block.language,
                    code = block.code,
                )
            }
        }
    }
}

@Composable
private fun InlineText(
    text: String,
    modifier: Modifier = Modifier,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium,
    fontWeight: FontWeight? = null,
) {
    val segments = remember(text) { parseInlineMarkdown(text) }
    val annotated = remember(segments) {
        buildAnnotatedString {
            for (segment in segments) {
                if (segment.code || segment.bold) {
                    withStyle(
                        SpanStyle(
                            fontFamily = if (segment.code) FontFamily.Monospace else null,
                            fontWeight = if (segment.bold) FontWeight.SemiBold else null,
                        ),
                    ) {
                        append(segment.text)
                    }
                } else {
                    append(segment.text)
                }
            }
        }
    }
    Text(
        text = annotated,
        modifier = modifier,
        style = if (fontWeight != null) style.copy(fontWeight = fontWeight) else style,
    )
}

/** Fenced code block: monospace, horizontal scroll, copy, long-block collapse. */
@Composable
fun CodeBlockView(
    language: String,
    code: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val collapsible = remember(language, code) {
        MarkdownCodePolicy.shouldCollapse(language, code)
    }
    var expanded by remember(language, code) { mutableStateOf(!collapsible) }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    MarkdownCodePolicy.displayLanguage(language, code),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(code))
                        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text("Copy")
                }
            }
            if (collapsible && !expanded) {
                Text(
                    MarkdownCodePolicy.summary(language, code),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { expanded = true }) {
                    Text(MarkdownCodePolicy.toggleLabel(language, code))
                }
            } else {
                val vertical = rememberScrollState()
                val horizontal = rememberScrollState()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(vertical),
                ) {
                    Text(
                        text = code,
                        modifier = Modifier
                            .horizontalScroll(horizontal)
                            .padding(vertical = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                if (collapsible) {
                    Spacer(Modifier.padding(top = 2.dp))
                    TextButton(onClick = { expanded = false }) {
                        Text("Collapse")
                    }
                }
            }
        }
    }
}
