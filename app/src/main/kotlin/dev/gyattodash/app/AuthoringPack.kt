package dev.gyattodash.app

import android.content.Context

/**
 * The shipped **authoring pack** (issue #69): the single markdown asset that
 * lets an LLM of the user's choice author gauges for this app.
 *
 * The asset is the one source of truth (also checked in at
 * `docs/authoring-pack.md`): the full document is the "Authoring prompt"
 * piece, and each `## Worked example: <name>` section is a separate copyable
 * piece for the library screen's **Author with AI** chooser. Parsing is pure
 * Kotlin so the pieces are testable without Android.
 */
object AuthoringPack {

    const val ASSET = "authoring-pack.md"

    const val PROMPT_TITLE = "Authoring prompt"

    /** One copyable piece: a heading for the chooser and the exact text shared. */
    data class Piece(val title: String, val text: String)

    /** The pack split into the chooser's pieces: the prompt first, then examples. */
    data class Contents(val prompt: Piece, val examples: List<Piece>) {
        val pieces: List<Piece> get() = listOf(prompt) + examples
    }

    /** Reads and splits the shipped asset; null when the asset is unreadable. */
    fun read(context: Context): Contents? = runCatching {
        context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { parse(it.readText()) }
    }.getOrNull()

    /**
     * Splits [markdown] into the full prompt and each worked-example section.
     * Examples are delimited by `## Worked example: <name>` headings; the
     * prompt keeps the complete document verbatim.
     */
    fun parse(markdown: String): Contents {
        val text = markdown.trim()
        val heading = Regex("(?m)^## Worked example: (.+)$")
        val matches = heading.findAll(text).toList()
        val examples = matches.mapIndexed { index, match ->
            val end = if (index + 1 < matches.size) matches[index + 1].range.first else text.length
            val title = match.groupValues[1].trim()
            Piece(
                title = "Worked example: $title",
                text = text.substring(match.range.first, end).trim(),
            )
        }
        return Contents(
            prompt = Piece(PROMPT_TITLE, text),
            examples = examples,
        )
    }
}
