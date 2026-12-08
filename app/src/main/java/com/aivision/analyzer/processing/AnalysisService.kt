package com.aivision.analyzer.processing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.aivision.analyzer.App
import com.aivision.analyzer.MainActivity
import com.aivision.analyzer.R
import com.aivision.analyzer.data.Status
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps analysis running in the background, always with a visible notification. */
class AnalysisService : LifecycleService() {
    private var job: Job? = null

    private val controller get() = (application as App).controller

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_PAUSE -> controller.pause()
            ACTION_RESUME -> controller.resume()
            ACTION_CANCEL -> controller.cancel()
            ACTION_START -> start(intent.getLongExtra(EXTRA_ID, 0))
        }
        if (job == null) stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun start(analysisId: Long) {
        if (job?.isActive == true) return
        createChannel()
        // Not ServiceCompat: it silently drops the media-processing type added in Android 15, which then crashes.
        val first = notification(controller.state.value)
        when {
            Build.VERSION.SDK_INT >= 35 ->
                startForeground(NOTIFICATION_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                startForeground(NOTIFICATION_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> startForeground(NOTIFICATION_ID, first)
        }
        val wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aivision:analysis")
        wakeLock.acquire(6 * 60 * 60 * 1000L)
        job = lifecycleScope.launch {
            val updates = launch {
                while (true) {
                    delay(1000)
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIFICATION_ID, notification(controller.state.value))
                }
            }
            try {
                controller.run(analysisId)
            } finally {
                updates.cancel()
                if (wakeLock.isHeld) wakeLock.release()
                ServiceCompat.stopForeground(this@AnalysisService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                finishedNotification()
                stopSelf()
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        controller.interrupt()
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Video analysis", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun open(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE
    )

    private fun action(name: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, AnalysisService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE
    )

    private fun notification(state: ProcessingState?): Notification {
        val paused = state?.status == Status.PAUSED
        val percent = ((state?.progress ?: 0f) * 100).toInt()
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_analysis)
            .setContentTitle(if (paused) "Analysis paused" else "Analysing video")
            .setContentText("$percent% · ${state?.analysed ?: 0} frames")
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open())
            .addAction(0, if (paused) "Resume" else "Pause", action(if (paused) ACTION_RESUME else ACTION_PAUSE, 1))
            .addAction(0, "Cancel", action(ACTION_CANCEL, 2))
            .build()
    }

    private fun finishedNotification() {
        val state = controller.state.value ?: return
        val done = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_analysis)
            .setContentTitle(if (state.status == Status.FAILED) "Analysis failed" else "Analysis ${state.status.lowercase()}")
            .setContentText(state.message)
            .setAutoCancel(true)
            .setContentIntent(open())
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID + 1, done)
    }

    companion object {
        private const val CHANNEL = "analysis"
        private const val NOTIFICATION_ID = 7
        private const val ACTION_START = "start"
        private const val ACTION_PAUSE = "pause"
        private const val ACTION_RESUME = "resume"
        private const val ACTION_CANCEL = "cancel"
        private const val EXTRA_ID = "analysisId"

        /** @return false if another analysis is already running. */
        fun start(context: Context, analysisId: Long): Boolean {
            if (!(context.applicationContext as App).controller.claim(analysisId)) return false
            val intent = Intent(context, AnalysisService::class.java).setAction(ACTION_START).putExtra(EXTRA_ID, analysisId)
            ContextCompat.startForegroundService(context, intent)
            return true
        }
    }
}
