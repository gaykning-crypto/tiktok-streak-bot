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
            action != Intent.ACTION_TIMEZONE_CHANGED
        ) {
            return
        }

        val app = context.applicationContext as TikTokStreakApp
        val cfg = app.configStore.getConfig()
        app.alarmScheduler.rescheduleAll(cfg)

        if (!cfg.schedule.enabled || !cfg.schedule.autoSendOnBoot) return

        val now = ZonedDateTime.now()
        val today = now.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val shouldCatchup = RolloverCalculator.shouldRunBootRolloverCatchup(
            now = now,
            rolloverTimeHHMM = cfg.schedule.rolloverTime,
            lastRolloverDoneDay = cfg.schedule.lastRolloverDoneDay
        )

        if (shouldCatchup && app.configStore.hasPendingStreaksToday(today)) {
            app.logStore.append("Device booted/time updated with pending streaks — scheduling catch-up in 15s.")
            // Schedule +15s alarm (avoids Android 15 BOOT_COMPLETED dataSync FGS restriction & waits for network)
            app.alarmScheduler.scheduleBootCatchup(delayMillis = 15_000L)
        }
    }
}
