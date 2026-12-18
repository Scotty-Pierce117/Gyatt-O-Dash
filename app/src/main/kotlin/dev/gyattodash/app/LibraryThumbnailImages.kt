package dev.gyattodash.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * In-memory cache and background decoder for the library rows' thumbnails
 * (issue #107). Rows read [peek] during composition (no disk IO) and call
 * [load] on Dispatchers.IO to verify the file and decode a row-sized bitmap.
 * Entries are keyed by entry id + display box and tagged with the file token,
 * so a replaced PNG or density/size change invalidates the cached bitmap.
 *
 * Decoding is bounded by a small semaphore (fast flings cannot spawn unbounded
 * two-pass decodes), cooperative with coroutine cancellation around both decode
 * passes and the cache commit, and only the newest request for a key may write
 * the cache so a cancelled older decode cannot overwrite a newer bitmap.
 */
internal object LibraryThumbnailImages {
    private const val MAX_CACHE_BYTES = 12 * 1024 * 1024
    private const val MAX_CONCURRENT_DECODES = 2

    private data class Entry(val token: String, val bitmap: Bitmap)

    /** One row decode request, ordered on the main thread by [beginLoad]. */
    data class LoadRequest(val key: String, val requestId: Long)

    private val decodePermits = Semaphore(MAX_CONCURRENT_DECODES)
    private val stateLock = Any()
    private var nextRequestId = 1L
    private val latestRequests = HashMap<String, Long>()

    private val cache = object : LruCache<String, Entry>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Entry): Int =
            value.bitmap.allocationByteCount.coerceAtLeast(1)
    }

    /** A bitmap already decoded for [id]'s display box, if cached. */
    fun peek(id: String, targetWidthPx: Int, targetHeightPx: Int): Bitmap? {
        val key = ThumbnailImageRules.cacheKey(id, targetWidthPx, targetHeightPx)
        return cache.get(key)?.bitmap
    }

    /**
     * Reserves the newest decode request for [id]'s display box. Call on the
     * main thread before launching [load] off it, so request order matches
     * composition/revision order.
     */
    fun beginLoad(id: String, targetWidthPx: Int, targetHeightPx: Int): LoadRequest {
        val key = ThumbnailImageRules.cacheKey(id, targetWidthPx, targetHeightPx)
        val requestId = synchronized(stateLock) {
            val next = nextRequestId++
            latestRequests[key] = next
            next
        }
        return LoadRequest(key, requestId)
    }

    fun evict(id: String) {
        val prefix = "$id|"
        val keys = cache.snapshot().keys.filter { it.startsWith(prefix) }
        for (key in keys) cache.remove(key)
        synchronized(stateLock) {
            latestRequests.keys.removeAll { it.startsWith(prefix) }
        }
    }

    /**
     * Resolves [file] and returns a decoded bitmap for [request]. Call on a
     * background dispatcher: this stats and decodes the PNG. Returns null when
     * the file vanished, the decode failed, or a newer request superseded this
     * one; superseded/cancelled requests never write the cache.
     */
    suspend fun load(
        request: LoadRequest,
        file: File,
        targetWidthPx: Int,
        targetHeightPx: Int,
    ): Bitmap? {
        currentCoroutineContext().ensureActive()
        val token = fileToken(file)
        if (!isLatest(request)) return cache.get(request.key)?.bitmap
        cache.get(request.key)?.let { cached ->
            if (cached.token == token) return cached.bitmap
        }
        val decoded = decodePermits.withPermit {
            currentCoroutineContext().ensureActive()
            if (!isLatest(request)) return@withPermit null
            decode(file, maxOf(targetWidthPx, targetHeightPx))
        }
        currentCoroutineContext().ensureActive()
        if (decoded == null) {
            synchronized(stateLock) {
                if (latestRequests[request.key] == request.requestId) {
                    cache.remove(request.key)
                }
            }
            return null
        }
        // The file can be replaced while the PNG decodes; never commit a stale
        // frame under the new path/token.
        if (fileToken(file) != token) return null
        val committed = synchronized(stateLock) {
            if (latestRequests[request.key] != request.requestId) {
                false
            } else {
                cache.put(request.key, Entry(token, decoded))
                true
            }
        }
        return if (committed) decoded else null
    }

    private fun isLatest(request: LoadRequest): Boolean = synchronized(stateLock) {
        latestRequests[request.key] == request.requestId
    }

    private fun fileToken(file: File): String {
        val lastModified = runCatching { file.lastModified() }.getOrDefault(0L)
        val length = runCatching { file.length() }.getOrDefault(0L)
        return ThumbnailImageRules.cacheToken(file.absolutePath, lastModified, length)
    }

    private fun decode(file: File, targetMaxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = ThumbnailImageRules.sampleSize(
                bounds.outWidth,
                bounds.outHeight,
                targetMaxEdge,
            )
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }.getOrNull()
    }
}
