package com.tiktokstreakbot.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tiktokstreakbot.TikTokStreakApp
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != Intent.ACTION_TIME_CHANGED &&
            action != Intent.ACTION_TIMEZONE_CHANGED &&
            action != ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        ) {
            return
        }

        val app = context.applicationContext as TikTokStreakApp
        val cfg = app.configStore.getConfig()
        runCatching { app.alarmScheduler.rescheduleAll(cfg) }

        if (action == ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) {
            app.logStore.append("Exact alarm permission changed — rescheduled alarms.")
            return
        }

        // Only run boot catch-up after an actual device boot, not on app update or time/timezone changes.
        if (action != Intent.ACTION_BOOT_COMPLETED) return
        if (!cfg.schedule.enabled || !cfg.schedule.autoSendOnBoot) return

        val now = ZonedDateTime.now()
        val today = now.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val shouldCatchup = RolloverCalculator.shouldRunBootRolloverCatchup(
            now = now,
            rolloverTimeHHMM = cfg.schedule.rolloverTime,
            lastRolloverDoneDay = cfg.schedule.lastRolloverDoneDay
        )

        if (shouldCatchup && app.configStore.hasRetryablePendingStreaksToday(today)) {
            app.logStore.append("Device booted with pending streaks — scheduling catch-up in 15s.")
            // Schedule +15s alarm (avoids Android 15 BOOT_COMPLETED dataSync FGS restriction & waits for network)
            runCatching { app.alarmScheduler.scheduleBootCatchup(delayMillis = 15_000L) }
        }
    }

    companion object {
        // Matches AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED (API 31+)
        const val ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
    }
}
