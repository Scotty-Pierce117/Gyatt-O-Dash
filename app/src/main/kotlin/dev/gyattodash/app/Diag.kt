package dev.gyattodash.app

import android.content.Context
import android.os.Build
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
