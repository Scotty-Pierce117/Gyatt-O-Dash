package dev.gyattodash.app

import dev.gyattodash.decoder.ChannelOverride
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * One phone-side edit to one placed instance, before it lands.
 *
 * Sparse by construction: a field is present only when the user changed it.
 * Layout is normalized and snapped to [EditGeometry.GRID] when it is
 * committed — unless an aspect-shaped resize made it, which is clamped only.
 *
 * Since ADR 0004 this is a *transient* representation only: a committed edit
 * is baked into the entry's dash document (the document carries the values
 * directly) and the patch disappears. The old sidecar file is gone — this
 * type never touches the disk.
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

    /**
     * A blank name or preset means "no override", not an empty one.
     *
     * [mode] is the aspect mode the rect was made under (issue #58): the
     * free-form gesture snaps to the 1% grid, while a shaped one snapped the
     * axis it moved and derived the other side from the ratio, so it is only
     * clamped — re-snapping it here would change the shape it protects.
     */
    internal fun normalized(
        mode: AspectMode = AspectMode.Free,
        snap: Boolean = true,
    ): InstanceOverride {
        val next = copy(
            layout = layout?.let {
                if (snap && mode == AspectMode.Free) {
                    EditGeometry.normalize(it)
                } else {
                    EditGeometry.clamp(it)
                }
            },
            channel = channel?.takeIf { it.isNotBlank() },
            motion = motion?.takeIf { it.preset.isNotBlank() },
        )
        return next
    }
}

@Serializable
data class MotionOverride(val preset: String)

/**
 * The sparse per-instance edit map: page id -> `gauge_ref` -> patch.
 *
 * Identity is the instance, never the bundle. It backs the live drag preview
 * (documents plus these patches, composed in memory) and is committed —
 * baked into `dash.json` — only on gesture end or a picker choice.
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
     * The committed form: every rect snapped to the 1% grid and clamped. Live
     * drag previews deliberately keep a neighbour-aligned rect so the guide
     * line and the handle agree until the gesture commits.
     *
     * A rect made under an aspect-shaped mode is the exception: it is clamped
     * only, because the mode already snapped the axis it moved and derived the
     * other one from the gauge's ratio (see [InstanceOverride.normalized]).
     */
    fun normalized(
        mode: AspectMode = AspectMode.Free,
        snap: Boolean = true,
    ): Overrides = Overrides(
        pages.mapValues { (_, instances) ->
            instances
                .mapValues { (_, patch) -> patch.normalized(mode, snap) }
                .filterValues { !it.isEmpty }
        }.filterValues { it.isNotEmpty() },
    )

    /** Reset to Baseline for one instance (a pending patch simply disappears). */
    fun without(pageId: String, gaugeRef: String): Overrides {
        val page = pages[pageId].orEmpty().toMutableMap()
        page.remove(gaugeRef)
        val next = pages.toMutableMap()
        if (page.isEmpty()) next.remove(pageId) else next[pageId] = page
        return Overrides(next)
    }

    /** Every channel edit not yet baked, ready for the decoder seam. */
    fun channelOverrides(): List<ChannelOverride> = pages.entries
        .flatMap { (pageId, instances) ->
            instances.mapNotNull { (gaugeRef, patch) ->
                patch.channel?.let { ChannelOverride(gaugeRef, it, pageId) }
            }
        }
        // One binding per instance: two instances of a gauge are two bindings.
        .distinctBy { it.page to it.gauge }

    /** The shape [dev.gyattodash.decoder.DocumentStore] bakes, as JSON text. */
    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        val EMPTY = Overrides()

        private val json = Json {
            ignoreUnknownKeys = true
            prettyPrint = true
        }
    }
}

/** One instance's effective channel binding, read out of the dash document. */
fun JsonObject.channelOverride(): String? =
    (this["channel_override"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

/** One instance's chosen feel preset, read out of the dash document. */
fun JsonObject.motionPresetId(): String? =
    (this["motion_overrides"] as? JsonObject)
        ?.get("preset")?.let { it as? JsonPrimitive }?.contentOrNull
