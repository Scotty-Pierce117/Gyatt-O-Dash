package dev.gyattodash.app.transport

import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.ChannelEntry
import dev.gyattodash.decoder.ChannelOverride
import dev.gyattodash.decoder.effectiveEntries

/** A contiguous run of the channel block that must be fetched. */
data class Slice(val offset: Int, val count: Int)

/**
 * The bytes a dashboard actually needs, as few requests as possible.
 *
 * The protocol takes an offset and a count, so a poll does not have to read the
 * whole 512-byte block: the Z31 dash's 22 channels live in 44 bytes across four
 * runs, which is 3.8 ms of wire time instead of 44. At 115200 that is the
 * difference between a ~20 Hz ceiling and a screen that feels live.
 *
 * Merging is deliberately generous: a gap of a few bytes costs less than another
 * request, and each request costs a USB round trip that dwarfs the bytes.
 */
object Slices {

    /** `%2c` is two hex digits, so a request cannot ask for more than this. */
    const val MAX_COUNT = 240

    /** Gaps up to this many bytes are cheaper to fetch than to skip. */
    private const val MERGE_GAP = 8

    /**
     * The bytes the dashboard's **effective** bindings need. With no
     * overrides this is today's authored closure; a remap contributes its
     * catalogue channel instead, and an expression contributes its raw inputs.
     */
    fun forBundle(
        bundle: Bundle,
        overrides: Collection<ChannelOverride> = emptyList(),
    ): List<Slice> = forManifest(bundle.effectiveEntries(overrides))

    fun forManifest(entries: List<ChannelEntry>): List<Slice> {
        val spans = entries
            .mapNotNull { entry ->
                val raw = entry.raw ?: return@mapNotNull null
                val width = widthOf(raw.type) ?: return@mapNotNull null
                if (raw.offset < 0) return@mapNotNull null
                raw.offset to raw.offset + width
            }
            .sortedBy { it.first }

        if (spans.isEmpty()) return emptyList()

        val merged = ArrayList<IntArray>()
        for ((start, end) in spans) {
            val last = merged.lastOrNull()
            if (last != null && start <= last[1] + MERGE_GAP) {
                last[1] = maxOf(last[1], end)
            } else {
                merged.add(intArrayOf(start, end))
            }
        }

        val out = ArrayList<Slice>()
        for ((start, end) in merged) {
            var at = start
            while (at < end) {
                val count = minOf(MAX_COUNT, end - at)
                out.add(Slice(at, count))
                at += count
            }
        }
        return out
    }

    fun widthOf(type: String): Int? = when (type.lowercase()) {
        "u8", "i8" -> 1
        "u16", "i16" -> 2
        "u32", "i32", "f32" -> 4
        else -> null
    }
}
