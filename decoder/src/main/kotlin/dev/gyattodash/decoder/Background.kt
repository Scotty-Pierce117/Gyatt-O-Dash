package dev.gyattodash.decoder

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Page backgrounds from the v2 model (ADR 0005's "page background" area):
 *
 * - `Page.background { color?, image? }`, where `color` is a CSS colour and
 *   `image` is an asset id into the dashboard's own `DashFile.assets.images`;
 * - an image travels exactly like a gauge image — base64 inside the document,
 *   `{ id, kind, data }` — so the same budgets and the same SVG safety rules
 *   apply. They mirror LibreTune's desktop validator (not linked to it).
 *
 * Everything here is pure JVM and file-agnostic: [DocumentStore] supplies the
 * write path, the editor supplies bytes from a file picker, and the host only
 * reads the document.
 */
object Backgrounds {

    /** Above this decoded size an image is accepted with a warning. */
    const val IMAGE_WARN_BYTES: Int = 256 * 1024

    /** Above this decoded size an image is refused. */
    const val MAX_IMAGE_BYTES: Int = 2 * 1024 * 1024

    /** A validated image, ready to embed as `{ id, kind, data }`. */
    data class PreparedImage(
        val id: String,
        /** `png`, `gif` or `svg` — the v2 `ImageKind` vocabulary. */
        val kind: String,
        /** Base64 payload, exactly as a gauge asset carries it. */
        val data: String,
        val bytes: Int,
        /** Non-null when the image is valid but unusually large. */
        val warning: String?,
    ) {
        fun toJson(): JsonObject = JsonObject(
            mapOf(
                "id" to JsonPrimitive(id),
                "kind" to JsonPrimitive(kind),
                "data" to JsonPrimitive(data),
            ),
        )
    }

    sealed class Check {
        data class Accepted(val image: PreparedImage) : Check()
        data class Refused(val message: String) : Check()
    }

    sealed class ColorCheck {
        /** [color] is null for "none": the page keeps the default stage colour. */
        data class Ok(val color: String?) : ColorCheck()
        data class Invalid(val message: String) : ColorCheck()
    }

    // -- image preparation ------------------------------------------------------

    /**
     * Classifies, checks and base64-embeds one image. The kind is taken from
     * the bytes, never from the file name a picker happened to supply.
     */
    fun prepare(bytes: ByteArray): Check {
        if (bytes.isEmpty()) return Check.Refused("The image is empty.")
        if (bytes.size > MAX_IMAGE_BYTES) {
            return Check.Refused(
                "The image is ${bytes.size} bytes; the dashboard budget is " +
                    "$MAX_IMAGE_BYTES bytes (2 MiB). Use a smaller image.",
            )
        }

        val kind = when {
            isPng(bytes) -> "png"
            isGif(bytes) -> "gif"
            isSvg(bytes) -> {
                val text = strictUtf8(bytes)
                    ?: return Check.Refused("The SVG is not valid UTF-8.")
                validateSvg(text)?.let { return Check.Refused(it) }
                "svg"
            }
            // The desktop model's ImageKind is png | gif | svg; a phone import
            // transcodes a JPEG to PNG before it reaches here (the file still
            // reaches desktop authoring as a valid v2 asset).
            isJpeg(bytes) ->
                return Check.Refused("JPEG is not a v2 image kind. Choose a PNG, GIF or SVG.")
            else -> return Check.Refused("That file is not a PNG, GIF or SVG image.")
        }

        val warning = if (bytes.size > IMAGE_WARN_BYTES) {
            "The image is ${bytes.size / 1024} KiB; above ${IMAGE_WARN_BYTES / 1024} KiB " +
                "it makes every export large."
        } else {
            null
        }
        return Check.Accepted(
            PreparedImage(
                id = assetIdFor(bytes),
                kind = kind,
                data = Base64.getEncoder().encodeToString(bytes),
                bytes = bytes.size,
                warning = warning,
            ),
        )
    }

    fun isPng(bytes: ByteArray): Boolean {
        val magic = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        )
        return startsWith(bytes, magic)
    }

    fun isGif(bytes: ByteArray): Boolean =
        startsWith(bytes, "GIF87a".toByteArray(StandardCharsets.US_ASCII)) ||
            startsWith(bytes, "GIF89a".toByteArray(StandardCharsets.US_ASCII))

    fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()

    fun isSvg(bytes: ByteArray): Boolean {
        val text = strictUtf8(bytes) ?: return false
        val head = text.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val lower = head.lowercase(Locale.ROOT)
        return lower.startsWith("<?xml") ||
            lower.startsWith("<svg") ||
            lower.startsWith("<!doctype svg") ||
            lower.contains("<svg")
    }

    /** A content-derived id: re-importing the same art shares one asset. */
    fun assetIdFor(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = digest.take(8).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return "bg-$hex"
    }

    private fun startsWith(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (i in prefix.indices) if (bytes[i] != prefix[i]) return false
        return true
    }

    private fun strictUtf8(bytes: ByteArray): String? = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: Exception) {
        null
    }

    // -- SVG safety (mirrors the desktop validator) -----------------------------

    /**
     * Conservative SVG check: an SVG is rendered as an image, but the same
     * document reaches exporters and the clipboard, so active content is
     * refused at the door (scripts, event handlers, `<foreignObject>`,
     * entities, external references). Returns a refusal message, or null when
     * the document is safe.
     */
    fun validateSvg(text: String): String? {
        val lower = stripXmlComments(text.lowercase(Locale.ROOT))

        // Element names are compared with their namespace prefix stripped:
        // `<svg:script>` never contains the substring `<script`, but a parser
        // reads it as the script element.
        for (name in svgElementNames(lower)) {
            if (name.substringAfterLast(':') in FORBIDDEN_ELEMENTS) {
                return "The SVG contains active content (\"<$name\")."
            }
        }
        if (lower.contains("<!entity")) {
            return "The SVG contains active content (\"<!entity\")."
        }
        if (lower.contains("javascript:")) {
            return "The SVG contains active content (\"javascript:\")."
        }

        // `@import` loads another stylesheet however it is spelled; the
        // `url(` check below only sees its first spelling.
        if (lower.contains("@import")) {
            return "The SVG references an external stylesheet (\"@import\")."
        }

        for (attribute in svgAttributes(lower)) {
            // Namespace prefixes (`xlink:href`, `ev:onload`) do not change
            // what the attribute means.
            val name = attribute.name.substringAfterLast(':')
            if (isEventAttribute(name)) {
                return "The SVG declares the event handler attribute \"${attribute.name}\"."
            }
            if (name == "href" || name == "src") {
                val value = attribute.value ?: continue
                if (hasEncodedCharacters(value)) {
                    return "The SVG encodes characters in a URL — write the URL literally."
                }
                if (isExternalReference(value)) {
                    return "The SVG references an external document — inline every resource."
                }
            }
        }

        for (value in cssUrls(lower)) {
            if (hasEncodedCharacters(value)) {
                return "The SVG encodes characters in a URL — write the URL literally."
            }
            if (isExternalReference(value)) {
                return "The SVG references an external document — inline every resource."
            }
        }
        return null
    }

    /** Elements that run code or load another document. */
    private val FORBIDDEN_ELEMENTS =
        setOf("script", "foreignobject", "iframe", "embed", "object")

    private fun stripXmlComments(lower: String): String {
        val out = StringBuilder(lower.length)
        var rest = lower
        while (true) {
            val start = rest.indexOf("<!--")
            if (start < 0) break
            out.append(rest, 0, start)
            val end = rest.indexOf("-->", start + 4)
            // An unterminated comment swallows the rest, as in the desktop.
            if (end < 0) return out.toString()
            rest = rest.substring(end + 3)
        }
        out.append(rest)
        return out.toString()
    }

    private data class SvgAttribute(val name: String, val value: String?)

    /**
     * The body of every tag (`<...>`) in a lower-cased document. Quotes are
     * respected so a `>` inside an attribute value does not end the tag early,
     * and a `<` outside quotes restarts the scan: it was text, not a tag, so a
     * stray `<` cannot swallow a real element that follows it.
     */
    private fun svgTagBodies(lower: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < lower.length) {
            if (lower[i] != '<') {
                i += 1
                continue
            }
            val bodyStart = i + 1
            var j = bodyStart
            var quote: Char? = null
            var reopened = false
            while (j < lower.length) {
                val c = lower[j]
                if (quote != null) {
                    if (c == quote) quote = null
                } else if (c == '"' || c == '\'') {
                    quote = c
                } else if (c == '<') {
                    reopened = true
                    break
                } else if (c == '>') {
                    break
                }
                j += 1
            }
            if (reopened) {
                i = j
                continue
            }
            out.add(lower.substring(bodyStart, j.coerceAtMost(lower.length)))
            i = j + 1
        }
        return out
    }

    /** The element name of every tag, namespace prefix included. */
    private fun svgElementNames(lower: String): List<String> {
        val out = ArrayList<String>()
        for (body in svgTagBodies(lower)) {
            // Closing tags, declarations (`<!...`) and processing
            // instructions (`<?...`) name no element.
            if (body.isEmpty() || body[0] == '/' || body[0] == '!' || body[0] == '?') continue
            var end = 0
            while (end < body.length &&
                !isAsciiSpace(body[end]) &&
                body[end] != '/' &&
                body[end] != '>'
            ) {
                end += 1
            }
            if (end > 0) out.add(body.substring(0, end))
        }
        return out
    }

    /** Attribute names and values of every element in a lower-cased document. */
    private fun svgAttributes(lower: String): List<SvgAttribute> {
        val out = ArrayList<SvgAttribute>()
        for (body in svgTagBodies(lower)) {
            var k = 0
            while (k < body.length && !isAsciiSpace(body[k]) && body[k] != '/' && body[k] != '>') {
                k += 1
            }
            while (k < body.length) {
                while (k < body.length && (isAsciiSpace(body[k]) || body[k] == '/')) k += 1
                val nameStart = k
                while (k < body.length &&
                    !isAsciiSpace(body[k]) &&
                    body[k] != '=' &&
                    body[k] != '/' &&
                    body[k] != '>'
                ) {
                    k += 1
                }
                if (k == nameStart) {
                    k += 1
                    continue
                }
                val name = body.substring(nameStart, k)
                while (k < body.length && isAsciiSpace(body[k])) k += 1
                var value: String? = null
                if (k < body.length && body[k] == '=') {
                    k += 1
                    while (k < body.length && isAsciiSpace(body[k])) k += 1
                    if (k < body.length && (body[k] == '"' || body[k] == '\'')) {
                        val q = body[k]
                        k += 1
                        val valueStart = k
                        while (k < body.length && body[k] != q) k += 1
                        value = body.substring(valueStart, k)
                        k += 1
                    } else {
                        val valueStart = k
                        while (k < body.length && !isAsciiSpace(body[k]) && body[k] != '>') k += 1
                        value = body.substring(valueStart, k)
                    }
                }
                out.add(SvgAttribute(name, value))
            }
        }
        return out
    }

    private fun isAsciiSpace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\r' || c == '\n'

    private fun isEventAttribute(name: String): Boolean {
        if (!name.startsWith("on")) return false
        val rest = name.substring(2)
        return rest.isNotEmpty() && rest.all { it in 'a'..'z' || it in '0'..'9' }
    }

    /**
     * True when a URL names another document: an absolute URL (`https:`,
     * `//host`, `file:`), an executable scheme, or a relative path — all of
     * which make the renderer load something that is not in this file.
     * Fragments and `data:` URIs are self-contained and allowed.
     */
    private fun isExternalReference(raw: String): Boolean {
        val value = raw.trim().trim('"', '\'')
        if (value.isEmpty()) return false
        if (value.startsWith("#")) return false
        if (value.startsWith("data:", ignoreCase = true)) return false
        return true
    }

    /**
     * Any `&#` in a URL is an entity-encoded character once an XML parser has
     * read it (`javascript&#58;` is `javascript:`), so the literal checks above
     * never see what the renderer will run.
     */
    private fun hasEncodedCharacters(value: String): Boolean = value.contains("&#")

    /** Values inside `url(...)` anywhere in the document. */
    private fun cssUrls(lower: String): List<String> {
        val out = ArrayList<String>()
        var rest = lower
        while (true) {
            val start = rest.indexOf("url(")
            if (start < 0) break
            val after = rest.substring(start + 4)
            val end = after.indexOf(')')
            if (end < 0) break
            out.add(after.substring(0, end).trim().trim('"', '\''))
            rest = after.substring(end)
        }
        return out
    }

    // -- colours ----------------------------------------------------------------

    /**
     * The dashboard's narrow colour vocabulary: `#rgb`, `#rgba`, `#rrggbb`,
     * `#rrggbbaa`, `rgb(r,g,b)`, `rgba(r,g,b,a)` and `transparent`. Blank and
     * `none` mean the background colour is absent.
     */
    fun normalizeColor(input: String?): ColorCheck {
        val value = input?.trim().orEmpty()
        if (value.isEmpty() || value.equals("none", ignoreCase = true)) {
            return ColorCheck.Ok(null)
        }
        if (value == "transparent") return ColorCheck.Ok(value)

        if (value.startsWith("#")) {
            val hex = value.substring(1)
            if (hex.length in setOf(3, 4, 6, 8) && hex.all { it.isHexDigit() }) {
                return ColorCheck.Ok(value)
            }
            return ColorCheck.Invalid(invalidColor(value))
        }

        val lower = value.lowercase(Locale.ROOT)
        if (lower.startsWith("rgb(") && lower.endsWith(")")) {
            val parts = lower.substring(4, lower.length - 1).split(',')
            if (parts.size == 3 && parts.all { it.trim().toIntOrNull()?.let { n -> n in 0..255 } == true }) {
                return ColorCheck.Ok(value)
            }
            return ColorCheck.Invalid(invalidColor(value))
        }
        if (lower.startsWith("rgba(") && lower.endsWith(")")) {
            val parts = lower.substring(5, lower.length - 1).split(',').map { it.trim() }
            if (parts.size == 4 &&
                parts.take(3).all { it.toIntOrNull()?.let { n -> n in 0..255 } == true } &&
                parts[3].toDoubleOrNull()?.isFinite() == true
            ) {
                return ColorCheck.Ok(value)
            }
            return ColorCheck.Invalid(invalidColor(value))
        }
        return ColorCheck.Invalid(invalidColor(value))
    }

    private fun invalidColor(value: String): String =
        "\"$value\" is not a CSS colour (use #rrggbb / #rrggbbaa / rgb() / rgba())."

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    // -- document shape ---------------------------------------------------------

    /** The page's `background` object, or null when the page has none. */
    fun backgroundOf(dash: JsonObject, pageId: String): JsonObject? =
        pageOf(dash, pageId)?.get("background") as? JsonObject

    fun colorOf(dash: JsonObject, pageId: String): String? =
        backgroundOf(dash, pageId).string("color")

    fun imageIdOf(dash: JsonObject, pageId: String): String? =
        backgroundOf(dash, pageId).string("image")

    /** A dashboard-owned image asset by id. */
    fun imageAsset(dash: JsonObject, id: String?): JsonObject? {
        if (id.isNullOrBlank()) return null
        val images = (dash["assets"] as? JsonObject)?.get("images") as? JsonArray ?: return null
        return images.firstOrNull { (it as? JsonObject)?.string("id") == id } as? JsonObject
    }

    /** The asset ids every page background references. */
    fun referencedImageIds(dash: JsonObject): Set<String> {
        val pages = dash["pages"] as? JsonArray ?: return emptySet()
        val out = HashSet<String>()
        for (element in pages) {
            val page = element as? JsonObject ?: continue
            (page["background"] as? JsonObject).string("image")?.let { out.add(it) }
        }
        return out
    }

    fun isImageReferenced(dash: JsonObject, id: String): Boolean = id in referencedImageIds(dash)

    /**
     * Sets one page's background. A null field is absent from the document; a
     * background with neither field is removed entirely, which is the model's
     * "no background" state. A missing page is left alone.
     */
    fun withPageBackground(
        dash: JsonObject,
        pageId: String,
        color: String?,
        image: String?,
    ): JsonObject {
        val pages = dash["pages"] as? JsonArray ?: return dash
        var matched = false
        val nextPages = pages.map { element ->
            val page = element as? JsonObject ?: return@map element
            if ((page["id"] as? JsonPrimitive)?.contentOrNull != pageId) return@map element
            matched = true
            val background = LinkedHashMap<String, JsonElement>()
            color?.takeIf { it.isNotBlank() }?.let { background["color"] = JsonPrimitive(it) }
            image?.takeIf { it.isNotBlank() }?.let { background["image"] = JsonPrimitive(it) }
            if (background.isEmpty()) {
                JsonObject(page - "background")
            } else {
                JsonObject(page + ("background" to JsonObject(background)))
            }
        }
        return if (matched) JsonObject(dash + ("pages" to JsonArray(nextPages))) else dash
    }

    /** Upserts one image into `dash.assets.images`, replacing the same id. */
    fun withImageAsset(dash: JsonObject, asset: JsonObject): JsonObject {
        val id = asset.string("id")?.takeIf { it.isNotBlank() } ?: return dash
        val assets = dash["assets"] as? JsonObject ?: JsonObject(emptyMap())
        val images = ((assets["images"] as? JsonArray)?.toMutableList() ?: mutableListOf())
        val index = images.indexOfFirst { (it as? JsonObject)?.string("id") == id }
        if (index >= 0) images[index] = asset else images.add(asset)
        val nextAssets = JsonObject(assets + ("images" to JsonArray(images)))
        return JsonObject(dash + ("assets" to nextAssets))
    }

    /** Removes an asset by id, leaving the rest of the dashboard alone. */
    fun withoutImageAsset(dash: JsonObject, id: String): JsonObject {
        val assets = dash["assets"] as? JsonObject ?: return dash
        val images = (assets["images"] as? JsonArray) ?: return dash
        val nextImages = images.filterNot { (it as? JsonObject)?.string("id") == id }
        if (nextImages.size == images.size) return dash
        val nextAssets = JsonObject(assets + ("images" to JsonArray(nextImages)))
        return JsonObject(dash + ("assets" to nextAssets))
    }

    /**
     * Clears a page's background image. The asset is pruned only when no other
     * page still references it — a dashboard's pages may share one image.
     */
    fun withoutPageBackgroundImage(dash: JsonObject, pageId: String): JsonObject {
        val oldImage = imageIdOf(dash, pageId)
        val color = colorOf(dash, pageId)
        var next = withPageBackground(dash, pageId, color = color, image = null)
        if (!oldImage.isNullOrBlank() && !isImageReferenced(next, oldImage)) {
            next = withoutImageAsset(next, oldImage)
        }
        return next
    }

    private fun pageOf(dash: JsonObject, pageId: String): JsonObject? {
        val pages = dash["pages"] as? JsonArray ?: return null
        return pages.firstOrNull {
            (it as? JsonObject)?.string("id") == pageId
        } as? JsonObject
    }

    private fun JsonObject?.string(key: String): String? =
        (this?.get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}
