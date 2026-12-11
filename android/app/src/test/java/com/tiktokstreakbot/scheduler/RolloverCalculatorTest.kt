package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.ScheduleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class RolloverCalculatorTest {

    private val zone = ZoneId.of("Asia/Bangkok")

    @Test
    fun schedulesSameDayWhenTargetTimeIsInFuture() {
        val now = ZonedDateTime.of(2026, 12, 11, 21, 30, 0, 0, zone)
        val trigger = RolloverCalculator.nextTriggerMillis("23:00", now)
        val expected = ZonedDateTime.of(2026, 12, 11, 23, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expected, trigger)
    }

    @Test
    fun schedulesNextDayWhenTargetTimeHasPassedOrEqualsNow() {
        val now = ZonedDateTime.of(2026, 12, 11, 23, 0, 0, 0, zone)
        val trigger = RolloverCalculator.nextTriggerMillis("23:00", now)
        val expected = ZonedDateTime.of(2026, 12, 12, 23, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expected, trigger)
    }

    @Test
    fun preResetBootGuardBlocksBeforeCustomRolloverTime() {
        val beforeReset = ZonedDateTime.of(2026, 12, 11, 3, 59, 0, 0, zone)
        assertFalse(
            RolloverCalculator.shouldRunBootRolloverCatchup(
                now = beforeReset,
                rolloverTimeHHMM = "04:00",
                lastRolloverDoneDay = null
            )
        )

        val afterReset = ZonedDateTime.of(2026, 12, 11, 4, 1, 0, 0, zone)
        assertTrue(
            RolloverCalculator.shouldRunBootRolloverCatchup(
                now = afterReset,
                rolloverTimeHHMM = "04:00",
                lastRolloverDoneDay = "2026-12-10"
            )
        )
        assertFalse(
            RolloverCalculator.shouldRunBootRolloverCatchup(
                now = afterReset,
                rolloverTimeHHMM = "04:00",
                lastRolloverDoneDay = "2026-12-11"
            )
        )
    }

    @Test
    fun countdownLabelChoosesNearestUpcomingRun() {
        val cfg = AppConfig(
            schedule = ScheduleConfig(enabled = true, time = "23:00", rolloverTime = "00:00")
        )
        val now = ZonedDateTime.of(2026, 12, 11, 22, 30, 0, 0, zone)
        assertEquals("NEXT: 00:30:00 (Daily 23:00)", RolloverCalculator.nextCountdownLabel(cfg, now))

        val disabledCfg = cfg.copy(schedule = cfg.schedule.copy(enabled = false))
        assertEquals("SCHEDULE PAUSED", RolloverCalculator.nextCountdownLabel(disabledCfg, now))
    }

    @Test
    fun countdownLabelChoosesResetWhenRolloverIsSooner() {
        val cfg = AppConfig(
            schedule = ScheduleConfig(enabled = true, time = "23:00", rolloverTime = "00:00")
        )
        val now = ZonedDateTime.of(2026, 12, 11, 23, 15, 0, 0, zone)
        assertEquals("NEXT: 00:45:00 (Reset 00:00)", RolloverCalculator.nextCountdownLabel(cfg, now))
    }

    @Test
    fun parseTimeOrDefaultFallsBackOnInvalidInput() {
        val fallback = LocalTime.of(23, 0)
        assertEquals(fallback, RolloverCalculator.parseTimeOrDefault("25:99", fallback))
        assertEquals(LocalTime.of(4, 5), RolloverCalculator.parseTimeOrDefault(" 04:05 ", fallback))
    }
}
