package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.AppConfig
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

object RolloverCalculator {

    private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")

    const val DEFAULT_RESCHEDULE_LEAD_SECONDS = 10L
    const val EARLY_ROLLOVER_CUSHION_MS = 50L

    fun parseTimeOrDefault(value: String, fallback: LocalTime): LocalTime {
        return try {
            LocalTime.parse(value.trim(), TIME_FMT)
        } catch (_: Exception) {
            fallback
        }
    }

    fun nextTriggerMillis(
        timeHHMM: String,
        now: ZonedDateTime,
        fallback: LocalTime = LocalTime.of(23, 0)
    ): Long {
        val targetTime = parseTimeOrDefault(timeHHMM, fallback)
        val todayCandidate = now.toLocalDate().atTime(targetTime).atZone(now.zone)
        val candidate = if (todayCandidate.isAfter(now)) {
            todayCandidate
        } else {
            now.toLocalDate().plusDays(1).atTime(targetTime).atZone(now.zone)
        }
        return candidate.toInstant().toEpochMilli()
    }

    fun nextSafeRescheduleMillis(
        timeHHMM: String,
        now: ZonedDateTime,
        leadSeconds: Long = DEFAULT_RESCHEDULE_LEAD_SECONDS,
        fallback: LocalTime = LocalTime.of(23, 0)
    ): Long {
        val safeNow = now.plusSeconds(leadSeconds.coerceAtLeast(0L))
        return nextTriggerMillis(timeHHMM, safeNow, fallback)
    }

    fun earlyRolloverWaitMillis(
        rolloverTimeHHMM: String,
        now: ZonedDateTime,
        windowMillis: Long = DEFAULT_RESCHEDULE_LEAD_SECONDS * 1000L,
        cushionMillis: Long = EARLY_ROLLOVER_CUSHION_MS
    ): Long {
        val nextRolloverMs = nextTriggerMillis(rolloverTimeHHMM, now, fallback = LocalTime.MIDNIGHT)
        val deltaMs = nextRolloverMs - now.toInstant().toEpochMilli()
        return if (deltaMs in 1L..windowMillis) deltaMs + cushionMillis else 0L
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
        val rolloverMs = nextTriggerMillis(config.schedule.rolloverTime, now, fallback = LocalTime.MIDNIGHT)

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
