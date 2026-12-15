package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.security.SecureRandom
import kotlin.math.round

/**
 * The gauge document's own facts (issue #65): what makes a document one the
 * format reads, the curated **type starters** the palette offers, and the fresh
 * identity an added gauge is given.
 *
 * A saved gauge is a `.ltgauge` document — `schema_version`, `id`, `name`,
 * `data`, `renderer` and the optional `style`/`motion`/`assets` partials. This
 * object is deliberately the only place the phone authorises such a document,
 * so the library reader and the add-to-dash path refuse the same things by the
 * same words.
 */
object GaugeFiles {

    /** The name cap every library surface shares (the dashboard name's cap). */
    const val MAX_NAME_LENGTH = 64

    /**
     * The fourteen curated renderer ids, in the engine's order.
     *
     * Mirrored from gauge-core's generated `BUILTIN_RENDERERS`
     * (`packages/gauge-core/src/generated/constants.ts`, itself generated from
     * the Rust source of truth). `GaugeFilesTest` pins the list; the host
     * harness pins the vendored engine's copy, so a re-vendor that adds a
     * renderer fails a gate rather than silently leaving the palette short.
     */
    val STARTER_RENDERERS: List<String> = listOf(
        "analog-dial",
        "tach",
        "arc-sweep",
        "round",
        "h-bar",
        "v-bar",
        "segmented-bar",
        "digital-readout",
        "trend",
        "histogram",
        "fuel-meter",
        "led",
        "label",
        "pictogram",
    )

    /** The human-facing starter name for a curated renderer. */
    fun starterLabel(renderer: String): String = when (renderer) {
        "analog-dial" -> "Analog dial"
        "tach" -> "Tachometer"
        "arc-sweep" -> "Arc sweep"
        "round" -> "Round gauge"
        "h-bar" -> "Horizontal bar"
        "v-bar" -> "Vertical bar"
        "segmented-bar" -> "Segmented bar"
        "digital-readout" -> "Digital readout"
        "trend" -> "Trend"
        "histogram" -> "Histogram"
        "fuel-meter" -> "Fuel meter"
        "led" -> "Indicator lamp"
        "label" -> "Label"
        "pictogram" -> "Pictogram"
        else -> renderer
    }

    /**
     * A blank gauge document for one curated renderer: an unbound channel, a
     * neutral 0..100 scale, and no style or motion partial at all, so the
     * engine's family defaults are what the first frame shows. A fresh ULID
     * makes every tap a different gauge.
     */
    fun starter(renderer: String): JsonObject? {
        if (renderer !in STARTER_RENDERERS) return null
        return JsonObject(
            linkedMapOf(
                "schema_version" to JsonPrimitive(2),
                "id" to JsonPrimitive(newId()),
                "name" to JsonPrimitive(starterLabel(renderer)),
                "data" to JsonObject(
                    linkedMapOf(
                        "channel" to JsonPrimitive(""),
                        "range" to JsonObject(
                            linkedMapOf(
                                "min" to JsonPrimitive(0),
                                "max" to JsonPrimitive(100),
                            ),
                        ),
                    ),
                ),
                "renderer" to JsonObject(mapOf("id" to JsonPrimitive(renderer))),
            ),
        )
    }

    /** The document's `id`, or null when it carries none. */
    fun id(document: JsonObject): String? =
        (document["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** The document's `name`, or null when it carries none. */
    fun name(document: JsonObject): String? =
        (document["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** The document's renderer id, or null when it carries none. */
    fun rendererId(document: JsonObject): String? =
        ((document["renderer"] as? JsonObject)?.get("id") as? JsonPrimitive)
            ?.contentOrNull
            ?.takeIf { it.isNotBlank() }

    /**
     * Why [document] is not a gauge document the format reads, or null when it
     * is one. The name in the message is the file's, so a refused import says
     * which file it refused.
     *
     * A dashboard bundle and a gauge document are both JSON, so the envelope
     * keys (`kind`, `pages`) are refused first: "that file is a dashboard" is a
     * different repair from "that gauge is damaged".
     */
    fun problem(document: JsonObject, subject: String = "That file"): String? {
        if (document["kind"] != null || document["pages"] is JsonArray) {
            return "$subject is a dashboard, not a gauge document (.ltgauge)."
        }
        val schema = (document["schema_version"] as? JsonPrimitive)?.intOrNull
        if (schema != 2) {
            return "$subject is not a gauge document: `schema_version` is not 2."
        }
        val id = id(document)
            ?: return "$subject is not a gauge document: it has no `id`."
        if (!FILE_ID_PATTERN.matches(id)) {
            return "$subject is not a gauge document: its id \"$id\" is not a safe document name."
        }
        if (name(document) == null) {
            return "$subject is not a gauge document: it has no `name`."
        }
        val data = document["data"] as? JsonObject
            ?: return "$subject is not a gauge document: it has no `data` object."
        if (data["channel"] !is JsonPrimitive) {
            return "$subject is not a gauge document: its `data.channel` is missing."
        }
        val range = data["range"] as? JsonObject
            ?: return "$subject is not a gauge document: it has no `data.range`."
        val min = (range["min"] as? JsonPrimitive)?.doubleOrNull
        val max = (range["max"] as? JsonPrimitive)?.doubleOrNull
        if (min == null || max == null || !min.isFinite() || !max.isFinite()) {
            return "$subject is not a gauge document: its range is not two numbers."
        }
        if (rendererId(document) == null) {
            return "$subject is not a gauge document: it has no `renderer.id`."
        }
        // The thresholds are optional, but a present one must be finite and
        // the set must ascend low_crit < low_warn < warn < crit — the same
        // rule the model validator and the factory seed apply. A pasted
        // document with NaN/Infinity or an out-of-order set is refused here
        // exactly as a file import is.
        Thresholds.problem(Thresholds.of(data))?.let {
            val sentence = if (it.endsWith(".")) it else "$it."
            return "$subject is not a gauge document: $sentence"
        }
        // A source-bearing renderer is sandbox-gated before it enters the
        // palette (issue #69): the same rule file import and paste share.
        PainterSource.problem(document, subject)?.let { return it }
        return null
    }

    /** The same document with its `name` replaced, field order preserved. */
    fun withName(document: JsonObject, name: String): JsonObject =
        JsonObject(document + ("name" to JsonPrimitive(name)))

    /** The same document with its `id` replaced, field order preserved. */
    fun withId(document: JsonObject, id: String): JsonObject =
        JsonObject(document + ("id" to JsonPrimitive(id)))

    /**
     * The file name the Save-to-Files picker suggests for an exported gauge:
     * the gauge's name and the format's own extension. Path separators and the
     * characters Windows reserves become `-`, so a name can never ask the
     * picker for a directory.
     */
    fun exportFileName(name: String): String {
        val safe = name.trim()
            .map { char ->
                if (char in "\\/:*?\"<>|" || char.code < 0x20) '-' else char
            }
            .joinToString("")
            .trim()
            .take(MAX_NAME_LENGTH)
            .trim()
        return (safe.ifEmpty { "gauge" }) + ".ltgauge"
    }

    /**
     * A fresh gauge id. The format's own identity is a ULID (26 Crockford
     * base32 characters) and LibreTune validates it on import, so the phone
     * mints the same shape rather than a slug: a starter added here must still
     * be a gauge a desktop can read.
     */
    fun newId(): String {
        val chars = CharArray(26)
        var time = System.currentTimeMillis() and ULID_TIME_MASK
        for (index in 9 downTo 0) {
            chars[index] = ULID_ALPHABET[(time and 31L).toInt()]
            time = time ushr 5
        }
        val random = ByteArray(10)
        RANDOM.nextBytes(random)
        var bit = 0
        for (index in 10 until 26) {
            var value = 0
            repeat(5) {
                val byte = random[bit ushr 3].toInt() and 0xFF
                value = (value shl 1) or ((byte ushr (7 - (bit and 7))) and 1)
                bit++
            }
            chars[index] = ULID_ALPHABET[value]
        }
        return String(chars)
    }

    /** A grid-snapped placement at the page frame's centre. */
    fun centrePlacement(width: Double = 0.24, height: Double = 0.24): Placement {
        val w = snap(width.coerceIn(0.02, 1.0))
        val h = snap(height.coerceIn(0.02, 1.0))
        return Placement(snap((1.0 - w) / 2.0), snap((1.0 - h) / 2.0), w, h)
    }

    /** Why a placement cannot describe an on-page rect, or null when it can. */
    fun placementProblem(placement: Placement): String? {
        val numbers = listOf(placement.x, placement.y, placement.w, placement.h)
        if (numbers.any { !it.isFinite() }) return "The new gauge's placement is not a rectangle."
        if (placement.w <= 0.0 || placement.h <= 0.0) {
            return "The new gauge's placement has no size."
        }
        if (placement.x < 0.0 || placement.y < 0.0 ||
            placement.x + placement.w > 1.0 + EPSILON ||
            placement.y + placement.h > 1.0 + EPSILON
        ) {
            return "The new gauge's placement does not fit on the page."
        }
        return null
    }

    /** One instance's normalized rect, the shape the dash document stores. */
    data class Placement(val x: Double, val y: Double, val w: Double, val h: Double) {
        fun toJson(): JsonObject = JsonObject(
            linkedMapOf(
                "x" to JsonPrimitive(x),
                "y" to JsonPrimitive(y),
                "w" to JsonPrimitive(w),
                "h" to JsonPrimitive(h),
            ),
        )
    }

    private fun snap(value: Double): Double =
        round(value / GRID) * GRID

    /** The placement grid the dash document stores (1%). */
    private const val GRID = 0.01

    private const val EPSILON = 1e-9

    private const val ULID_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    /** 48 bits of millisecond time; ULID's first ten characters. */
    private const val ULID_TIME_MASK = 0xFFFFFFFFFFFFL

    private val RANDOM = SecureRandom()
}
