package dev.gyattodash.app

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import java.io.BufferedWriter
import java.io.File
import java.time.Instant

/**
 * A rolling text log of what the app did, so a fault can be reported from a car
 * with no adb.
 *
 * Deliberately cheap: one line per second while streaming, one line per event
 * otherwise. Nothing in the render loop touches it, so it cannot cause the
 * stutter it is meant to explain.
 */
object Diag {

    private const val FILE = "diagnostics.log"
    private const val OLD_FILE = "diagnostics.old.log"
    private const val MAX_BYTES = 1_500_000L

    private var writer: BufferedWriter? = null
    private val lock = Any()

    fun start(context: Context) {
        synchronized(lock) {
            if (writer != null) return
            val dir = File(context.filesDir, "logs").apply { mkdirs() }
            val file = File(dir, FILE)
            if (file.isFile && file.length() > MAX_BYTES) {
                runCatching {
                    val old = File(dir, OLD_FILE)
                    old.delete()
                    file.renameTo(old)
                }
            }
            runCatching {
                val out = file.bufferedWriter()
                out.write("--- session ${Instant.now()} ---\n")
                out.write(
                    "app ${versionName(context)} · android ${Build.VERSION.SDK_INT} " +
                        "(${Build.MANUFACTURER} ${Build.MODEL})\n",
                )
                out.flush()
                writer = out
            }
        }
    }

    fun event(tag: String, message: String) {
        synchronized(lock) {
            val out = writer ?: return
            runCatching {
                out.write("${Instant.now()} [$tag] $message\n")
                out.flush()
            }
        }
    }

    fun file(context: Context): File = File(File(context.filesDir, "logs"), FILE)

    fun clear(context: Context) {
        synchronized(lock) {
            runCatching { writer?.close() }
            writer = null
            runCatching { file(context).delete() }
        }
        start(context)
    }

    private fun versionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    }.getOrDefault("?")
}

/** The one wording for "nothing has been logged yet". */
internal const val NO_DIAGNOSTICS_MESSAGE = "No diagnostics yet — connect once, then share."

/**
 * Shares the rolling diagnostics log (issue #57, consolidated into the
 * Settings → Diagnostics hub in overhaul phase 1B) through the same
 * FileProvider contract the dashboard's LinkFailureDialog uses.
 *
 * [onEmpty] runs when there is nothing to share: the caller owns the feedback,
 * because each route has its own surface.
 */
internal fun shareDiagnostics(context: Context, onEmpty: () -> Unit = {}) {
    val file = Diag.file(context)
    if (!file.isFile || file.length() == 0L) {
        Diag.event("diag", "share requested with no log yet")
        onEmpty()
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.files",
            file,
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Gyatt-O-Dash diagnostics")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Send diagnostics"))
    }
}
