package com.tiktokstreakbot.scheduler

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.tiktokstreakbot.R
import com.tiktokstreakbot.ui.MainActivity

class NotificationHelper(private val context: Context) : AlertNotifierPort {

    fun ensureChannels() {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val progress = NotificationChannel(
            CHANNEL_RUNNING,
            "Active Streak Dispatch",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Brief progress indicator while sending TikTok streaks"
        }
        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            "Streak Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Delivery summaries and TikTok session expiration alerts"
        }
        nm.createNotificationChannel(progress)
        nm.createNotificationChannel(alerts)
    }

    fun buildRunningNotification(text: String): Notification {
        return NotificationCompat.Builder(context, CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("TikTok Streak Bot")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openAppIntent())
            .build()
    }

    override fun notifySessionExpired() {
        postAlert(
            id = NOTIF_ID_EXPIRED,
            title = "TikTok Session Expired",
            text = "Tap to open TikTok Streak Bot and press RE-LOGIN."
        )
    }

    override fun notifyDispatchComplete(sentCount: Int, failedCount: Int) {
        val msg = if (failedCount == 0) {
            "Sent $sentCount streak(s) successfully."
        } else {
            "Sent $sentCount streak(s), $failedCount failed."
        }
        postAlert(
            id = NOTIF_ID_SUMMARY,
            title = "Streak Run Complete",
            text = msg
        )
    }

    override fun notifyRetriesExhausted() {
        postAlert(
            id = NOTIF_ID_SUMMARY,
            title = "Streak Send Failed",
            text = "All 5 retries failed (offline or TikTok error). Tap to inspect Activity Log."
        )
    }

    fun notifyBackgroundBlocked() {
        postAlert(
            id = NOTIF_ID_SUMMARY,
            title = "Background Run Blocked by Android",
            text = "Enable Unrestricted Battery & Exact Alarms in the app, or tap RUN NOW."
        )
    }

    private fun postAlert(id: Int, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notif) }
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            2001,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val CHANNEL_RUNNING = "streak_running"
        const val CHANNEL_ALERTS = "streak_alerts"
        const val NOTIF_ID_RUNNING = 101
        const val NOTIF_ID_EXPIRED = 102
        const val NOTIF_ID_SUMMARY = 103
    }
}
