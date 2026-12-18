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

    override fun notifyAccountSessionExpired(accountLabel: String) {
        val clean = accountLabel.trim().ifEmpty { "Account" }
        val notifId = NOTIF_ID_ACCOUNT_EXPIRED_BASE + (clean.hashCode() and 0x3FF)
        postAlert(
            id = notifId,
            title = "TikTok Session Expired: $clean",
            text = "Tap to open Master Terminal and re-login [$clean]."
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

    override fun notifyMultiDispatchComplete(reports: List<AccountDispatchReport>) {
        val content = formatMultiDispatchSummary(reports)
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

    override fun notifyMultiRetriesExhausted(accountSummaryLines: List<String>) {
        val content = formatMultiRetriesExhausted(accountSummaryLines)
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
        const val NOTIF_ID_ACCOUNT_EXPIRED_BASE = 1000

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

        fun formatMultiDispatchSummary(reports: List<AccountDispatchReport>): NotificationContent {
            val active = reports.filter {
                it.result.sentCount > 0 || it.result.failedCount > 0 || it.result.uncertainSendCount > 0
            }
            if (active.isEmpty()) {
                val fallback = "No pending streaks across enabled accounts."
                return NotificationContent("Master Run Complete", fallback, fallback)
            }
            if (active.size == 1) {
                val single = active.first()
                val base = formatDispatchSummary(single.result)
                return NotificationContent(
                    title = "[${single.accountLabel}] ${base.title}",
                    shortText = base.shortText,
                    bigText = "[${single.accountLabel}]\n${base.bigText}"
                )
            }

            var totalSent = 0
            var totalDefiniteFailed = 0
            var totalUncertain = 0
            val shortChips = ArrayList<String>(active.size)
            val bigLines = ArrayList<String>()

            for (rep in active) {
                val r = rep.result
                val sentNames = cleanNames(r.sentNames)
                val failedNames = cleanNames(r.failedNames)
                val uncertainNames = cleanNames(r.uncertainNames)
                val sent = maxOf(r.sentCount, sentNames.size)
                val uncertain = maxOf(r.uncertainSendCount, uncertainNames.size)
                val definiteFailed = maxOf((r.failedCount - r.uncertainSendCount).coerceAtLeast(0), failedNames.size)

                totalSent += sent
                totalDefiniteFailed += definiteFailed
                totalUncertain += uncertain

                val chip = buildString {
                    append("[${rep.accountLabel}] ")
                    val parts = ArrayList<String>(3)
                    if (sent > 0) parts.add("✓$sent")
                    if (definiteFailed > 0) parts.add("✗$definiteFailed")
                    if (uncertain > 0) parts.add("?$uncertain")
                    append(parts.joinToString("/"))
                }
                shortChips.add(chip)

                if (sent > 0) {
                    val namesPart = if (sentNames.isNotEmpty()) ": ${formatNameList(sentNames, 8)}" else ""
                    bigLines.add("[${rep.accountLabel}] ✓ Sent ($sent)$namesPart")
                }
                if (definiteFailed > 0) {
                    val namesPart = if (failedNames.isNotEmpty()) ": ${formatNameList(failedNames, 8)}" else ""
                    bigLines.add("[${rep.accountLabel}] ✗ Failed ($definiteFailed)$namesPart")
                }
                if (uncertain > 0) {
                    val namesPart = if (uncertainNames.isNotEmpty()) ": ${formatNameList(uncertainNames, 8)}" else ""
                    bigLines.add("[${rep.accountLabel}] ? Unconfirmed ($uncertain)$namesPart")
                }
            }

            val totalAttempted = totalSent + totalDefiniteFailed + totalUncertain
            val title = when {
                totalDefiniteFailed == 0 && totalUncertain == 0 ->
                    "✓ Streaks Sent ($totalSent/$totalAttempted · ${active.size} accts)"
                totalSent == 0 && totalUncertain == 0 ->
                    "✗ Streak Send Failed (0/$totalAttempted · ${active.size} accts)"
                else -> {
                    val parts = buildList {
                        if (totalSent > 0) add("$totalSent Sent")
                        if (totalDefiniteFailed > 0) add("$totalDefiniteFailed Failed")
                        if (totalUncertain > 0) add("$totalUncertain Unconfirmed")
                    }
                    "Master: ${parts.joinToString(" · ")} (${active.size} accts)"
                }
            }

            return NotificationContent(
                title = title,
                shortText = shortChips.joinToString("  |  "),
                bigText = bigLines.joinToString("\n")
            )
        }

        fun formatMultiRetriesExhausted(accountSummaryLines: List<String>): NotificationContent {
            val cleanLines = accountSummaryLines.map { it.trim() }.filter { it.isNotEmpty() }
            val shortText = if (cleanLines.isNotEmpty()) {
                cleanLines.first()
            } else {
                "All 5 retries failed across pending accounts. Tap to inspect log."
            }
            val bigLines = buildList {
                addAll(cleanLines)
                add("All 5 retries failed (offline or TikTok error). Tap to inspect Master Log.")
            }
            return NotificationContent(
                title = "✗ Master Streak Retries Exhausted",
                shortText = shortText,
                bigText = bigLines.joinToString("\n")
            )
        }
    }
}
