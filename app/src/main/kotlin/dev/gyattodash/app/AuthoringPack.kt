package dev.gyattodash.app

import android.content.Context

/**
 * The shipped **authoring skill** (issue #69 re-scope): a self-contained,
 * SKILL.md-style markdown document aimed at an external coding agent. It
 * carries the gauge schema, the style and motion vocabulary, the
 * `ltgauge-draw/1` painter API reference and one complete worked example.
 *
 * The asset `authoring-skill.md` is the one source of truth (also checked in
 * at the repository's docs copy, kept byte-identical by a test). The library's
 * **Author** action exports this single document through Save-to-Files
 * (`gyatt-authoring-skill.md`) or the system share sheet; the model's answer
 * returns as a `.ltgauge` file or through the palette's Paste gauge JSON field.
 * The same document is the lead/system prompt of **in-app authoring**.
 */
object AuthoringPack {

    const val ASSET = "authoring-skill.md"

    /** The suggested file name for Save-to-Files export. */
    const val SUGGESTED_NAME = "gyatt-authoring-skill.md"

    /** The share sheet's subject line. */
    const val SHARE_SUBJECT = "Gyatt-O-Dash gauge authoring skill"

    /** Reads the shipped skill asset; null when it is unreadable. */
    fun read(context: Context): String? = runCatching {
        context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }.getOrNull()
}
