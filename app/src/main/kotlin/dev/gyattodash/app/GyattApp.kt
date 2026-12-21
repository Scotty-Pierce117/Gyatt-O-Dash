package dev.gyattodash.app

import android.app.Application
import java.io.File

class GyattApp : Application() {

    /** Process-lifetime owner of the active AI authoring turn (issue #92). */
    internal lateinit var authoringRuns: AuthoringRunManager
        private set

    override fun onCreate() {
        super.onCreate()
        // Installed before anything else runs, so a crash during startup is
        // captured too — that is exactly the class of crash with no adb.
        CrashLog.install(this)
        Diag.start(this)
        val conversations = AuthoringConversations(File(filesDir, "authoring_conversations"))
        // A process death after a conversation delete leaves its temporary Undo
        // trash slot behind; no snackbar survives the relaunch, so purge it.
        runCatching { conversations.sweepTrash() }
            .onFailure { Diag.event("authoring", "conversation trash sweep failed: $it") }
        authoringRuns = AuthoringRunManager(
            conversations = conversations,
            host = AndroidAuthoringRunHost(this),
        )
    }
}
