package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.min
import kotlin.math.round

/**
 * Per-orientation dashboard layouts (Spec #112, Ticket B / issue #114).
 *
 * Every dashboard has two **orientation layouts** — its portrait layout and its
 * landscape layout. Each is an optional phone-side frame-aspect override plus
 * one normalized rect per instance on every page; pages, gauge documents,
 * bindings, groups, instance overrides and backgrounds stay shared.
 *
 * The **document layout** is the dash document's own layout (`dash.json`,
 * exported); it belongs to the dashboard's **recorded orientation**. The other
 * orientation is the phone-side **alternate layout**, stored beside the
 * documents and never exported. Until first edited the alternate layout is
 * absent and the app shows the document layout uniformly fit into the window
 * exactly as before; the first edit seeds it in the reciprocal frame with every
 * instance rect mapped through the uniform fit of the document frame.
 *
 * Everything here is pure JSON math so the phone and the tests agree.
 */
object OrientationLayouts {

    const val PORTRAIT = "portrait"
    const val LANDSCAPE = "landscape"

    private const val KIND = "gyatt-orientation-layouts"
    private const val VERSION = 1
    private val json = Json { ignoreUnknownKeys = true }

    /** A stored alternate layout: the orientation, its rects and its optional override. */
    data class AlternateLayout(
        val orientation: String,
        /** page id -> gauge_ref -> normalized rect `{x,y,w,h}`. */
        val pages: JsonObject,
        /** The phone's frame-aspect override; null means the default reciprocal. */
        val frameAspect: Double? = null,
    )

    /** The phone-side layout file's contents. Empty means no layout file is needed. */
    data class StoredLayouts(
        /** The document layout's frame-aspect override; null means the baseline default. */
        val documentFrameAspect: Double? = null,
        /** The alternate layout; null while it is still unedited. */
        val alternate: AlternateLayout? = null,
    ) {
        val isEmpty: Boolean
            get() = documentFrameAspect == null && alternate == null
    }

    /** What a window orientation resolves to on screen. */
    data class ResolvedLayout(
        /** The requested window orientation. */
        val orientation: String,
        /** The orientation whose layout is shown (always one of portrait/landscape). */
        val layoutOrientation: String,
        /** True when this is the document layout (owned by [dash] below). */
        val isDocumentLayout: Boolean,
        /** False for the still-unedited alternate fit view. */
        val edited: Boolean,
        /** The effective frame aspect the host renders. */
        val frameAspect: Double,
        /** The layout's default frame aspect (no override). */
        val frameAspectDefault: Double,
        /** The phone override for this layout, or null when at its default. */
        val frameAspectOverride: Double?,
        /** The effective dash document (shared fields plus this layout's rects). */
        val dash: JsonObject,
    )

    /** A readable orientation or null for anything else (sensor, blank, garbage). */
    fun normalizeOrientation(value: String?): String? =
        value?.trim()?.lowercase()?.takeIf { it == PORTRAIT || it == LANDSCAPE }

    /** The other orientation layout's name. */
    fun other(orientation: String): String =
        if (normalizeOrientation(orientation) == PORTRAIT) LANDSCAPE else PORTRAIT

    /** A positive finite frame aspect, or null when it cannot describe a frame. */
    fun usableAspect(aspect: Double?): Double? =
        aspect?.takeIf { it.isFinite() && it > 0.0 }

    /**
     * Which orientation layout the document layout belongs to: the recorded
     * hint (`portrait`/`landscape`) when it names one; for `sensor` or absent,
     * the shape of the document frame aspect (`>= 1` landscape, `< 1`
     * portrait; landscape when there is no usable frame).
     */
    fun documentOrientation(recordedHint: String?, documentBaselineAspect: Double): String =
        when (normalizeOrientation(recordedHint)) {
            PORTRAIT -> PORTRAIT
            LANDSCAPE -> LANDSCAPE
            else -> {
                val aspect = usableAspect(documentBaselineAspect) ?: Frames.LANDSCAPE
                if (aspect >= 1.0) LANDSCAPE else PORTRAIT
            }
        }

    /**
     * The alternate layout's default frame aspect: the reciprocal of the
     * document layout's baseline frame aspect (19.5:9 <-> 9:19.5).
     */
    fun reciprocal(aspect: Double): Double =
        1.0 / (usableAspect(aspect) ?: Frames.LANDSCAPE)

    /** The uniform fit of a document frame into a target frame, in frame units. */
    data class FitMap(
        val x: Double,
        val y: Double,
        val scaleX: Double,
        val scaleY: Double,
    )

    /**
     * Maps a normalized rect from a document frame of [documentAspect] into a
     * frame of [targetAspect], uniformly fitted and centred. A rect's pixel
     * shape is preserved exactly: `w'/h'` times the target frame's aspect
     * equals `w/h` times the document frame's aspect.
     */
    fun fitMap(documentAspect: Double, targetAspect: Double): FitMap {
        val doc = usableAspect(documentAspect) ?: Frames.LANDSCAPE
        val target = usableAspect(targetAspect) ?: Frames.LANDSCAPE
        val scaleX = min(1.0, doc / target)
        val scaleY = min(1.0, target / doc)
        return FitMap(
            x = (1.0 - scaleX) / 2.0,
            y = (1.0 - scaleY) / 2.0,
            scaleX = scaleX,
            scaleY = scaleY,
        )
    }

    /** One rect through the uniform fit. */
    fun fitCopyRect(rect: JsonObject, documentAspect: Double, targetAspect: Double): JsonObject {
        val map = fitMap(documentAspect, targetAspect)
        val x = number(rect["x"]) ?: 0.0
        val y = number(rect["y"]) ?: 0.0
        val w = number(rect["w"]) ?: 1.0
        val h = number(rect["h"]) ?: 1.0
        return rectJson(
            x = clean(map.x + x * map.scaleX),
            y = clean(map.y + y * map.scaleY),
            w = clean(w * map.scaleX),
            h = clean(h * map.scaleY),
        )
    }

    /**
     * Every instance's normalized rect in [dash] as the alternate-layout pages
     * map (`page id -> gauge_ref -> {x,y,w,h}`), without transforming them.
     */
    fun pagesFromDash(dash: JsonObject): JsonObject {
        val pages = dash["pages"] as? JsonArray ?: return JsonObject(emptyMap())
        val out = LinkedHashMap<String, JsonElement>()
        for (element in pages) {
            val page = element as? JsonObject ?: continue
            val pageId = page.string("id") ?: continue
            val items = page["items"] as? JsonArray ?: continue
            val rects = LinkedHashMap<String, JsonElement>()
            for (itemElement in items) {
                val item = itemElement as? JsonObject ?: continue
                val ref = item.string("gauge_ref") ?: continue
                val layout = item["layout"] as? JsonObject ?: defaultRect()
                rects[ref] = layout
            }
            out[pageId] = JsonObject(rects)
        }
        return JsonObject(out)
    }

    /**
     * Every instance's layout in [dash] mapped through the uniform fit from
     * [documentAspect] into [targetAspect], as the alternate-layout pages map.
     */
    fun fitCopyPages(
        dash: JsonObject,
        documentAspect: Double,
        targetAspect: Double,
    ): JsonObject {
        val pages = pagesFromDash(dash)
        val out = LinkedHashMap<String, JsonElement>()
        for ((pageId, rectsElement) in pages) {
            val rects = rectsElement as? JsonObject ?: continue
            val fitted = LinkedHashMap<String, JsonElement>()
            for ((ref, rectElement) in rects) {
                val layout = rectElement as? JsonObject ?: continue
                fitted[ref] = fitCopyRect(layout, documentAspect, targetAspect)
            }
            out[pageId] = JsonObject(fitted)
        }
        return JsonObject(out)
    }

    /** [dash] with every instance layout replaced by its fit-copy. */
    fun fitCopyDash(dash: JsonObject, documentAspect: Double, targetAspect: Double): JsonObject =
        overlayLayout(dash, fitCopyPages(dash, documentAspect, targetAspect))

    /** The alternate layout seeded by the first edit in that orientation. */
    fun seedAlternate(
        dash: JsonObject,
        alternateOrientation: String,
        documentEffectiveAspect: Double,
        alternateDefaultAspect: Double,
    ): AlternateLayout = AlternateLayout(
        orientation = normalizeOrientation(alternateOrientation) ?: LANDSCAPE,
        pages = fitCopyPages(dash, documentEffectiveAspect, alternateDefaultAspect),
        frameAspect = null,
    )

    /**
     * [dash] with instance layouts replaced by matching rects from [pages].
     * Instances without a stored rect keep their document rect mapped through
     * the uniform fit when both aspects are given, else their document rect.
     */
    fun overlayLayout(
        dash: JsonObject,
        pages: JsonObject,
        fallbackDocumentAspect: Double? = null,
        fallbackTargetAspect: Double? = null,
    ): JsonObject {
        val sourcePages = dash["pages"] as? JsonArray ?: return dash
        var changed = false
        val newPages = sourcePages.map { element ->
            val page = element as? JsonObject ?: return@map element
            val pageId = page.string("id") ?: return@map page
            val items = page["items"] as? JsonArray ?: return@map page
            val rects = pages[pageId] as? JsonObject
            var itemsChanged = false
            val newItems = items.map { itemElement ->
                val item = itemElement as? JsonObject ?: return@map itemElement
                val ref = item.string("gauge_ref") ?: return@map itemElement
                val stored = rects?.get(ref) as? JsonObject
                val nextLayout = stored ?: if (
                    fallbackDocumentAspect != null &&
                    fallbackTargetAspect != null
                ) {
                    fitCopyRect(
                        item["layout"] as? JsonObject ?: defaultRect(),
                        fallbackDocumentAspect,
                        fallbackTargetAspect,
                    )
                } else {
                    null
                } ?: return@map itemElement
                if (nextLayout === item["layout"]) return@map itemElement
                itemsChanged = true
                JsonObject(item + ("layout" to nextLayout))
            }
            if (!itemsChanged) {
                page
            } else {
                changed = true
                JsonObject(page + ("items" to JsonArray(newItems)))
            }
        }
        return if (changed) JsonObject(dash + ("pages" to JsonArray(newPages))) else dash
    }

    /**
     * [pages] cut back to the instances [dash] still carries (deleting an
     * instance or gauge removes it from both layouts).
     */
    fun prunePages(pages: JsonObject, dash: JsonObject): JsonObject {
        val sourcePages = dash["pages"] as? JsonArray ?: return JsonObject(emptyMap())
        val out = LinkedHashMap<String, JsonElement>()
        for (element in sourcePages) {
            val page = element as? JsonObject ?: continue
            val pageId = page.string("id") ?: continue
            val rects = pages[pageId] as? JsonObject ?: continue
            val items = page["items"] as? JsonArray ?: continue
            val kept = LinkedHashMap<String, JsonElement>()
            for (itemElement in items) {
                val item = itemElement as? JsonObject ?: continue
                val ref = item.string("gauge_ref") ?: continue
                rects[ref]?.let { kept[ref] = it }
            }
            if (kept.isNotEmpty()) out[pageId] = JsonObject(kept)
        }
        return JsonObject(out)
    }

    /**
     * Resolves the orientation layout to show for [orientation]: the document
     * layout in its recorded orientation, the stored alternate layout in the
     * other, or — while the alternate is still unedited — the document layout
     * with its frame uniformly fit into the window (today's fit view).
     */
    fun resolve(
        dash: JsonObject,
        stored: StoredLayouts,
        documentOrientation: String,
        documentBaselineAspect: Double,
        orientation: String,
    ): ResolvedLayout {
        val docOrientation = normalizeOrientation(documentOrientation) ?: LANDSCAPE
        val requested = normalizeOrientation(orientation) ?: docOrientation
        val baseline = usableAspect(documentBaselineAspect) ?: Frames.LANDSCAPE
        val docOverride = usableAspect(stored.documentFrameAspect)
        val docEffective = docOverride ?: baseline
        val alternateOrientation = other(docOrientation)
        if (requested == docOrientation) {
            return ResolvedLayout(
                orientation = requested,
                layoutOrientation = docOrientation,
                isDocumentLayout = true,
                edited = true,
                frameAspect = docEffective,
                frameAspectDefault = baseline,
                frameAspectOverride = docOverride,
                dash = dash,
            )
        }
        val alternate = stored.alternate
        val alternateDefault = reciprocal(baseline)
        if (alternate == null) {
            return ResolvedLayout(
                orientation = requested,
                layoutOrientation = alternateOrientation,
                isDocumentLayout = false,
                edited = false,
                frameAspect = docEffective,
                frameAspectDefault = alternateDefault,
                frameAspectOverride = null,
                dash = dash,
            )
        }
        val alternateOverride = usableAspect(alternate.frameAspect)
        val alternateEffective = alternateOverride ?: alternateDefault
        return ResolvedLayout(
            orientation = requested,
            layoutOrientation = alternateOrientation,
            isDocumentLayout = false,
            edited = true,
            frameAspect = alternateEffective,
            frameAspectDefault = alternateDefault,
            frameAspectOverride = alternateOverride,
            dash = overlayLayout(dash, alternate.pages, docEffective, alternateEffective),
        )
    }

    /** The layout file's text, or null when there is nothing to persist. */
    fun encodeStored(stored: StoredLayouts): String? {
        if (stored.isEmpty) return null
        val root = LinkedHashMap<String, JsonElement>()
        root["kind"] = JsonPrimitive(KIND)
        root["format_version"] = JsonPrimitive(VERSION)
        usableAspect(stored.documentFrameAspect)?.let { override ->
            root["document"] = JsonObject(mapOf("frame_aspect" to JsonPrimitive(override)))
        }
        stored.alternate?.let { alternate ->
            val alt = LinkedHashMap<String, JsonElement>()
            alt["orientation"] = JsonPrimitive(
                normalizeOrientation(alternate.orientation) ?: LANDSCAPE,
            )
            usableAspect(alternate.frameAspect)?.let {
                alt["frame_aspect"] = JsonPrimitive(it)
            }
            alt["pages"] = alternate.pages
            root["alternate"] = JsonObject(alt)
        }
        return JsonObject(root).toString()
    }

    /** Reads the layout file; null when the text is not a readable layout file. */
    fun decodeStored(text: String): StoredLayouts? {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return null
        if ((root["kind"] as? JsonPrimitive)?.contentOrNull != KIND) return null
        if ((root["format_version"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() != VERSION) {
            return null
        }
        val documentOverride = (root["document"] as? JsonObject)?.let { document ->
            val raw = document["frame_aspect"]
            if (raw == null) {
                null
            } else {
                usableAspect(number(raw)) ?: return null
            }
        }
        val alternate = when (val rawAlternate = root["alternate"]) {
            null -> null
            is JsonObject -> {
                val orientation = normalizeOrientation(
                    (rawAlternate["orientation"] as? JsonPrimitive)?.contentOrNull,
                ) ?: return null
                val pages = rawAlternate["pages"] as? JsonObject ?: return null
                val rawAspect = rawAlternate["frame_aspect"]
                val aspect = if (rawAspect == null) {
                    null
                } else {
                    usableAspect(number(rawAspect)) ?: return null
                }
                AlternateLayout(orientation = orientation, pages = pages, frameAspect = aspect)
            }
            else -> return null
        }
        return StoredLayouts(documentFrameAspect = documentOverride, alternate = alternate)
    }

    // -- JSON helpers -----------------------------------------------------------

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun number(value: JsonElement?): Double? =
        (value as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()

    fun rectJson(x: Double, y: Double, w: Double, h: Double): JsonObject = JsonObject(
        linkedMapOf(
            "x" to JsonPrimitive(x),
            "y" to JsonPrimitive(y),
            "w" to JsonPrimitive(w),
            "h" to JsonPrimitive(h),
        ),
    )

    private fun defaultRect(): JsonObject = rectJson(0.0, 0.0, 1.0, 1.0)

    private fun clean(value: Double): Double =
        if (value == 0.0) 0.0 else round(value * 1_000_000_000.0) / 1_000_000_000.0
}
