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

    @Test
    fun dstSpringForwardAndFallBackPreserveNextDayWallClockTime() {
        val ny = ZoneId.of("America/New_York")

        // Night before US spring-forward (2026-03-08 02:00 -> 03:00)
        val beforeSpring = ZonedDateTime.of(2026, 3, 7, 23, 0, 0, 0, ny)
        val springTrigger = RolloverCalculator.nextTriggerMillis("23:00", beforeSpring)
        val springExpected = ZonedDateTime.of(2026, 3, 8, 23, 0, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(springExpected, springTrigger)
        assertEquals(23L * 3600L * 1000L, springTrigger - beforeSpring.toInstant().toEpochMilli())

        // Night before US fall-back (2026-11-01 02:00 -> 01:00)
        val beforeFall = ZonedDateTime.of(2026, 10, 31, 23, 0, 0, 0, ny)
        val fallTrigger = RolloverCalculator.nextTriggerMillis("23:00", beforeFall)
        val fallExpected = ZonedDateTime.of(2026, 11, 1, 23, 0, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(fallExpected, fallTrigger)
        assertEquals(25L * 3600L * 1000L, fallTrigger - beforeFall.toInstant().toEpochMilli())
    }

    @Test
    fun nextSafeRescheduleMillisSkipsImminentBoundaryToPreventDoubleFire() {
        val imminent = ZonedDateTime.of(2026, 12, 11, 22, 59, 55, 0, zone)
        val nextDayExpected = ZonedDateTime.of(2026, 12, 12, 23, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(nextDayExpected, RolloverCalculator.nextSafeRescheduleMillis("23:00", imminent))

        val outsideLead = ZonedDateTime.of(2026, 12, 11, 22, 59, 45, 0, zone)
        val sameDayExpected = ZonedDateTime.of(2026, 12, 11, 23, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(sameDayExpected, RolloverCalculator.nextSafeRescheduleMillis("23:00", outsideLead))
    }

    @Test
    fun earlyRolloverWaitMillisDetectsPreBoundaryWindowOnly() {
        val twentyMsEarly = ZonedDateTime.of(2026, 12, 11, 23, 59, 59, 980_000_000, zone)
        assertEquals(70L, RolloverCalculator.earlyRolloverWaitMillis("00:00", twentyMsEarly))

        val tenSecEarly = ZonedDateTime.of(2026, 12, 11, 23, 59, 50, 0, zone)
        assertEquals(10_050L, RolloverCalculator.earlyRolloverWaitMillis("00:00", tenSecEarly))

        val elevenSecEarly = ZonedDateTime.of(2026, 12, 11, 23, 59, 49, 0, zone)
        assertEquals(0L, RolloverCalculator.earlyRolloverWaitMillis("00:00", elevenSecEarly))

        val atBoundary = ZonedDateTime.of(2026, 12, 12, 0, 0, 0, 0, zone)
        assertEquals(0L, RolloverCalculator.earlyRolloverWaitMillis("00:00", atBoundary))

        val customRolloverEarly = ZonedDateTime.of(2026, 12, 12, 3, 59, 56, 0, zone)
        assertEquals(4_050L, RolloverCalculator.earlyRolloverWaitMillis("04:00", customRolloverEarly))
    }
}
