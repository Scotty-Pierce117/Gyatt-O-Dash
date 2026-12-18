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

    const val MAX_INI_BYTES = 4 * 1024 * 1024

    private const val BUFFER_SIZE = 8192
    private const val MISSING_SIGNATURE = "No [MegaTune] signature line."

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

    fun scan(bytes: ByteArray, limits: PackageLimits = PackageLimits()): PackageScanResult {
        archiveProblem(bytes, limits)?.let { return PackageScanResult.Failed(it) }
        val candidates = ArrayList<PackageIniCandidate>()
        var sawEntry = false
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                val buffer = ByteArray(BUFFER_SIZE)
                var totalUncompressed = 0L
                while (true) {
                    val entry = zip.nextEntry ?: break
                    sawEntry = true
                    val name = entry.name ?: ""
                    if (isDirectoryEntry(name, entry)) {
                        zip.closeEntry()
                        continue
                    }
                    val fileName = baseName(name)
                    val isIni = fileName.endsWith(".ini", ignoreCase = true)
                    val collect = isIni && !isSkippedPath(name, fileName)
                    if (collect && candidates.size >= limits.maxCandidates) {
                        return PackageScanResult.Failed(
                            "The firmware package contains more than ${limits.maxCandidates} .ini files.",
                        )
                    }
                    val out = if (collect) ByteArrayOutputStream() else null
                    var entryBytes = 0L
                    while (true) {
                        val read = zip.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        totalUncompressed += read
                        if (totalUncompressed > limits.maxTotalUncompressedBytes) {
                            return PackageScanResult.Failed(
                                "The firmware package expands to more than " +
                                    "${limits.maxTotalUncompressedBytes} bytes when read.",
                            )
                        }
                        if (out != null) {
                            entryBytes += read
                            if (entryBytes > limits.maxIniBytes) {
                                return PackageScanResult.Failed(
                                    "The .ini entry \"$name\" is too large " +
                                        "(over ${limits.maxIniBytes} bytes).",
                                )
                            }
                            out.write(buffer, 0, read)
                        }
                    }
                    if (out != null) {
                        val text = IniDefinitionParser.decodeBytes(out.toByteArray())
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
                    zip.closeEntry()
                }
            }
        } catch (e: ZipException) {
            return PackageScanResult.Failed(zipFailure(e))
        } catch (e: IOException) {
            return PackageScanResult.Failed(zipFailure(e))
        } catch (e: IllegalArgumentException) {
            return PackageScanResult.Failed(zipFailure(e))
        }
        if (!sawEntry && hasLocalFileHeaderPrefix(bytes)) {
            return PackageScanResult.Failed(
                "The firmware package is corrupt or not a valid ZIP archive (truncated header).",
            )
        }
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
        archiveProblem(bytes, limits)?.let { return PackageReadResult.Failed(it) }
        var sawEntry = false
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                val buffer = ByteArray(BUFFER_SIZE)
                var totalUncompressed = 0L
                while (true) {
                    val entry = zip.nextEntry ?: break
                    sawEntry = true
                    val name = entry.name ?: ""
                    if (isDirectoryEntry(name, entry)) {
                        zip.closeEntry()
                        continue
                    }
                    val out = if (name == entryPath) ByteArrayOutputStream() else null
                    var entryBytes = 0L
                    while (true) {
                        val read = zip.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        totalUncompressed += read
                        if (totalUncompressed > limits.maxTotalUncompressedBytes) {
                            return PackageReadResult.Failed(
                                "The firmware package expands to more than " +
                                    "${limits.maxTotalUncompressedBytes} bytes when read.",
                            )
                        }
                        if (out != null) {
                            entryBytes += read
                            if (entryBytes > limits.maxIniBytes) {
                                return PackageReadResult.Failed(
                                    "The entry \"$name\" is too large " +
                                        "(over ${limits.maxIniBytes} bytes).",
                                )
                            }
                            out.write(buffer, 0, read)
                        }
                    }
                    if (out != null) {
                        return PackageReadResult.Ok(
                            IniDefinitionParser.decodeBytes(out.toByteArray()),
                        )
                    }
                    zip.closeEntry()
                }
            }
        } catch (e: ZipException) {
            return PackageReadResult.Failed(zipFailure(e))
        } catch (e: IOException) {
            return PackageReadResult.Failed(zipFailure(e))
        } catch (e: IllegalArgumentException) {
            return PackageReadResult.Failed(zipFailure(e))
        }
        if (!sawEntry && hasLocalFileHeaderPrefix(bytes)) {
            return PackageReadResult.Failed(
                "The firmware package is corrupt or not a valid ZIP archive (truncated header).",
            )
        }
        return PackageReadResult.Failed("The firmware package does not contain \"$entryPath\".")
    }
}

/**
 * Pure candidate auto-selection rules (issue #110): guided mode matches the
 * curated expected filename(s); the storage shortcut matches a connected
 * signature only when exactly one candidate declares it. Never guesses on ties.
 */
object PackageSelection {

    fun autoSelect(
        candidates: List<PackageIniCandidate>,
        expectedIniNames: List<String>,
        connectedSignature: String? = null,
    ): String? {
        if (expectedIniNames.isNotEmpty()) {
            val matches = candidates.filter { candidate ->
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
