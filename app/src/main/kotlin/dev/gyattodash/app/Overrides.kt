package dev.gyattodash.app

import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.ChannelOverride
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/**
 * The phone-side patch to one placed instance.
 *
 * Sparse by construction: a field is present only when the user changed it.
 * Layout is normalized and snapped to [EditGeometry.GRID] before it is stored.
 */
@Serializable
data class InstanceOverride(
    val layout: LayoutRect? = null,
    val z: Int? = null,
    val channel: String? = null,
    val motion: MotionOverride? = null,
) {
    val isEmpty: Boolean
        get() = layout == null && z == null && channel == null && motion == null

    /** A blank name or preset means "no override", not an empty one. */
    internal fun normalized(): InstanceOverride {
        val next = copy(
            layout = layout?.let { EditGeometry.normalize(it) },
            channel = channel?.takeIf { it.isNotBlank() },
            motion = motion?.takeIf { it.preset.isNotBlank() },
        )
        return next
    }
}

@Serializable
data class MotionOverride(val preset: String)

/**
 * The sparse per-instance override map: page id -> `gauge_ref` -> patch.
 *
 * Identity is the instance, never the bundle. The sidecar lives beside the
 * frozen bundle and is pruned against it on import (ADR 0003).
 */
@Serializable
data class Overrides(
    val pages: Map<String, Map<String, InstanceOverride>> = emptyMap(),
) {
    fun patch(pageId: String, gaugeRef: String): InstanceOverride? = pages[pageId]?.get(gaugeRef)

    /** Adds a patch; an empty patch removes the entry instead of storing one. */
    fun with(pageId: String, gaugeRef: String, patch: InstanceOverride): Overrides {
        val page = pages[pageId].orEmpty().toMutableMap()
        if (patch.isEmpty) page.remove(gaugeRef) else page[gaugeRef] = patch
        val next = pages.toMutableMap()
        if (page.isEmpty()) next.remove(pageId) else next[pageId] = page
        return Overrides(next)
    }

    /**
     * The persisted form: every rect snapped to the 1% grid and clamped. Live
     * drag previews deliberately keep a neighbour-aligned rect so the guide
     * line and the handle agree until the gesture commits.
     */
    fun normalized(): Overrides = Overrides(
        pages.mapValues { (_, instances) ->
            instances
                .mapValues { (_, patch) -> patch.normalized() }
                .filterValues { !it.isEmpty }
        }.filterValues { it.isNotEmpty() },
    )

    /** Reset to bundle for one instance. */
    fun without(pageId: String, gaugeRef: String): Overrides {
        val page = pages[pageId].orEmpty().toMutableMap()
        page.remove(gaugeRef)
        val next = pages.toMutableMap()
        if (page.isEmpty()) next.remove(pageId) else next[pageId] = page
        return Overrides(next)
    }

    /** Every channel remap, ready for the decoder seam. A gauge appears once. */
    fun channelOverrides(): List<ChannelOverride> = pages.values
        .flatMap { instances ->
            instances.mapNotNull { (gaugeRef, patch) ->
                patch.channel?.let { ChannelOverride(gaugeRef, it) }
            }
        }
        .associateBy { it.gauge }
        .values
        .toList()

    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        val EMPTY = Overrides()

        private val json = Json {
            ignoreUnknownKeys = true
            prettyPrint = true
        }

        fun fromJson(text: String): Overrides =
            runCatching { json.decodeFromString<Overrides>(text) }.getOrDefault(EMPTY)
    }
}

/** Reads a sidecar, treating an absent or corrupt file as "no overrides". */
fun readOverrides(file: File): Overrides =
    if (!file.isFile) Overrides.EMPTY
    else runCatching { Overrides.fromJson(file.readText()) }.getOrDefault(Overrides.EMPTY)

/** Writes the sidecar; an all-reset map becomes `{}` rather than a deleted file. */
fun writeOverrides(file: File, overrides: Overrides) {
    file.parentFile?.mkdirs()
    file.writeText(overrides.normalized().toJson())
}

/**
 * Drops patches the bundle can no longer address.
 *
 * The instance is identified by `gauge_ref`, so a re-import that keeps the
 * gauge but renames or moves its page carries the patch over to the page that
 * now holds it. A ref that is gone altogether is dropped.
 */
fun Overrides.prunedFor(bundle: Bundle): Overrides {
    val pages = bundle.instanceIndex()
    if (pages.isEmpty()) return Overrides.EMPTY

    val pageOf = HashMap<String, MutableList<String>>()
    pages.forEach { (pageId, refs) ->
        refs.forEach { ref -> pageOf.getOrPut(ref) { ArrayList() }.add(pageId) }
    }

    val kept = LinkedHashMap<String, MutableMap<String, InstanceOverride>>()
    this.pages.forEach { (pageId, instances) ->
        instances.forEach { (gaugeRef, patch) ->
            val target = when {
                pages[pageId]?.contains(gaugeRef) == true -> pageId
                pageOf[gaugeRef]?.size == 1 -> pageOf.getValue(gaugeRef).single()
                else -> null
            }
            if (target != null) {
                kept.getOrPut(target) { LinkedHashMap() }[gaugeRef] = patch
            }
        }
    }
    return Overrides(kept)
}

/** page id -> the gauge refs that page carries. */
private fun Bundle.instanceIndex(): Map<String, Set<String>> {
    val dash = dashJson ?: return emptyMap()
    val root = runCatching { Json.parseToJsonElement(dash) as? JsonObject }.getOrNull()
        ?: return emptyMap()
    val pages = root["pages"] as? JsonArray ?: return emptyMap()
    val index = LinkedHashMap<String, Set<String>>()
    pages.forEach { element ->
        val page = element as? JsonObject ?: return@forEach
        val id = (page["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@forEach
        val refs = (page["items"] as? JsonArray)
            ?.mapNotNull { item ->
                ((item as? JsonObject)?.get("gauge_ref") as? JsonPrimitive)?.contentOrNull
            }
            ?.toSet()
            .orEmpty()
        index[id] = refs
    }
    return index
}
