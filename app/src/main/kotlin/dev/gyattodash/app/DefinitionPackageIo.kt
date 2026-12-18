package dev.gyattodash.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import dev.gyattodash.decoder.FirmwarePackage
import dev.gyattodash.decoder.PackageIniCandidate
import dev.gyattodash.decoder.PackageLimits
import dev.gyattodash.decoder.PackageScanResult
import java.io.ByteArrayOutputStream

/** What a shared definition picker read on device: a single `.ini` or a `.zip` package. */
internal sealed interface PickedDefinitionFile {
    data class Ini(val fileName: String, val bytes: ByteArray) : PickedDefinitionFile

    data class Zip(
        val fileName: String,
        val bytes: ByteArray,
        val candidates: List<PackageIniCandidate>,
    ) : PickedDefinitionFile
}

/** Display name of a picked document, falling back to the URI's last path segment. */
internal fun pickedFileName(
    context: Context,
    uri: Uri,
    fallback: String = "definition.ini",
): String {
    val fromProvider = runCatching {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()
    val candidate = fromProvider ?: uri.lastPathSegment?.substringAfterLast(':')
    return candidate
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.takeIf { it.isNotBlank() }
        ?: fallback
}

/** Best-effort persistable read grant so a restored wizard can re-read the URI. */
internal fun takePersistableReadPermission(context: Context, uri: Uri) {
    runCatching {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
    }
}

/** Reads a picked document with a hard byte cap and friendly failure messages. */
internal fun readUriBytes(
    context: Context,
    uri: Uri,
    maxBytes: Int,
    tooLargeMessage: String,
): ByteArray {
    val stream = context.contentResolver.openInputStream(uri)
        ?: error("The file could not be opened.")
    return stream.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) error(tooLargeMessage)
            out.write(buffer, 0, read)
        }
        out.toByteArray()
    }
}

/**
 * Reads a user-picked `.ini` or `.zip` on device without extracting anything
 * to disk. A `.zip` is scanned for `.ini` candidates; a single `.ini` is
 * returned as bytes for the existing decode/review path.
 */
internal fun readPickedDefinitionFile(
    context: Context,
    uri: Uri,
    limits: PackageLimits = PackageLimits(),
): PickedDefinitionFile {
    val fileName = pickedFileName(context, uri)
    val maxMb = limits.maxArchiveBytes / (1024 * 1024)
    val bytes = readUriBytes(
        context = context,
        uri = uri,
        maxBytes = limits.maxArchiveBytes,
        tooLargeMessage = "The file is larger than $maxMb MB.",
    )
    val isZip = fileName.endsWith(".zip", ignoreCase = true) ||
        FirmwarePackage.looksLikeZip(bytes)
    if (!isZip) {
        if (bytes.size > limits.maxIniBytes) {
            val iniMb = limits.maxIniBytes / (1024 * 1024)
            error("The .ini file is larger than $iniMb MB.")
        }
        return PickedDefinitionFile.Ini(fileName = fileName, bytes = bytes)
    }
    return when (val scanned = FirmwarePackage.scan(bytes, limits)) {
        is PackageScanResult.Failed -> error(scanned.message)
        is PackageScanResult.Ok -> {
            if (scanned.candidates.isEmpty()) {
                error("No .ini files were found in the package.")
            }
            PickedDefinitionFile.Zip(
                fileName = fileName,
                bytes = bytes,
                candidates = scanned.candidates,
            )
        }
        else -> error("The package could not be read.")
    }
}

/**
 * Re-reads the already-picked URI on restore. Kept separate so the wizard can
 * report a friendly error when the grant/files are gone instead of crashing.
 */
internal fun reloadPickedDefinition(
    context: Context,
    uri: Uri,
    limits: PackageLimits = PackageLimits(),
): PickedDefinitionFile = readPickedDefinitionFile(context, uri, limits)
