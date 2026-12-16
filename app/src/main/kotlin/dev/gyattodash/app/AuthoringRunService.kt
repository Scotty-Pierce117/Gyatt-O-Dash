package dev.gyattodash.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Keeps the process in the foreground while an AI authoring turn streams
 * (issue #92). The [AuthoringRunManager] owns the network coroutine and the
 * conversation write; this service only hosts the quiet ongoing notification
 * and stops promptly when the run completes, fails or is cancelled so Android
 * 15's dataSync timeout never accumulates.
 */
class AuthoringRunService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = (application as? GyattApp)?.authoringRuns
        if (manager != null && !manager.isRunning()) {
            // Stale start (run already finished/cancelled): never leak a notification.
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val text = intent?.getStringExtra(EXTRA_TEXT)?.takeIf { it.isNotBlank() }
            ?: AuthoringNotificationCopy.inProgressText(ConversationTargetKind.UNSET)
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_auto_awesome)
            .setContentTitle(AuthoringNotificationCopy.TITLE)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openAppIntent())
            .build()
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            Diag.event("service", "authoring service start failed: ${it.javaClass.simpleName}: ${it.message}")
        }
        if (started.isFailure) {
            stopSelf()
            return START_NOT_STICKY
        }
        Diag.event("service", "authoring service running")
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Diag.event("service", "authoring service stopped")
        super.onDestroy()
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AI authoring",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shows while AI authoring is working in the background."
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "ai-authoring"
        private const val NOTIFICATION_ID = 2
        private const val EXTRA_TEXT = "dev.gyattodash.app.AUTHORING_RUN_TEXT"

        /** Starts (or updates) the foreground service; failures never block the run. */
        fun start(context: Context, text: String) {
            runCatching {
                ContextCompat.startForegroundService(
                    context.applicationContext,
                    Intent(context.applicationContext, AuthoringRunService::class.java)
                        .putExtra(EXTRA_TEXT, text),
                )
            }.onFailure {
                // ForegroundServiceStartNotAllowedException/SecurityException can
                // arrive if the OS disallows the start; the manager still runs.
                Diag.event(
                    "service",
                    "could not start authoring foreground service: ${it.javaClass.simpleName}: ${it.message}",
                )
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, AuthoringRunService::class.java),
                )
            }.onFailure {
                Diag.event("service", "could not stop authoring foreground service: ${it.message}")
            }
        }
    }
}

internal class AndroidAuthoringRunHost(private val context: Context) : AuthoringRunHost {
    override fun onRunStarted(run: AuthoringRun) {
        AuthoringRunService.start(
            context,
            AuthoringNotificationCopy.inProgressText(run.targetKind),
        )
    }

    override fun onRunFinished(run: AuthoringRun) {
        AuthoringRunService.stop(context)
    }
}
