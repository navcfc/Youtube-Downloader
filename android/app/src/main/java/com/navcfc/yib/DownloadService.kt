package com.navcfc.yib

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Keeps a download running while the screen is off or the app is in the background. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nm by lazy { getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            JobRunner.cancel()
            return START_NOT_STICKY
        }
        val job = JobRunner.pending
        if (job == null || JobRunner.state.value.running) {
            if (!JobRunner.state.value.running) stopSelf()
            return START_NOT_STICKY
        }
        JobRunner.pending = null
        ensureChannel(this)
        startForeground(ONGOING_ID, progressNotification("Starting...", 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        val ticker = scope.launch {
            while (isActive) {
                val s = JobRunner.state.value
                if (s.running) nm.notify(ONGOING_ID, progressNotification(s.status, s.progress))
                delay(1000)
            }
        }
        scope.launch {
            JobRunner.run(applicationContext, job)
            ticker.cancel()
            stopForeground(STOP_FOREGROUND_REMOVE)
            nm.notify(DONE_ID, doneNotification(JobRunner.state.value.status))
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun progressNotification(status: String, progress: Int): Notification {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("$status ($progress%)")
            .setProgress(100, progress, progress == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .addAction(0, getString(R.string.cancel), cancel)
            .build()
    }

    private fun doneNotification(status: String): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(if (status == "Finished") "Saved to Download/$OUTPUT_SUBFOLDER" else status)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()

    companion object {
        const val ACTION_CANCEL = "com.navcfc.yib.CANCEL"
        private const val CHANNEL = "downloads"
        private const val ONGOING_ID = 1
        private const val DONE_ID = 2

        fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }
}
