package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.AppConfig
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

object RolloverCalculator {

    private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")

    fun parseTimeOrDefault(value: String, fallback: LocalTime): LocalTime {
        return try {
            LocalTime.parse(value.trim(), TIME_FMT)
        } catch (_: Exception) {
            fallback
        }
    }

    fun nextTriggerMillis(timeHHMM: String, now: ZonedDateTime): Long {
        val targetTime = parseTimeOrDefault(timeHHMM, LocalTime.of(23, 0))
        var candidate = now.with(targetTime).withSecond(0).withNano(0)
        if (!candidate.isAfter(now)) {
            candidate = candidate.plusDays(1)
        }
        return candidate.toInstant().toEpochMilli()
    }

    fun shouldRunBootRolloverCatchup(
        now: ZonedDateTime,
        rolloverTimeHHMM: String,
        lastRolloverDoneDay: String?
    ): Boolean {
        val resetTime = parseTimeOrDefault(rolloverTimeHHMM, LocalTime.MIDNIGHT)
        val todayStr = now.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
        if (lastRolloverDoneDay == todayStr) return false
        return !now.toLocalTime().isBefore(resetTime)
    }

    fun nextCountdownLabel(config: AppConfig, now: ZonedDateTime): String {
        if (!config.schedule.enabled) return "SCHEDULE PAUSED"

        val dailyMs = nextTriggerMillis(config.schedule.time, now)
        val rolloverMs = nextTriggerMillis(config.schedule.rolloverTime, now)

        val (targetMs, tag) = if (dailyMs <= rolloverMs) {
            dailyMs to "Daily ${config.schedule.time}"
        } else {
            rolloverMs to "Reset ${config.schedule.rolloverTime}"
        }

        val deltaSec = ((targetMs - now.toInstant().toEpochMilli()).coerceAtLeast(0L)) / 1000L
        val dur = Duration.ofSeconds(deltaSec)
        val hours = dur.toHours()
        val minutes = dur.toMinutes() % 60
        val seconds = dur.seconds % 60
        return String.format(Locale.US, "NEXT: %02d:%02d:%02d (%s)", hours, minutes, seconds, tag)
    }
}
