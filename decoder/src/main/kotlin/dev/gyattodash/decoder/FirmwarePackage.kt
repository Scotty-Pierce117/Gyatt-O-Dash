package dev.gyattodash.decoder

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** Bounded-memory limits for reading a user-picked firmware package archive. */
data class PackageLimits(
    val maxArchiveBytes: Int = 16 * 1024 * 1024,
    val maxIniBytes: Int = 4 * 1024 * 1024,
    val maxCandidates: Int = 64,
    val maxTotalUncompressedBytes: Long = 64L * 1024 * 1024,
)

/** Metadata for one `.ini` entry found inside a firmware package (no text retained). */
data class PackageIniCandidate(
    val entryPath: String,
    val fileName: String,
    val signature: String? = null,
    val family: EcuFamily? = null,
    val error: String? = null,
)

sealed interface PackageScanResult {
    data class Ok(val candidates: List<PackageIniCandidate>) : PackageScanResult
    data class Failed(val message: String) : PackageScanResult
}

sealed interface PackageReadResult {
    data class Ok(val text: String) : PackageReadResult
    data class Failed(val message: String) : PackageReadResult
}

/**
 * Pure-JVM firmware-package reader (issue #110): streams the user's `.zip`
 * bytes in memory, never extracts to disk, lists `.ini` candidates cheaply and
 * reads only the chosen entry's full text. All failures are friendly messages.
 */
object FirmwarePackage {

    private const val BUFFER_SIZE = 8192
    private const val MISSING_SIGNATURE = "No [MegaTune] signature line."

    private class LimitExceeded(message: String) : Exception(message)

    private class EntryWalk(val limits: PackageLimits) {
        var totalUncompressed = 0L

        fun readEntry(
            zip: ZipInputStream,
            name: String,
            collect: Boolean,
            buffer: ByteArray,
        ): ByteArray? {
            val out = if (collect) ByteArrayOutputStream() else null
            var entryBytes = 0L
            while (true) {
                val read = zip.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                totalUncompressed += read
                if (totalUncompressed > limits.maxTotalUncompressedBytes) {
                    throw LimitExceeded(
                        "The firmware package expands to more than " +
                            "${limits.maxTotalUncompressedBytes} bytes when read.",
                    )
                }
                if (out != null) {
                    entryBytes += read
                    if (entryBytes > limits.maxIniBytes) {
                        throw LimitExceeded(
                            "The .ini entry \"$name\" is too large " +
                                "(over ${limits.maxIniBytes} bytes).",
                        )
                    }
                    out.write(buffer, 0, read)
                }
            }
            return out?.toByteArray()
        }
    }

    fun looksLikeZip(bytes: ByteArray): Boolean =
        bytes.size >= 2 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte()

    private fun archiveProblem(bytes: ByteArray, limits: PackageLimits): String? = when {
        bytes.size > limits.maxArchiveBytes ->
            "The firmware package is too large (${bytes.size} bytes); " +
                "the limit is ${limits.maxArchiveBytes} bytes."
        bytes.isEmpty() ->
            "The firmware package is empty."
        !looksLikeZip(bytes) ->
            "The selected file is not a ZIP archive."
        else -> null
    }

    private fun zipFailure(error: Throwable): String {
        val detail = error.message.orEmpty()
        val lower = detail.lowercase()
        if ("encrypt" in lower || "password" in lower) {
            return "The firmware package is encrypted and cannot be read."
        }
        val suffix = detail.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        return "The firmware package is corrupt or not a valid ZIP archive$suffix."
    }

    private fun baseName(path: String): String {
        val cut = path.lastIndexOfAny(charArrayOf('/', '\\'))
        return if (cut >= 0) path.substring(cut + 1) else path
    }

    private fun isDirectoryEntry(name: String, entry: java.util.zip.ZipEntry): Boolean =
        entry.isDirectory || name.endsWith("/") || name.endsWith("\\")

    private fun isSkippedPath(name: String, fileName: String): Boolean {
        if (fileName.startsWith("._")) return true
        val segments = name.replace('\\', '/').split('/')
        return segments.any { it.equals("__MACOSX", ignoreCase = true) }
    }

    private fun hasLocalFileHeaderPrefix(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()

    /**
     * Shared bounded zip walk: enforces archive/caps, catches zip failures and
     * lets each caller read entries and return early with its own result type.
     * A null callback return continues to the next entry.
     */
    private fun <T> walkZip(
        bytes: ByteArray,
        limits: PackageLimits,
        onFailure: (String) -> T,
        onEntry: (
            zip: ZipInputStream,
            name: String,
            fileName: String,
            buffer: ByteArray,
            walk: EntryWalk,
        ) -> T?,
    ): T? {
        archiveProblem(bytes, limits)?.let { return onFailure(it) }
        var sawEntry = false
        return try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                val buffer = ByteArray(BUFFER_SIZE)
                val walk = EntryWalk(limits)
                var early: T? = null
                while (true) {
                    val entry = zip.nextEntry ?: break
                    sawEntry = true
                    val name = entry.name ?: ""
                    if (isDirectoryEntry(name, entry)) {
                        zip.closeEntry()
                        continue
                    }
                    early = onEntry(zip, name, baseName(name), buffer, walk)
                    if (early != null) break
                    zip.closeEntry()
                }
                if (early != null) {
                    early
                } else if (!sawEntry && hasLocalFileHeaderPrefix(bytes)) {
                    onFailure(
                        "The firmware package is corrupt or not a valid ZIP archive (truncated header).",
                    )
                } else {
                    null
                }
            }
        } catch (e: LimitExceeded) {
            onFailure(e.message ?: "The firmware package is too large.")
        } catch (e: ZipException) {
            onFailure(zipFailure(e))
        } catch (e: IOException) {
            onFailure(zipFailure(e))
        } catch (e: IllegalArgumentException) {
            onFailure(zipFailure(e))
        }
    }

    fun scan(bytes: ByteArray, limits: PackageLimits = PackageLimits()): PackageScanResult {
        val candidates = ArrayList<PackageIniCandidate>()
        val early = walkZip<PackageScanResult>(
            bytes = bytes,
            limits = limits,
            onFailure = { PackageScanResult.Failed(it) },
        ) { zip, name, fileName, buffer, walk ->
            val isIni = fileName.endsWith(".ini", ignoreCase = true)
            val collect = isIni && !isSkippedPath(name, fileName)
            if (collect && candidates.size >= limits.maxCandidates) {
                PackageScanResult.Failed(
                    "The firmware package contains more than ${limits.maxCandidates} .ini files.",
                )
            } else {
                val data = walk.readEntry(zip, name, collect, buffer)
                if (collect && data != null) {
                    val text = IniDefinitionParser.decodeBytes(data)
                    val signature = IniDefinitionParser.peekSignature(text)
                    candidates.add(
                        if (signature == null) {
                            PackageIniCandidate(
                                entryPath = name,
                                fileName = fileName,
                                signature = null,
                                family = null,
                                error = MISSING_SIGNATURE,
                            )
                        } else {
                            PackageIniCandidate(
                                entryPath = name,
                                fileName = fileName,
                                signature = signature,
                                family = DefinitionMatching.detectFamily(signature),
                                error = null,
                            )
                        },
                    )
                }
                null
            }
        }
        if (early != null) return early
        if (candidates.isEmpty()) {
            return PackageScanResult.Failed("The firmware package contains no .ini files.")
        }
        return PackageScanResult.Ok(candidates)
    }

    fun readIni(
        bytes: ByteArray,
        entryPath: String,
        limits: PackageLimits = PackageLimits(),
    ): PackageReadResult {
        val early = walkZip<PackageReadResult>(
            bytes = bytes,
            limits = limits,
            onFailure = { PackageReadResult.Failed(it) },
        ) { zip, name, _, buffer, walk ->
            if (name == entryPath) {
                val data = walk.readEntry(zip, name, collect = true, buffer) ?: ByteArray(0)
                PackageReadResult.Ok(IniDefinitionParser.decodeBytes(data))
            } else {
                walk.readEntry(zip, name, collect = false, buffer)
                null
            }
        }
        if (early != null) return early
        return PackageReadResult.Failed("The firmware package does not contain \"$entryPath\".")
    }
}

/**
 * Pure candidate auto-selection rules (issue #110): guided mode matches the
 * curated expected filename(s); the storage shortcut matches a connected
 * signature only when exactly one candidate declares it. Never guesses on ties
 * and never auto-selects an entry the reader already reported as unreadable.
 */
object PackageSelection {

    fun autoSelect(
        candidates: List<PackageIniCandidate>,
        expectedIniNames: List<String>,
        connectedSignature: String? = null,
    ): String? {
        if (expectedIniNames.isNotEmpty()) {
            val matches = candidates.filter { candidate ->
                candidate.error == null &&
                    expectedIniNames.any { it.equals(candidate.fileName, ignoreCase = true) }
            }
            return matches.singleOrNull()?.entryPath
        }
        val connected = connectedSignature?.trim().orEmpty()
        if (connected.isEmpty()) return null
        val matches = candidates.filter { candidate ->
            candidate.signature?.let { DefinitionMatching.sameSignature(it, connected) } == true
        }
        return matches.singleOrNull()?.entryPath
    }
}
