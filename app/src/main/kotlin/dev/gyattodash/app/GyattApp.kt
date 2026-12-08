package dev.gyattodash.app

import android.app.Application

class GyattApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Installed before anything else runs, so a crash during startup is
        // captured too — that is exactly the class of crash with no adb.
        CrashLog.install(this)
        Diag.start(this)
    }
}
