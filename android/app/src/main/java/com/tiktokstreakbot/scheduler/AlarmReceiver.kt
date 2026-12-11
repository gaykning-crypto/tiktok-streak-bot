package com.tiktokstreakbot.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.tiktokstreakbot.TikTokStreakApp

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext as TikTokStreakApp
        val trigger = intent?.getStringExtra(EXTRA_TRIGGER) ?: TRIGGER_DAILY
        val retryAttempt = intent?.getIntExtra(EXTRA_RETRY_ATTEMPT, 0) ?: 0

        val serviceAction = when (trigger) {
            TRIGGER_ROLLOVER -> DispatchForegroundService.ACTION_DISPATCH_ROLLOVER
            TRIGGER_RETRY -> DispatchForegroundService.ACTION_DISPATCH_RETRY
            TRIGGER_BOOT_CATCHUP -> DispatchForegroundService.ACTION_DISPATCH_BOOT_CATCHUP
            else -> DispatchForegroundService.ACTION_DISPATCH_SCHEDULED
        }

        val serviceIntent = Intent(context, DispatchForegroundService::class.java).apply {
            action = serviceAction
            putExtra(DispatchForegroundService.EXTRA_RETRY_ATTEMPT, retryAttempt)
        }

        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (e: Exception) {
            app.logStore.append("✗ Could not start background service (${e::class.java.simpleName}). Grant Unrestricted Battery & Exact Alarms.")
            app.notificationHelper.notifyBackgroundBlocked()
            app.alarmScheduler.rescheduleAll(app.configStore.getConfig())
        }
    }

    companion object {
        const val ACTION_ALARM_FIRED = "com.tiktokstreakbot.ACTION_ALARM_FIRED"
        const val EXTRA_TRIGGER = "extra_trigger"
        const val EXTRA_RETRY_ATTEMPT = "extra_retry_attempt"

        const val TRIGGER_DAILY = "daily"
        const val TRIGGER_ROLLOVER = "rollover"
        const val TRIGGER_RETRY = "retry"
        const val TRIGGER_BOOT_CATCHUP = "boot_catchup"
    }
}
