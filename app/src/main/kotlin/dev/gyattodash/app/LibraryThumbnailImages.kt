package dev.gyattodash.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File

/**
 * In-memory cache and background decoder for the library rows' thumbnails
 * (issue #107). Rows read [peek] during composition (no disk IO) and call
 * [load] on Dispatchers.IO to verify the file and decode a row-sized bitmap.
 * Entries are keyed by entry id and tagged with the file token so a replaced
 * PNG invalidates the cached bitmap.
 */
internal object LibraryThumbnailImages {
    private const val MAX_CACHE_BYTES = 12 * 1024 * 1024

    private data class Entry(val token: String, val bitmap: Bitmap)

    private val cache = object : LruCache<String, Entry>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Entry): Int =
            value.bitmap.allocationByteCount.coerceAtLeast(1)
    }

    /** A bitmap already decoded for [id], if it is still in the cache. */
    fun peek(id: String): Bitmap? = cache.get(id)?.bitmap

    fun evict(id: String) {
        cache.remove(id)
    }

    /**
     * Resolves [file] and returns a decoded bitmap for [id]. Call on a
     * background dispatcher: this stats and decodes the PNG.
     */
    fun load(id: String, file: File, targetWidthPx: Int, targetHeightPx: Int): Bitmap? {
        val lastModified = runCatching { file.lastModified() }.getOrDefault(0L)
        val length = runCatching { file.length() }.getOrDefault(0L)
        val token = ThumbnailImageRules.cacheToken(file.absolutePath, lastModified, length)
        cache.get(id)?.let { cached ->
            if (cached.token == token) return cached.bitmap
        }
        val decoded = decode(file, maxOf(targetWidthPx, targetHeightPx))
        if (decoded == null) {
            cache.remove(id)
            return null
        }
        cache.put(id, Entry(token, decoded))
        return decoded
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
