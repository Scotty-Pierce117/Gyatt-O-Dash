package dev.gyattodash.decoder

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Replaces [file] with [text] in one step.
 *
 * The bytes go to a sibling temp file first, are flushed and synced, and only
 * then renamed over the target. A process death mid-write therefore leaves the
 * previous file in place, never a half-written one: the library's whole
 * "interrupt and redo" story depends on every persisted document landing
 * whole (ADR 0004).
 *
 * @throws IOException when the new content could not be installed. The old
 *   file is left as it was; on the rare delete-then-rename fallback the
 *   complete new content stays beside it as `<name>.tmp`.
 */
fun writeAtomically(file: File, text: String) {
    writeAtomically(file, text.toByteArray(Charsets.UTF_8))
}

/** The byte form: a Baseline must land exactly as it was imported. */
fun writeAtomically(file: File, bytes: ByteArray) {
    val dir = file.parentFile
        ?: throw IOException("${file.name} has no parent directory")
    if (!dir.isDirectory && !dir.mkdirs()) {
        throw IOException("could not create $dir")
    }

    val temp = File(dir, file.name + ".tmp")
    FileOutputStream(temp).use { out ->
        out.write(bytes)
        out.flush()
        // The rename is atomic; the sync is what makes the new file durable
        // if the power goes at the wrong moment.
        runCatching { out.fd.sync() }
    }

    if (temp.renameTo(file)) return
    // Windows will not rename over an existing file, so the fallback deletes
    // the old one first — only now, after the new bytes are complete on disk.
    if ((!file.exists() || file.delete()) && temp.renameTo(file)) return
    throw IOException(
        "could not replace ${file.name}; the new content is in ${temp.name}",
    )
}
