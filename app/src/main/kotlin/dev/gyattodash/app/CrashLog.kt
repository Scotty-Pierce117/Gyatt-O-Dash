package dev.gyattodash.app

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant

/**
 * Keeps the last uncaught exception so a crash can be reported from the car,
 * where there is no adb and no logcat.
 *
 * The handler writes the stack to `last-crash.txt` and then defers to the
 * platform handler, so the app still dies the way Android expects. On the next
 * launch the library screen shows the report until it is dismissed.
 */
object CrashLog {

    private const val FILE = "last-crash.txt"

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val writer = StringWriter()
                error.printStackTrace(PrintWriter(writer))
                file(app).writeText(
                    "${Instant.now()}\n${thread.name}\n\n${writer}",
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun read(context: Context): String? {
        val f = file(context)
        if (!f.isFile) return null
        return runCatching { f.readText().trim().takeIf { it.isNotEmpty() } }.getOrNull()
    }

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }

    private fun file(context: Context) = File(context.filesDir, FILE)
}
