package dev.gyattodash.app

import dev.gyattodash.decoder.DefinitionFetchResult
import dev.gyattodash.decoder.DefinitionFetcher
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The Android-facing [DefinitionFetcher] (Spec #98, Ticket B item 8): plain
 * `HttpURLConnection` with timeouts, progress callbacks and cooperative
 * cancellation between reads. Network access for definitions lives only here
 * and behind the [DefinitionFetcher] seam; tests never construct this class.
 */
class UrlConnectionDefinitionFetcher(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 25_000,
    private val maxBytes: Int = 6 * 1024 * 1024,
) : DefinitionFetcher {

    override fun fetch(
        url: String,
        onProgress: (received: Long, total: Long) -> Unit,
        isCancelled: () -> Boolean,
    ): DefinitionFetchResult {
        if (isCancelled()) return DefinitionFetchResult.Cancelled
        var connection: HttpURLConnection? = null
        return try {
            val target = URL(url.trim())
            val scheme = target.protocol.lowercase()
            if (scheme != "https" && scheme != "http") {
                return DefinitionFetchResult.Failed(
                    "Unsupported URL scheme \"${target.protocol}\"; definitions must use https.",
                )
            }
            val opened = target.openConnection() as? HttpURLConnection
                ?: return DefinitionFetchResult.Failed("The URL could not be opened.")
            connection = opened
            opened.connectTimeout = connectTimeoutMs
            opened.readTimeout = readTimeoutMs
            opened.instanceFollowRedirects = true
            opened.requestMethod = "GET"
            opened.setRequestProperty("Accept", "text/plain, application/json, */*")
            opened.setRequestProperty("User-Agent", "Gyatt-O-Dash")
            val status = opened.responseCode
            if (status !in 200..299) {
                return DefinitionFetchResult.Failed("The server returned HTTP $status.")
            }
            val total = opened.contentLengthLong.takeIf { it in 1..maxBytes.toLong() }
            onProgress(0L, total ?: -1L)
            val out = ByteArrayOutputStream()
            opened.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                var received = 0L
                while (true) {
                    if (isCancelled()) {
                        opened.disconnect()
                        return DefinitionFetchResult.Cancelled
                    }
                    val read = input.read(buffer)
                    if (read < 0) break
                    received += read
                    if (received > maxBytes) {
                        return DefinitionFetchResult.Failed(
                            "The download is larger than ${maxBytes / (1024 * 1024)} MB.",
                        )
                    }
                    out.write(buffer, 0, read)
                    onProgress(received, total ?: -1L)
                }
            }
            DefinitionFetchResult.Ok(out.toByteArray(), opened.url.toString())
        } catch (e: IOException) {
            if (isCancelled()) {
                DefinitionFetchResult.Cancelled
            } else {
                DefinitionFetchResult.Failed(
                    "Could not reach the server: ${e.message ?: e::class.java.simpleName}",
                )
            }
        } catch (e: Exception) {
            DefinitionFetchResult.Failed(e.message ?: "The download failed.")
        } finally {
            connection?.disconnect()
        }
    }
}
