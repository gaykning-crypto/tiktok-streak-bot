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
import com.tiktokstreakbot.data.DispatchResult
import com.tiktokstreakbot.ui.MainActivity

data class NotificationContent(
    val title: String,
    val shortText: String,
    val bigText: String
)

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

    override fun notifyDispatchComplete(result: DispatchResult) {
        val content = formatDispatchSummary(result)
        postAlert(
            id = NOTIF_ID_SUMMARY,
            title = content.title,
            text = content.shortText,
            bigText = content.bigText
        )
    }

    override fun notifyRetriesExhausted(
        failedNames: List<String>,
        sentNames: List<String>,
        uncertainNames: List<String>
    ) {
        val content = formatRetriesExhausted(failedNames, sentNames, uncertainNames)
        postAlert(
            id = NOTIF_ID_SUMMARY,
            title = content.title,
            text = content.shortText,
            bigText = content.bigText
        )
    }

    fun notifyBackgroundBlocked() {
        postAlert(
            id = NOTIF_ID_SUMMARY,
            title = "Background Run Blocked by Android",
            text = "Enable Unrestricted Battery & Exact Alarms in the app, or tap RUN NOW."
        )
    }

    private fun postAlert(id: Int, title: String, text: String, bigText: String? = null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
        if (!bigText.isNullOrBlank()) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
        }
        runCatching { NotificationManagerCompat.from(context).notify(id, builder.build()) }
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

        private fun cleanNames(names: List<String>): List<String> =
            names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        private fun formatNameList(names: List<String>, maxNames: Int): String {
            if (names.isEmpty()) return ""
            return if (names.size <= maxNames) {
                names.joinToString(", ")
            } else {
                "${names.take(maxNames).joinToString(", ")} +${names.size - maxNames} more"
            }
        }

        fun formatDispatchSummary(result: DispatchResult): NotificationContent {
            val sentNames = cleanNames(result.sentNames)
            val failedNames = cleanNames(result.failedNames)
            val uncertainNames = cleanNames(result.uncertainNames)

            val sentCount = maxOf(result.sentCount, sentNames.size)
            val uncertainCount = maxOf(result.uncertainSendCount, uncertainNames.size)
            val definiteFailedCount = maxOf(
                (result.failedCount - result.uncertainSendCount).coerceAtLeast(0),
                failedNames.size
            )
            val totalAttempted = sentCount + definiteFailedCount + uncertainCount

            if (totalAttempted <= 0) {
                val fallback = "No pending streaks to send."
                return NotificationContent("Streak Run Complete", fallback, fallback)
            }

            if (definiteFailedCount == 0 && uncertainCount == 0) {
                val title = "✓ Streaks Sent ($sentCount/$totalAttempted)"
                val shortText = if (sentNames.isNotEmpty()) {
                    "Sent: ${formatNameList(sentNames, 4)}"
                } else {
                    "Sent $sentCount streak(s) successfully."
                }
                val bigText = if (sentNames.isNotEmpty()) {
                    "✓ Sent ($sentCount): ${formatNameList(sentNames, 15)}"
                } else {
                    shortText
                }
                return NotificationContent(title, shortText, bigText)
            }

            if (sentCount == 0 && uncertainCount == 0) {
                val title = "✗ Streak Send Failed (0/$totalAttempted)"
                val shortText = if (failedNames.isNotEmpty()) {
                    "Failed: ${formatNameList(failedNames, 4)}"
                } else {
                    "$definiteFailedCount streak(s) failed to send."
                }
                val bigText = if (failedNames.isNotEmpty()) {
                    "✗ Failed ($definiteFailedCount): ${formatNameList(failedNames, 15)}"
                } else {
                    shortText
                }
                return NotificationContent(title, shortText, bigText)
            }

            if (sentCount == 0 && definiteFailedCount == 0) {
                val title = "? Streak Unconfirmed ($uncertainCount/$totalAttempted)"
                val shortText = if (uncertainNames.isNotEmpty()) {
                    "Unconfirmed: ${formatNameList(uncertainNames, 4)} (check chat)"
                } else {
                    "$uncertainCount streak(s) unconfirmed (check chat)."
                }
                val bigText = if (uncertainNames.isNotEmpty()) {
                    "? Unconfirmed ($uncertainCount): ${formatNameList(uncertainNames, 15)}\nSend triggered; retry skipped to avoid duplicates."
                } else {
                    "$shortText\nSend triggered; retry skipped to avoid duplicates."
                }
                return NotificationContent(title, shortText, bigText)
            }

            val titleParts = buildList {
                if (sentCount > 0) add("$sentCount Sent")
                if (definiteFailedCount > 0) add("$definiteFailedCount Failed")
                if (uncertainCount > 0) add("$uncertainCount Unconfirmed")
            }
            val shortParts = buildList {
                if (sentCount > 0) {
                    add("✓ ${if (sentNames.isNotEmpty()) formatNameList(sentNames, 3) else "$sentCount sent"}")
                }
                if (definiteFailedCount > 0) {
                    add("✗ ${if (failedNames.isNotEmpty()) formatNameList(failedNames, 3) else "$definiteFailedCount failed"}")
                }
                if (uncertainCount > 0) {
                    add("? ${if (uncertainNames.isNotEmpty()) formatNameList(uncertainNames, 3) else "$uncertainCount unconfirmed"}")
                }
            }
            val bigLines = buildList {
                if (sentCount > 0) {
                    add("✓ Sent ($sentCount)${if (sentNames.isNotEmpty()) ": ${formatNameList(sentNames, 15)}" else ""}")
                }
                if (definiteFailedCount > 0) {
                    add("✗ Failed ($definiteFailedCount)${if (failedNames.isNotEmpty()) ": ${formatNameList(failedNames, 15)}" else ""}")
                }
                if (uncertainCount > 0) {
                    add("? Unconfirmed ($uncertainCount)${if (uncertainNames.isNotEmpty()) ": ${formatNameList(uncertainNames, 15)}" else ""} (retry skipped)")
                }
            }
            return NotificationContent(
                title = "Streaks: ${titleParts.joinToString(" · ")}",
                shortText = shortParts.joinToString("  |  "),
                bigText = bigLines.joinToString("\n")
            )
        }

        fun formatRetriesExhausted(
            failedNames: List<String> = emptyList(),
            sentNames: List<String> = emptyList(),
            uncertainNames: List<String> = emptyList()
        ): NotificationContent {
            val failed = cleanNames(failedNames)
            val sent = cleanNames(sentNames)
            val uncertain = cleanNames(uncertainNames)

            val title = when {
                sent.isNotEmpty() && failed.isNotEmpty() ->
                    "✗ Streak Send Failed (${sent.size} Sent · ${failed.size} Failed)"
                failed.isNotEmpty() ->
                    "✗ Streak Send Failed (${failed.size} Failed)"
                else ->
                    "✗ Streak Send Failed"
            }

            val shortText = if (failed.isNotEmpty()) {
                "Failed after 5 retries: ${formatNameList(failed, 4)}"
            } else {
                "All 5 retries failed (offline or TikTok error). Tap to inspect Activity Log."
            }

            val bigLines = buildList {
                if (sent.isNotEmpty()) {
                    add("✓ Sent (${sent.size}): ${formatNameList(sent, 15)}")
                }
                if (failed.isNotEmpty()) {
                    add("✗ Failed (${failed.size}): ${formatNameList(failed, 15)}")
                }
                if (uncertain.isNotEmpty()) {
                    add("? Unconfirmed (${uncertain.size}): ${formatNameList(uncertain, 15)}")
                }
                add("All 5 retries failed (offline or TikTok error). Tap to inspect Activity Log.")
            }

            return NotificationContent(
                title = title,
                shortText = shortText,
                bigText = bigLines.joinToString("\n")
            )
        }
    }
}
