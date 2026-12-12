package com.tiktokstreakbot.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.tiktokstreakbot.data.AppConfig
import java.time.LocalTime
import java.time.ZonedDateTime

class StreakAlarmScheduler(private val context: Context) : AlarmSchedulerPort {

    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    override fun rescheduleAll(config: AppConfig) {
        cancelPending(REQ_DAILY_SCHEDULE)
        cancelPending(REQ_ROLLOVER)
        if (!config.schedule.enabled) {
            cancelPending(REQ_RETRY)
            cancelPending(REQ_BOOT_CATCHUP)
            return
        }

        val now = ZonedDateTime.now()
        val dailyAt = RolloverCalculator.nextSafeRescheduleMillis(config.schedule.time, now)
        val rolloverAt = RolloverCalculator.nextSafeRescheduleMillis(
            timeHHMM = config.schedule.rolloverTime,
            now = now,
            fallback = LocalTime.MIDNIGHT
        )

        scheduleExactOrFallback(
            alarmType = AlarmManager.RTC_WAKEUP,
            triggerAtMillis = dailyAt,
            pendingIntent = buildAlarmIntent(REQ_DAILY_SCHEDULE, AlarmReceiver.TRIGGER_DAILY, 0)
        )
        scheduleExactOrFallback(
            alarmType = AlarmManager.RTC_WAKEUP,
            triggerAtMillis = rolloverAt,
            pendingIntent = buildAlarmIntent(REQ_ROLLOVER, AlarmReceiver.TRIGGER_ROLLOVER, 0)
        )
    }

    override fun scheduleRetry(attempt: Int, delayMillis: Long) {
        val triggerAt = SystemClock.elapsedRealtime() + delayMillis.coerceAtLeast(0L)
        scheduleExactOrFallback(
            alarmType = AlarmManager.ELAPSED_REALTIME_WAKEUP,
            triggerAtMillis = triggerAt,
            pendingIntent = buildAlarmIntent(REQ_RETRY, AlarmReceiver.TRIGGER_RETRY, attempt)
        )
    }

    override fun scheduleBootCatchup(delayMillis: Long) {
        val triggerAt = SystemClock.elapsedRealtime() + delayMillis.coerceAtLeast(0L)
        scheduleExactOrFallback(
            alarmType = AlarmManager.ELAPSED_REALTIME_WAKEUP,
            triggerAtMillis = triggerAt,
            pendingIntent = buildAlarmIntent(REQ_BOOT_CATCHUP, AlarmReceiver.TRIGGER_BOOT_CATCHUP, 0)
        )
    }

    override fun cancelRetry() {
        cancelPending(REQ_RETRY)
    }

    private fun scheduleExactOrFallback(
        alarmType: Int,
        triggerAtMillis: Long,
        pendingIntent: PendingIntent
    ) {
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }
        try {
            if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(alarmType, triggerAtMillis, pendingIntent)
            } else {
                alarmManager.setAndAllowWhileIdle(alarmType, triggerAtMillis, pendingIntent)
            }
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(alarmType, triggerAtMillis, pendingIntent)
        }
    }

    private fun cancelPending(requestCode: Int) {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_ALARM_FIRED
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            alarmManager.cancel(pi)
            pi.cancel()
        }
    }

    private fun buildAlarmIntent(requestCode: Int, trigger: String, attempt: Int): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_ALARM_FIRED
            putExtra(AlarmReceiver.EXTRA_TRIGGER, trigger)
            putExtra(AlarmReceiver.EXTRA_RETRY_ATTEMPT, attempt)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val REQ_DAILY_SCHEDULE = 1001
        const val REQ_ROLLOVER = 1002
        const val REQ_RETRY = 1003
        const val REQ_BOOT_CATCHUP = 1004
    }
}
