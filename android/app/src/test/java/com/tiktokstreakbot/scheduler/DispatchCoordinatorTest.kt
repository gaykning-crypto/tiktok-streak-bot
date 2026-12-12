package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.ActivityLogStore
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.ConversationSummary
import com.tiktokstreakbot.data.DispatchResult
import com.tiktokstreakbot.data.FetchResult
import com.tiktokstreakbot.engine.StreakEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        var rescheduleError: RuntimeException? = null
        override fun rescheduleAll(config: AppConfig) {
            rescheduleCount++
            rescheduleError?.let { throw it }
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
        var fetchOutcome: FetchResult = FetchResult.Success(emptyList()),
        var sendTestOutcome: Boolean = true,
        var onDispatchHook: (() -> Unit)? = null,
        var onDispatchSuspendHook: (suspend () -> Unit)? = null
    ) : StreakEngine {
        var dispatchCalls = 0
        var lastDispatchIsTest: Boolean? = null
        var fetchCalls = 0
        var sendTestCalls = 0
        var lastTestArgs: Triple<String, String, String>? = null
        override suspend fun fetchConversations(onLog: (String) -> Unit): FetchResult {
            fetchCalls++
            return fetchOutcome
        }
        override suspend fun dispatchStreaks(
            force: Boolean,
            isTest: Boolean,
            onLog: (String) -> Unit
        ): DispatchResult {
            dispatchCalls++
            lastDispatchIsTest = isTest
            onDispatchSuspendHook?.invoke()
            onDispatchHook?.invoke()
            return dispatchOutcome
        }
        override suspend fun sendTestMessage(
            userId: String,
            name: String,
            message: String,
            onLog: (String) -> Unit
        ): Boolean {
            sendTestCalls++
            lastTestArgs = Triple(userId, name, message)
            return sendTestOutcome
        }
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

    @Test
    fun pausedScheduleSkipsNonForcedRunAndCancelsRetry() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            updateSchedule(
                enabled = false,
                time = "23:00",
                rolloverTime = "00:00",
                autoSendOnBoot = true
            )
            mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")))
            setFriendEnabled("u1", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine(dispatchOutcome = DispatchResult(sentCount = 1))

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier
        )

        val skippedResult = coordinator.runDispatch(force = false, triggerSource = "scheduled", retryAttempt = 2)
        assertEquals(DispatchResult(), skippedResult)
        assertEquals(0, engine.dispatchCalls)
        assertTrue(alarms.cancelledRetry)
        assertTrue(alarms.scheduledRetries.isEmpty())
        assertTrue(logs.entries.value.any { it.message.contains("Schedule paused — skipping scheduled run.") })
        assertFalse(coordinator.isRunning.value)

        // Forced manual run should still proceed even while schedule is paused
        val forcedResult = coordinator.runDispatch(force = true, triggerSource = "manual")
        assertEquals(1, forcedResult.sentCount)
        assertEquals(1, engine.dispatchCalls)
    }

    @Test
    fun runRefreshInboxHandlesOnlineSessionExpiredAndOffline() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json"))
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        var online = false
        val engine = FakeEngine(
            fetchOutcome = FetchResult.Success(listOf(ConversationSummary("u1", "Alice")))
        )

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = online },
            notifier = notifier
        )

        val offlineRes = coordinator.runRefreshInbox()
        assertEquals(FetchResult.Error("Offline"), offlineRes)
        assertEquals(0, engine.fetchCalls)
        assertFalse(coordinator.isRunning.value)

        online = true
        val okRes = coordinator.runRefreshInbox()
        assertTrue(okRes is FetchResult.Success)
        assertEquals(1, engine.fetchCalls)
        assertEquals(0, notifier.sessionExpiredCount)

        engine.fetchOutcome = FetchResult.SessionExpired
        val expiredRes = coordinator.runRefreshInbox()
        assertEquals(FetchResult.SessionExpired, expiredRes)
        assertEquals(1, notifier.sessionExpiredCount)
        assertFalse(coordinator.isRunning.value)
    }

    @Test
    fun runSendTestRespectsConnectivityAndDelegatesToEngine() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json"))
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        var online = false
        val engine = FakeEngine(sendTestOutcome = true)

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = online },
            notifier = notifier
        )

        assertFalse(coordinator.runSendTest("u1", "Alice", "🔥"))
        assertEquals(0, engine.sendTestCalls)
        assertFalse(coordinator.isRunning.value)

        online = true
        assertTrue(coordinator.runSendTest("u1", "Alice", "🔥"))
        assertEquals(1, engine.sendTestCalls)
        assertEquals(Triple("u1", "Alice", "🔥"), engine.lastTestArgs)
        assertFalse(coordinator.isRunning.value)
    }

    @Test
    fun rejectsConcurrentRunsWhileDispatchInProgress() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json"))
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val engine = FakeEngine(
            dispatchOutcome = DispatchResult(sentCount = 1),
            onDispatchSuspendHook = {
                started.complete(Unit)
                gate.await()
            }
        )

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier
        )

        val firstRun = async { coordinator.runDispatch(force = true, triggerSource = "manual") }
        started.await()
        assertTrue(coordinator.isRunning.value)

        val overlappingDispatch = coordinator.runDispatch(force = false, triggerSource = "scheduled")
        val overlappingRefresh = coordinator.runRefreshInbox()
        val overlappingTest = coordinator.runSendTest("u1", "Alice", "🔥")

        assertEquals(DispatchResult(), overlappingDispatch)
        assertEquals(FetchResult.Error("Busy"), overlappingRefresh)
        assertFalse(overlappingTest)
        assertEquals(1, engine.dispatchCalls)
        assertEquals(0, engine.fetchCalls)
        assertEquals(0, engine.sendTestCalls)

        gate.complete(Unit)
        assertEquals(1, firstRun.await().sentCount)
        assertFalse(coordinator.isRunning.value)
    }

    @Test
    fun retryCompletionRecordsLastRolloverDoneDayOnlyAfterRolloverTime() = runTest {
        val rolloverTime = "04:00"
        val preRolloverNow = ZonedDateTime.of(2026, 12, 11, 3, 55, 0, 0, ZoneId.of("UTC"))
        val postRolloverNow = ZonedDateTime.of(2026, 12, 11, 4, 5, 0, 0, ZoneId.of("UTC"))
        var currentNow = preRolloverNow

        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            updateSchedule(
                enabled = true,
                time = "23:00",
                rolloverTime = rolloverTime,
                autoSendOnBoot = true
            )
            mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")))
            setFriendEnabled("u1", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine(
            dispatchOutcome = DispatchResult(sentCount = 1),
            onDispatchHook = { config.recordStreakSent("u1", currentNow.toLocalDateTime()) }
        )

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier,
            clock = { currentNow }
        )

        // Completing before rolloverTime must NOT prematurely mark lastRolloverDoneDay
        coordinator.runDispatch(force = false, triggerSource = "retry", retryAttempt = 1)
        assertNull(config.getConfig().schedule.lastRolloverDoneDay)

        // Completing on a retry after rolloverTime MUST mark lastRolloverDoneDay
        config.mergeFetchedConversations(listOf(ConversationSummary("u2", "Bob")))
        config.setFriendEnabled("u2", true)
        currentNow = postRolloverNow
        alarms.cancelledRetry = false
        engine.onDispatchHook = { config.recordStreakSent("u2", currentNow.toLocalDateTime()) }

        coordinator.runDispatch(force = false, triggerSource = "retry", retryAttempt = 2)
        assertEquals("2026-12-11", config.getConfig().schedule.lastRolloverDoneDay)
        assertTrue(alarms.cancelledRetry)
    }

    @Test
    fun releasesRunningFlagEvenWhenRescheduleAllThrows() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json"))
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler().apply {
            rescheduleError = IllegalStateException("alarm limit exceeded")
        }
        val notifier = FakeNotifier()
        val engine = FakeEngine()

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier
        )

        coordinator.runDispatch(force = true, triggerSource = "manual")
        assertFalse(coordinator.isRunning.value)
        assertEquals(false, engine.lastDispatchIsTest)
        assertTrue(logs.entries.value.any { it.message.contains("Failed to reschedule alarms") })
    }

    @Test
    fun groupTestPassesIsTestAndOfflineSingleTestRecordsFailureStatus() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")))
            setFriendEnabled("u1", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine(dispatchOutcome = DispatchResult(sentCount = 1))

        val onlineCoordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier
        )
        onlineCoordinator.runDispatch(force = true, triggerSource = "group_test")
        assertEquals(true, engine.lastDispatchIsTest)

        val offlineCoordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = false },
            notifier = notifier
        )
        assertFalse(offlineCoordinator.runSendTest("u1", "Alice", "🔥"))
        val friend = config.getConfig().friends["u1"]!!
        assertEquals(false, friend.lastStatusOk)
        assertTrue(friend.lastStatus?.contains("offline") == true)
    }

    @Test
    fun uncertainSendDoesNotScheduleAutomaticRetriesToPreventDuplicateSpam() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(listOf(ConversationSummary("u1", "Sillaphat")))
            setFriendEnabled("u1", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine(
            dispatchOutcome = DispatchResult(
                sentCount = 0,
                failedCount = 1,
                uncertainSendCount = 1,
                networkError = false
            )
        )

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier
        )

        coordinator.runDispatch(force = false, triggerSource = "rollover")
        assertTrue(alarms.scheduledRetries.isEmpty())
        assertTrue(alarms.cancelledRetry)
        assertTrue(logs.entries.value.any { it.message.contains("prevent duplicate") })
    }
}
