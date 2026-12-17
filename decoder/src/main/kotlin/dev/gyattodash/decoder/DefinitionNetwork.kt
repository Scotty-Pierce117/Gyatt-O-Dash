package dev.gyattodash.decoder

import java.security.MessageDigest

/**
 * The outcome of one definition-related network fetch: a manifest or an `.ini`.
 * The bytes stay in memory until verification passes; nothing is written to
 * the definition store on a failed or cancelled fetch.
 */
sealed interface DefinitionFetchResult {
    data class Ok(val bytes: ByteArray, val sourceUrl: String) : DefinitionFetchResult

    data class Failed(val message: String) : DefinitionFetchResult

    data object Cancelled : DefinitionFetchResult
}

/**
 * The network seam for definition acquisition (Spec #98, Ticket B item 8).
 *
 * Every catalogue download, manifest refresh and connected-ECU fetch goes
 * through this interface; tests supply a fake and never touch the network.
 * Implementations should report bytes received on [onProgress] (with a
 * non-positive total when the server does not send a length), stop promptly
 * when [isCancelled] turns true, and return [DefinitionFetchResult.Cancelled]
 * rather than throwing.
 */
interface DefinitionFetcher {
    fun fetch(
        url: String,
        onProgress: (received: Long, total: Long) -> Unit,
        isCancelled: () -> Boolean,
    ): DefinitionFetchResult
}

/** Checksum helpers for downloaded definitions (ADR 0009: verify the file). */
object DefinitionChecksums {
    /** Lower-case hex SHA-256 of [bytes]. */
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xFF
            out.append(HEX[value ushr 4]).append(HEX[value and 0x0F])
        }
        return out.toString()
    }

    private const val HEX = "0123456789abcdef"
}
