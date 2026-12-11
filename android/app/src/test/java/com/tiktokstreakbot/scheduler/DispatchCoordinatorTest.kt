package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.ActivityLogStore
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.ConversationSummary
import com.tiktokstreakbot.data.DispatchResult
import com.tiktokstreakbot.data.FetchResult
import com.tiktokstreakbot.engine.StreakEngine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

class DispatchCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeAlarmScheduler : AlarmSchedulerPort {
        val scheduledRetries = mutableListOf<Int>()
        var cancelledRetry = false
        var rescheduleCount = 0
        override fun rescheduleAll(config: AppConfig) {
            rescheduleCount++
        }
        override fun scheduleRetry(attempt: Int, delayMillis: Long) {
            scheduledRetries.add(attempt)
        }
        override fun scheduleBootCatchup(delayMillis: Long) {}
        override fun cancelRetry() {
            cancelledRetry = true
        }
    }

    private class FakeNotifier : AlertNotifierPort {
        var sessionExpiredCount = 0
        var completeCount = 0
        var exhaustedCount = 0
        override fun notifySessionExpired() { sessionExpiredCount++ }
        override fun notifyDispatchComplete(sentCount: Int, failedCount: Int) { completeCount++ }
        override fun notifyRetriesExhausted() { exhaustedCount++ }
    }

    private class FakeEngine(
        var dispatchOutcome: DispatchResult = DispatchResult(),
        var onDispatchHook: (() -> Unit)? = null
    ) : StreakEngine {
        var dispatchCalls = 0
        override suspend fun fetchConversations(onLog: (String) -> Unit): FetchResult =
            FetchResult.Success(emptyList())
        override suspend fun dispatchStreaks(force: Boolean, onLog: (String) -> Unit): DispatchResult {
            dispatchCalls++
            onDispatchHook?.invoke()
            return dispatchOutcome
        }
        override suspend fun sendTestMessage(
            userId: String,
            name: String,
            message: String,
            onLog: (String) -> Unit
        ): Boolean = true
    }

    @Test
    fun offlineTriggersRetryUpToMaxAndNotifiesWhenExhausted() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")))
            setFriendEnabled("u1", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine()
        val fixedNow = ZonedDateTime.of(2026, 12, 11, 23, 0, 0, 0, ZoneId.of("UTC"))

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = false },
            notifier = notifier,
            clock = { fixedNow }
        )

        coordinator.runDispatch(force = false, triggerSource = "scheduled", retryAttempt = 0)
        assertEquals(0, engine.dispatchCalls)
        assertEquals(listOf(1), alarms.scheduledRetries)
        assertEquals(0, notifier.exhaustedCount)

        coordinator.runDispatch(force = false, triggerSource = "retry", retryAttempt = 5)
        assertEquals(1, notifier.exhaustedCount)
        assertEquals(listOf(1), alarms.scheduledRetries)
    }

    @Test
    fun sessionExpiredAbortsRetriesAndNotifiesUser() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")))
            setFriendEnabled("u1", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine(DispatchResult(sessionExpired = true))

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier
        )

        val result = coordinator.runDispatch(force = false, triggerSource = "rollover", retryAttempt = 0)
        assertTrue(result.sessionExpired)
        assertTrue(alarms.scheduledRetries.isEmpty())
        assertTrue(alarms.cancelledRetry)
        assertEquals(1, notifier.sessionExpiredCount)
    }

    @Test
    fun rolloverMarksDoneDayAndNotifiesOnCompletion() = runTest {
        val fixedNow = ZonedDateTime.of(2026, 12, 11, 0, 5, 0, 0, ZoneId.of("UTC"))
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")))
            setFriendEnabled("u1", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine(
            dispatchOutcome = DispatchResult(sentCount = 1),
            onDispatchHook = { config.recordStreakSent("u1", fixedNow.toLocalDateTime()) }
        )

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier,
            clock = { fixedNow }
        )

        val result = coordinator.runDispatch(force = false, triggerSource = "rollover", retryAttempt = 0)
        assertEquals(1, result.sentCount)
        assertEquals("2026-12-11", config.getConfig().schedule.lastRolloverDoneDay)
        assertEquals(1, notifier.completeCount)
        assertTrue(alarms.cancelledRetry)
        assertEquals(1, alarms.rescheduleCount)
        assertFalse(coordinator.isRunning.value)
    }

    @Test
    fun forceDispatchCancelsRetryAndDoesNotScheduleRetryWhenOffline() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json"))
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine()

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = false },
            notifier = notifier
        )

        val result = coordinator.runDispatch(force = true, triggerSource = "manual")
        assertTrue(result.networkError)
        assertTrue(alarms.cancelledRetry)
        assertTrue(alarms.scheduledRetries.isEmpty())
        assertEquals(0, notifier.exhaustedCount)
        assertEquals(1, alarms.rescheduleCount)
    }
}
