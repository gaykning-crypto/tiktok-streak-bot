package com.tiktokstreakbot.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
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

        acquireHandoffWakeLock(context)
        if (trigger == TRIGGER_DAILY || trigger == TRIGGER_ROLLOVER) {
            // Pre-arm tomorrow's one-shot alarms immediately so a mid-run battery death or kill never drops future schedules
            runCatching { app.alarmScheduler.rescheduleAll(app.configStore.getConfig()) }
        }
        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (e: Exception) {
            releaseHandoffWakeLock()
            app.logStore.append("✗ Could not start background service (${e::class.java.simpleName}). Grant Unrestricted Battery & Exact Alarms.")
            app.notificationHelper.notifyBackgroundBlocked()
            runCatching { app.alarmScheduler.rescheduleAll(app.configStore.getConfig()) }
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

        private const val HANDOFF_WAKELOCK_MS = 30_000L
        private const val HANDOFF_WAKELOCK_TAG = "TikTokStreakBot:AlarmHandoff"
        private val handoffLockGuard = Any()
        private var handoffWakeLock: PowerManager.WakeLock? = null

        fun acquireHandoffWakeLock(context: Context) {
            synchronized(handoffLockGuard) {
                runCatching {
                    val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
                    val wl = handoffWakeLock ?: pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        HANDOFF_WAKELOCK_TAG
                    ).apply {
                        setReferenceCounted(false)
                    }.also { handoffWakeLock = it }
                    wl.acquire(HANDOFF_WAKELOCK_MS)
                }
            }
        }

        fun releaseHandoffWakeLock() {
            synchronized(handoffLockGuard) {
                runCatching {
                    handoffWakeLock?.let { wl ->
                        if (wl.isHeld) {
                            wl.release()
                        }
                    }
                }
            }
        }
    }
}
