package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The phone-side half of the renderer sandbox gate (`ltgauge-draw/1`, issue
 * #69). A gauge may carry an inline painter script in `renderer.source`; the
 * engine validates and executes it in its sandbox at render time, and this
 * gate refuses the same policy violations **before** a pasted or imported
 * gauge can enter the palette.
 *
 * It mirrors the static rules of gauge-core's `validatePainterSource`:
 *  - the source must be a non-empty string within the 64 KiB budget;
 *  - `renderer.api` must be exactly `ltgauge-draw/1`;
 *  - forbidden host/network/storage globals, reflection member names,
 *    `with` statements and dynamic `import()` are refused by name.
 *
 * Full JavaScript parsing stays the engine's job; a structurally failed
 * painter is refused here, and a syntax error is reported by the engine's own
 * validator when the renderer is first built.
 */
object PainterSource {

    const val API = "ltgauge-draw/1"

    /** Mirrors gauge-core's `MAX_RENDERER_SOURCE_BYTES` (64 KiB, UTF-8 bytes). */
    const val MAX_BYTES = 64 * 1024

    /** Mirrors gauge-core's `FORBIDDEN_GLOBALS`. */
    val FORBIDDEN_GLOBALS: Set<String> = setOf(
        "eval",
        "Function",
        "fetch",
        "XMLHttpRequest",
        "WebSocket",
        "EventSource",
        "Worker",
        "SharedWorker",
        "importScripts",
        "import",
        "require",
        "module",
        "exports",
        "process",
        "globalThis",
        "window",
        "document",
        "self",
        "top",
        "parent",
        "opens",
        "localStorage",
        "sessionStorage",
        "indexedDB",
        "caches",
        "navigator",
        "postMessage",
        "onmessage",
        "setTimeout",
        "setInterval",
        "queueMicrotask",
        "requestAnimationFrame",
        "cancelAnimationFrame",
        "Image",
        "createImageBitmap",
        "OffscreenCanvas",
        "ImageBitmap",
        "Blob",
        "File",
        "FileReader",
        "URL",
    )

    /** Mirrors gauge-core's `FORBIDDEN_MEMBERS`. */
    val FORBIDDEN_MEMBERS: Set<String> = setOf("constructor", "__proto__", "prototype")

    /**
     * Why [document]'s custom painter code cannot pass the sandbox gate, or
     * null when it carries no `renderer.source` or the source passes. The
     * refusal always names [subject] so a file import and a paste report the
     * same thing.
     */
    fun problem(document: JsonObject, subject: String = "That file"): String? {
        val renderer = document["renderer"] as? JsonObject ?: return null
        val element = renderer["source"] ?: return null
        if (element is JsonNull) return null
        val primitive = element as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            return "$subject is not a gauge document: its painter source is not text."
        }
        val source = primitive.content
        if (source.isBlank()) {
            return "$subject is not a gauge document: its painter source is empty."
        }
        val api = (renderer["api"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.contentOrNull
        if (api != API) {
            return "$subject is not a gauge document: its painter must declare " +
                "`renderer.api` \"$API\"."
        }
        val bytes = source.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_BYTES) {
            return "$subject is not a gauge document: its painter source is $bytes bytes; " +
                "the budget is $MAX_BYTES."
        }
        val code = stripCommentsAndStrings(source)
        memberProblem(code)?.let {
            return "$subject is not a gauge document: its painter $it."
        }
        tokenProblem(code)?.let {
            return "$subject is not a gauge document: its painter $it."
        }
        return null
    }

    /** `.constructor` / `.__proto__` / `.prototype` anywhere outside literals. */
    private fun memberProblem(code: String): String? {
        var i = 0
        while (i < code.length) {
            if (code[i] == '.') {
                var j = i + 1
                while (j < code.length && code[j].isWhitespace()) j++
                if (j < code.length && isIdentStart(code[j])) {
                    var end = j + 1
                    while (end < code.length && isIdentPart(code[end])) end++
                    val name = code.substring(j, end)
                    if (name in FORBIDDEN_MEMBERS) {
                        return ".$name is not allowed (reflection escape)"
                    }
                }
            }
            i++
        }
        return null
    }

    /** Forbidden globals (as identifiers, not property names) and `with`. */
    private fun tokenProblem(code: String): String? {
        var i = 0
        while (i < code.length) {
            val c = code[i]
            if (isIdentStart(c)) {
                var end = i + 1
                while (end < code.length && isIdentPart(code[end])) end++
                val name = code.substring(i, end)
                var prev = i - 1
                while (prev >= 0 && code[prev].isWhitespace()) prev--
                val isProperty = prev >= 0 && code[prev] == '.'
                if (!isProperty) {
                    if (name == "with") {
                        return "uses a `with` statement, which is not allowed in a renderer"
                    }
                    if (name in FORBIDDEN_GLOBALS) {
                        return "uses \"$name\", which is not allowed in a renderer"
                    }
                }
                i = end
            } else {
                i++
            }
        }
        return null
    }

    /**
     * Replaces comments and quoted strings with spaces (newlines kept) so a
     * forbidden word in a comment or label does not trip the gate. A template
     * literal is stripped too; code inside `${...}` is still validated by the
     * engine's parser at render time.
     */
    private fun stripCommentsAndStrings(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        while (i < source.length) {
            val c = source[i]
            val next = source.getOrNull(i + 1)
            when {
                c == '/' && next == '/' -> {
                    while (i < source.length && source[i] != '\n') {
                        out.append(' ')
                        i++
                    }
                }
                c == '/' && next == '*' -> {
                    out.append(' ').append(' ')
                    i += 2
                    while (i < source.length) {
                        if (source[i] == '*' && source.getOrNull(i + 1) == '/') {
                            out.append(' ').append(' ')
                            i += 2
                            break
                        }
                        out.append(if (source[i] == '\n') '\n' else ' ')
                        i++
                    }
                }
                c == '"' || c == '\'' || c == '`' -> {
                    val quote = c
                    out.append(' ')
                    i++
                    var closed = false
                    while (i < source.length) {
                        val ch = source[i]
                        if (ch == '\\') {
                            out.append(' ')
                            if (i + 1 < source.length) {
                                out.append(if (source[i + 1] == '\n') '\n' else ' ')
                            }
                            i += 2
                            continue
                        }
                        if (ch == quote) {
                            out.append(' ')
                            i++
                            closed = true
                            break
                        }
                        out.append(if (ch == '\n') '\n' else ' ')
                        i++
                    }
                    if (!closed) return out.toString()
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun isIdentStart(c: Char): Boolean =
        c == '_' || c == '$' || c in 'a'..'z' || c in 'A'..'Z'

    private fun isIdentPart(c: Char): Boolean =
        isIdentStart(c) || c in '0'..'9'
}
