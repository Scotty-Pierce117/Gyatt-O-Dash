package dev.gyattodash.app

import kotlin.math.roundToInt

/** Pixel size of a rendered library thumbnail. */
data class ThumbnailSize(val width: Int, val height: Int)

/**
 * A stored document set ready to render: its content fingerprint (including
 * the resolved page-frame aspect), the composed bundle served to the host, and
 * the frame aspect the host must map.
 */
data class ThumbnailDocument(
    val fingerprint: String,
    val bundleJson: String,
    val aspect: Double,
)

/** Why an entry needs a fresh thumbnail. */
enum class ThumbnailReason {
    Missing,
    Unstamped,
    Changed,
}

/** What a library entry's cached thumbnail state calls for. */
sealed interface ThumbnailDecision {
    /** No readable document (or a staged preview): nothing to render. */
    data object Unavailable : ThumbnailDecision

    /** The cached PNG matches the current documents. */
    data object Fresh : ThumbnailDecision

    /** A render is needed, for [reason]. */
    data class Render(val reason: ThumbnailReason) : ThumbnailDecision
}

/**
 * Pure thumbnail rules (issue #104): sizing, freshness stamps and the
 * missing/stale decision. Kept Android-free so every rule tests on the JVM.
 */
object ThumbnailRules {
    /**
     * Stamp format version. Bump it whenever the renderer's inputs or pose
     * change enough that old PNGs are no longer faithful; unstamped or
     * version-mismatched caches then re-render on the next library visit.
     */
    const val STAMP_VERSION = 2

    /** Longest edge of the rendered thumbnail bitmap, in pixels. */
    const val MAX_EDGE = 480

    /** The landscape panel fallback used when an aspect cannot describe a frame. */
    const val DEFAULT_ASPECT = 19.5 / 9

    private const val STAMP_PREFIX = "v$STAMP_VERSION:"

    /**
     * The thumbnail dimensions for a page-frame aspect: preserve the frame's
     * shape, fitting the longer edge inside [maxEdge]. A non-finite or
     * non-positive aspect falls back to the landscape panel shape so a render
     * never asks for a zero or absurd bitmap.
     */
    fun sizeFor(aspect: Double, maxEdge: Int = MAX_EDGE): ThumbnailSize {
        val edge = maxEdge.coerceAtLeast(1)
        val usable = if (aspect.isFinite() && aspect > 0.0) aspect else DEFAULT_ASPECT
        return if (usable >= 1.0) {
            ThumbnailSize(edge, (edge / usable).roundToInt().coerceAtLeast(1))
        } else {
            ThumbnailSize((edge * usable).roundToInt().coerceAtLeast(1), edge)
        }
    }

    /** The sidecar text recording which document fingerprint a PNG was made from. */
    fun stampFor(fingerprint: String): String = STAMP_PREFIX + fingerprint

    /** The fingerprint in a stored stamp, or null when absent/wrong version. */
    fun parseStamp(text: String?): String? {
        val clean = text?.trim().orEmpty()
        if (!clean.startsWith(STAMP_PREFIX)) return null
        return clean.removePrefix(STAMP_PREFIX).takeIf { it.isNotBlank() }
    }

    /** Whether the cached thumbnail for [fingerprint] is fresh or needs a render. */
    fun decision(
        fingerprint: String?,
        thumbnailExists: Boolean,
        stampText: String?,
    ): ThumbnailDecision {
        val current = fingerprint?.takeIf { it.isNotBlank() }
            ?: return ThumbnailDecision.Unavailable
        if (!thumbnailExists) return ThumbnailDecision.Render(ThumbnailReason.Missing)
        val stamped = parseStamp(stampText)
            ?: return ThumbnailDecision.Render(ThumbnailReason.Unstamped)
        if (stamped != current) return ThumbnailDecision.Render(ThumbnailReason.Changed)
        return ThumbnailDecision.Fresh
    }
}

/**
 * Pure rules for the library rows' decoded-thumbnail image cache (issue #107):
 * the cache token that detects a replaced PNG and the power-of-two decode
 * downsampling for the row's display box. Kept Android-free so both test on
 * the JVM.
 */
object ThumbnailImageRules {
    /** The identity of one cached bitmap: a replaced file gets a new token. */
    fun cacheToken(filePath: String, lastModified: Long, byteCount: Long): String =
        "$filePath:$lastModified:$byteCount"

    /**
     * The cache key for one row's decoded bitmap: the entry id plus the
     * display box the bitmap is sampled for, so a density or display-size
     * change never reuses a differently sampled bitmap.
     */
    fun cacheKey(id: String, targetWidthPx: Int, targetHeightPx: Int): String =
        "$id|${targetWidthPx.coerceAtLeast(1)}x${targetHeightPx.coerceAtLeast(1)}"

    /**
     * The largest power-of-two `inSampleSize` whose decoded longest edge is
     * still at least [targetMaxEdge]. Unusable dimensions or a target no
     * smaller than the source decode at full resolution (1).
     */
    fun sampleSize(sourceWidth: Int, sourceHeight: Int, targetMaxEdge: Int): Int {
        if (sourceWidth <= 0 || sourceHeight <= 0 || targetMaxEdge <= 0) return 1
        val ratio = maxOf(sourceWidth, sourceHeight) / targetMaxEdge
        return if (ratio <= 1) 1 else Integer.highestOneBit(ratio)
    }
}

/** One queued/active thumbnail render: the entry id and the document fingerprint it renders. */
data class ThumbnailTicket(val id: String, val fingerprint: String)

/** How a render finished relative to the documents it was asked to draw. */
enum class ThumbnailOutcome {
    /** The PNG was committed for the ticket's fingerprint. */
    Written,

    /** The documents changed while rendering; the result was discarded. */
    Stale,

    /** The render failed for this fingerprint. */
    Failed,
}

/**
 * Pure single-worker render queue (issue #104): at most one active ticket, a
 * deduplicated pending queue in library order, and per-fingerprint failure
 * memory so a broken document cannot spin forever. A document change (a new
 * fingerprint for the same id) always retries; a reconciliation removes work
 * for entries that no longer need it.
 */
class ThumbnailRenderQueue {
    private var active: ThumbnailTicket? = null
    private val latest = LinkedHashMap<String, ThumbnailTicket>()
    private val pending = LinkedHashMap<String, ThumbnailTicket>()
    private val failed = HashMap<String, String>()

    fun activeTicket(): ThumbnailTicket? = active

    fun pendingTickets(): List<ThumbnailTicket> = pending.values.toList()

    /** The fingerprints that failed and will not be retried while unchanged. */
    fun failedTickets(): Map<String, String> = failed.toMap()

    /** Re-enables previously failed fingerprints (e.g. on a fresh library visit). */
    fun clearFailures() {
        failed.clear()
    }

    /**
     * Reconciles the queue with the tickets that currently need rendering:
     * drops pending work that is no longer needed or whose fingerprint moved,
     * forgets failures that no longer apply, and enqueues new work in order.
     */
    fun sync(needed: List<ThumbnailTicket>) {
        latest.clear()
        for (ticket in needed) latest[ticket.id] = ticket

        val pendingIterator = pending.entries.iterator()
        while (pendingIterator.hasNext()) {
            val entry = pendingIterator.next()
            if (latest[entry.key] != entry.value) pendingIterator.remove()
        }
        val failedIterator = failed.entries.iterator()
        while (failedIterator.hasNext()) {
            val entry = failedIterator.next()
            if (latest[entry.key]?.fingerprint != entry.value) failedIterator.remove()
        }
        for (ticket in needed) {
            val currentActive = active
            if (currentActive?.id == ticket.id &&
                currentActive.fingerprint == ticket.fingerprint
            ) {
                continue
            }
            if (failed[ticket.id] == ticket.fingerprint) continue
            if (pending[ticket.id] == ticket) continue
            pending[ticket.id] = ticket
        }
    }

    /** Starts and returns the next pending ticket, or null when none can start. */
    fun take(): ThumbnailTicket? {
        if (active != null) return null
        val iterator = pending.entries.iterator()
        if (!iterator.hasNext()) return null
        val next = iterator.next()
        iterator.remove()
        active = next.value
        return next.value
    }

    /** Completes [ticket] with [outcome], requeueing newer work when needed. */
    fun finish(ticket: ThumbnailTicket, outcome: ThumbnailOutcome) {
        if (active != ticket) return
        active = null
        val latestTicket = latest[ticket.id]
        when (outcome) {
            ThumbnailOutcome.Written -> {
                failed.remove(ticket.id)
                if (latestTicket != null && latestTicket.fingerprint != ticket.fingerprint) {
                    pending[ticket.id] = latestTicket
                }
            }
            ThumbnailOutcome.Stale -> {
                failed.remove(ticket.id)
                if (latestTicket != null) pending[ticket.id] = latestTicket
            }
            ThumbnailOutcome.Failed -> {
                if (latestTicket?.fingerprint == ticket.fingerprint) {
                    failed[ticket.id] = ticket.fingerprint
                } else if (latestTicket != null) {
                    pending[ticket.id] = latestTicket
                }
            }
        }
    }
}
