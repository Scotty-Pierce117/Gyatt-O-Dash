package dev.gyattodash.app

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import dev.gyattodash.decoder.Exports
import dev.gyattodash.decoder.writeAtomically
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shared Android-facing helpers for the preview surfaces' non-destructive
 * **Save to device** / **Share** actions (Spec #93). The pure name/action
 * decisions live in [DesignPreviewLogic]'s [PreviewActionModel]; these helpers
 * only move bytes to the picker's Uri, a shareable file or the share sheet.
 */

/**
 * A document export produced for the Save-to-device picker and waiting for the
 * Uri the system returns. Deliberately not saveable: a recreate while the
 * picker is open drops it and writes nothing.
 */
internal data class PendingPreviewExport(
    val name: String,
    val text: String,
    val unresolved: List<Exports.Unresolved> = emptyList(),
)

/** Writes [text] as UTF-8 into the document the CreateDocument picker returned. */
internal fun writeTextToDocument(resolver: ContentResolver, uri: Uri, text: String) {
    val stream = resolver.openOutputStream(uri)
        ?: throw IOException("The chosen location could not be opened.")
    stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
}

/**
 * Opens the Android share sheet for an exported `.ltgauge`/`.gdash` file under
 * the app's FileProvider root, as an `application/json` attachment.
 */
internal fun shareExportedFile(
    context: Context,
    file: File,
    subject: String,
    chooserTitle: String,
) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/json"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, subject)
        clipData = ClipData.newUri(context.contentResolver, file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, chooserTitle))
}

/**
 * Writes a design export to a FileProvider-shareable cache copy. A gauge
 * preview or card design has no shared library export file, so its Share copy
 * lives under the cache-path declared in `file_paths.xml`; stale preview share
 * copies are swept.
 */
internal fun writeShareExportFile(context: Context, fileName: String, text: String): File {
    val dir = File(context.cacheDir, "exports")
    dir.mkdirs()
    dir.listFiles()?.forEach { file ->
        if (file.isFile && file.name != fileName) file.delete()
    }
    val file = File(dir, fileName)
    writeAtomically(file, text)
    return file
}

/**
 * The report for an export that landed: which channels the Baseline does not
 * carry and will render unbound, named so a typo'd binding is findable
 * (issue #55). Null when every binding resolved — a clean export says nothing.
 *
 * Shared by the library and preview routes (issues #57, Spec #93): every route
 * that lands a bundle says the same thing about it.
 */
internal fun unresolvedMessage(name: String, unresolved: List<Exports.Unresolved>): String? {
    if (unresolved.isEmpty()) return null
    val names = unresolved.map { it.channel }.distinctBy { it.lowercase() }
    val shown = if (names.size > 6) {
        names.take(6).joinToString(", ") + ", +${names.size - 6} more"
    } else {
        names.joinToString(", ")
    }
    return "Exported \"$name\". ${names.size} channel(s) not in this Baseline will render " +
        "unbound: $shown."
}

/**
 * Writes a preview export to the Uri the CreateDocument picker returned and
 * logs the result; shared by the gauge preview and both staged-dashboard
 * surfaces. The caller maps the result onto its own snackbar/message state.
 */
internal suspend fun writePreviewExportToUri(
    resolver: ContentResolver,
    uri: Uri,
    pending: PendingPreviewExport,
): Result<Unit> = withContext(Dispatchers.IO) {
    runCatching { writeTextToDocument(resolver, uri, pending.text) }
        .onSuccess { Diag.event("export", "saved \"${pending.name}\" to $uri") }
        .onFailure { Diag.event("export", "saving \"${pending.name}\" failed: ${it.message}") }
}

/** The confirmation text after a preview export lands, including unresolved channels. */
internal fun previewSavedMessage(pending: PendingPreviewExport): String =
    unresolvedMessage(pending.name, pending.unresolved) ?: "Saved \"${pending.name}\"."

internal fun previewSaveFailedMessage(label: String, error: Throwable?): String =
    "The $label could not be saved: ${error?.message}"

internal fun previewShareFailedMessage(label: String, error: Throwable?): String =
    "The $label could not be shared: ${error?.message}"

internal fun shareChooserTitle(kind: PreviewDocumentKind): String = when (kind) {
    PreviewDocumentKind.GAUGE -> "Share gauge"
    PreviewDocumentKind.DASHBOARD -> "Share dashboard"
}
