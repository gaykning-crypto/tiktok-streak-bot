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
        val scheduledRetryDelays = mutableListOf<Long>()
        var cancelledRetry = false
        var rescheduleCount = 0
        var rescheduleError: RuntimeException? = null
        override fun rescheduleAll(config: AppConfig) {
            rescheduleCount++
            rescheduleError?.let { throw it }
        }
        override fun scheduleRetry(attempt: Int, delayMillis: Long) {
            scheduledRetries.add(attempt)
            scheduledRetryDelays.add(delayMillis)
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
        var lastCompleteResult: DispatchResult? = null
        var lastExhaustedFailed: List<String> = emptyList()
        var lastExhaustedSent: List<String> = emptyList()
        var lastExhaustedUncertain: List<String> = emptyList()
        override fun notifySessionExpired() { sessionExpiredCount++ }
        override fun notifyDispatchComplete(result: DispatchResult) {
            completeCount++
            lastCompleteResult = result
        }
        override fun notifyRetriesExhausted(
            failedNames: List<String>,
            sentNames: List<String>,
            uncertainNames: List<String>
        ) {
            exhaustedCount++
            lastExhaustedFailed = failedNames
            lastExhaustedSent = sentNames
            lastExhaustedUncertain = uncertainNames
        }
    }

    private class FakeEngine(
        var dispatchOutcome: DispatchResult = DispatchResult(),
        var fetchOutcome: FetchResult = FetchResult.Success(emptyList()),
        var sendTestOutcome: Boolean = true,
        var onDispatchHook: (() -> Unit)? = null,
        var onDispatchSuspendHook: (suspend () -> Unit)? = null,
        var onFetchSuspendHook: (suspend () -> Unit)? = null
    ) : StreakEngine {
        var dispatchCalls = 0
        var lastDispatchIsTest: Boolean? = null
        var lastDispatchTargetDate: String? = null
        var fetchCalls = 0
        var sendTestCalls = 0
        var lastTestArgs: Triple<String, String, String>? = null
        override suspend fun fetchConversations(onLog: (String) -> Unit): FetchResult {
            fetchCalls++
            onFetchSuspendHook?.invoke()
            return fetchOutcome
        }
        override suspend fun dispatchStreaks(
            force: Boolean,
            isTest: Boolean,
            targetDate: String?,
            onLog: (String) -> Unit
        ): DispatchResult {
            dispatchCalls++
            lastDispatchIsTest = isTest
            lastDispatchTargetDate = targetDate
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
        assertEquals(listOf("Alice"), notifier.lastExhaustedFailed)
        assertTrue(notifier.lastExhaustedSent.isEmpty())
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
    fun forceDispatchPreservesRetryWhenOfflineAndCancelsRetryWhenOnline() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json"))
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine()
        var online = false

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = online },
            notifier = notifier
        )

        val offlineResult = coordinator.runDispatch(force = true, triggerSource = "manual")
        assertTrue(offlineResult.networkError)
        assertFalse(alarms.cancelledRetry)
        assertTrue(alarms.scheduledRetries.isEmpty())
        assertEquals(0, notifier.exhaustedCount)
        assertEquals(1, alarms.rescheduleCount)

        online = true
        val onlineResult = coordinator.runDispatch(force = true, triggerSource = "manual")
        assertFalse(onlineResult.networkError)
        assertTrue(alarms.cancelledRetry)
        assertEquals(2, alarms.rescheduleCount)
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
        // Overlapping scheduled alarm must re-arm one-shot alarms and defer by 20s
        assertEquals(1, alarms.rescheduleCount)
        assertEquals(listOf(1), alarms.scheduledRetries)
        assertEquals(listOf(DispatchCoordinator.BUSY_DEFER_DELAY_MS), alarms.scheduledRetryDelays)

        gate.complete(Unit)
        assertEquals(1, firstRun.await().sentCount)
        assertFalse(coordinator.isRunning.value)
        assertEquals(2, alarms.rescheduleCount)
    }

    @Test
    fun busyInboxRefreshDefersScheduledRolloverAndRearmsAlarms() = runTest {
        val config = ConfigStore(File(tempFolder.root, "config.json"))
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val engine = FakeEngine(
            fetchOutcome = FetchResult.Success(listOf(ConversationSummary("u1", "Alice"))),
            onFetchSuspendHook = {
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

        val refreshJob = async { coordinator.runRefreshInbox() }
        started.await()

        val deferred = coordinator.runDispatch(force = false, triggerSource = "rollover", retryAttempt = 0)
        assertEquals(DispatchResult(), deferred)
        assertEquals(1, alarms.rescheduleCount)
        assertEquals(listOf(1), alarms.scheduledRetries)
        assertEquals(listOf(DispatchCoordinator.BUSY_DEFER_DELAY_MS), alarms.scheduledRetryDelays)

        gate.complete(Unit)
        assertTrue(refreshJob.await() is FetchResult.Success)
        assertFalse(alarms.cancelledRetry)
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
    fun groupTestPassesIsTestDoesNotNotifyOrMarkRolloverAndOfflineSingleTestRecordsFailureStatus() = runTest {
        val fixedNow = ZonedDateTime.of(2026, 12, 11, 1, 0, 0, 0, ZoneId.of("UTC"))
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

        val onlineCoordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier,
            clock = { fixedNow }
        )
        onlineCoordinator.runDispatch(force = true, triggerSource = "group_test")
        assertEquals(true, engine.lastDispatchIsTest)
        assertNull(config.getConfig().schedule.lastRolloverDoneDay)
        assertEquals(0, notifier.completeCount)
        assertFalse(alarms.cancelledRetry)

        val offlineCoordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = false },
            notifier = notifier,
            clock = { fixedNow }
        )
        assertFalse(offlineCoordinator.runSendTest("u1", "Alice", "🔥"))
        val friend = config.getConfig().friends["u1"]!!
        assertEquals(false, friend.lastStatusOk)
        assertTrue(friend.lastStatus?.contains("offline") == true)
    }

    @Test
    fun uncertainSendDoesNotScheduleAutomaticRetriesToPreventDuplicateSpam() = runTest {
        val fixedNow = ZonedDateTime.of(2026, 12, 11, 0, 5, 0, 0, ZoneId.of("UTC"))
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
            ),
            onDispatchHook = { config.markSendUncertain("u1", fixedNow.toLocalDateTime()) }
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

        coordinator.runDispatch(force = false, triggerSource = "rollover")
        assertTrue(alarms.scheduledRetries.isEmpty())
        assertTrue(alarms.cancelledRetry)
        assertTrue(logs.entries.value.any { it.message.contains("prevent duplicate") })
    }

    @Test
    fun uncertainFriendDoesNotBlockRetryForOtherRetryablePendingFriends() = runTest {
        val fixedNow = ZonedDateTime.of(2026, 12, 11, 0, 5, 0, 0, ZoneId.of("UTC"))
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(
                listOf(
                    ConversationSummary("u1", "Alice"),
                    ConversationSummary("u2", "Bob")
                )
            )
            setFriendEnabled("u1", true)
            setFriendEnabled("u2", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine(
            dispatchOutcome = DispatchResult(
                sentCount = 0,
                failedCount = 2,
                uncertainSendCount = 1,
                networkError = false
            ),
            onDispatchHook = {
                config.markSendUncertain("u1", fixedNow.toLocalDateTime())
                config.recordDispatchOutcome(
                    userId = "u2",
                    ok = false,
                    isTest = false,
                    failureReason = "chat not found",
                    now = fixedNow.toLocalDateTime()
                )
            }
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

        coordinator.runDispatch(force = false, triggerSource = "rollover")
        assertEquals(listOf(1), alarms.scheduledRetries)
        assertFalse(alarms.cancelledRetry)
    }

    @Test
    fun earlyRolloverAlarmDelaysPastBoundaryBeforeComputingToday() = runTest {
        val baseNow = ZonedDateTime.of(2026, 12, 11, 23, 59, 59, 980_000_000, ZoneId.of("UTC"))
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")))
            setFriendEnabled("u1", true)
            recordStreakSent("u1", ZonedDateTime.of(2026, 12, 11, 23, 0, 0, 0, ZoneId.of("UTC")).toLocalDateTime())
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        var dispatchClockSnapshot: ZonedDateTime? = null
        val advancingClock: () -> ZonedDateTime = {
            baseNow.plusNanos(testScheduler.currentTime * 1_000_000L)
        }
        val engine = FakeEngine(
            dispatchOutcome = DispatchResult(sentCount = 1),
            onDispatchHook = {
                val now = advancingClock()
                dispatchClockSnapshot = now
                config.recordStreakSent("u1", now.toLocalDateTime())
            }
        )

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier,
            clock = advancingClock
        )

        coordinator.runDispatch(force = false, triggerSource = "rollover")
        assertEquals("2026-12-12", dispatchClockSnapshot?.toLocalDate()?.toString())
        assertEquals("2026-12-12", config.getConfig().schedule.lastRolloverDoneDay)
        assertTrue(testScheduler.currentTime >= 70L)
        assertTrue(alarms.scheduledRetries.isEmpty())
    }

    @Test
    fun dispatchCrossingMidnightDoesNotTriggerBogusRetry() = runTest {
        var currentNow = ZonedDateTime.of(2026, 12, 11, 23, 59, 55, 0, ZoneId.of("UTC"))
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")))
            setFriendEnabled("u1", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine(
            dispatchOutcome = DispatchResult(sentCount = 1),
            onDispatchHook = {
                config.recordStreakSent("u1", currentNow.plusSeconds(3).toLocalDateTime())
                currentNow = ZonedDateTime.of(2026, 12, 12, 0, 0, 5, 0, ZoneId.of("UTC"))
            }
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

        coordinator.runDispatch(force = false, triggerSource = "scheduled")
        assertTrue(alarms.scheduledRetries.isEmpty())
        assertTrue(alarms.cancelledRetry)
        assertNull(config.getConfig().schedule.lastRolloverDoneDay)
    }

    @Test
    fun retryCompletionMergesEarlierSentFriendsIntoCompletionNotification() = runTest {
        val fixedNow = ZonedDateTime.of(2026, 12, 13, 0, 5, 0, 0, ZoneId.of("UTC"))
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(
                listOf(
                    ConversationSummary("u1", "Sillaphat"),
                    ConversationSummary("u2", "PurinS.")
                )
            )
            setFriendEnabled("u1", true)
            setFriendEnabled("u2", true)
            // Friend #1 succeeded on attempt 0
            recordStreakSent("u1", fixedNow.minusMinutes(1).toLocalDateTime())
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine(
            dispatchOutcome = DispatchResult(
                sentCount = 1,
                skippedCount = 1,
                sentNames = listOf("PurinS.")
            ),
            onDispatchHook = { config.recordStreakSent("u2", fixedNow.toLocalDateTime()) }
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

        coordinator.runDispatch(force = false, triggerSource = "retry", retryAttempt = 1)
        assertEquals(1, notifier.completeCount)
        val summary = notifier.lastCompleteResult!!
        assertEquals(2, summary.sentCount)
        assertEquals(0, summary.failedCount)
        assertEquals(listOf("Sillaphat", "PurinS."), summary.sentNames)
    }

    @Test
    fun uncertainCompletionPassesExactSentAndUncertainNamesToNotifier() = runTest {
        val fixedNow = ZonedDateTime.of(2026, 12, 13, 0, 4, 0, 0, ZoneId.of("UTC"))
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(
                listOf(
                    ConversationSummary("u1", "Sillaphat"),
                    ConversationSummary("u2", "PurinS.")
                )
            )
            setFriendEnabled("u1", true)
            setFriendEnabled("u2", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine(
            dispatchOutcome = DispatchResult(
                sentCount = 1,
                failedCount = 1,
                uncertainSendCount = 1,
                sentNames = listOf("Sillaphat"),
                uncertainNames = listOf("PurinS.")
            ),
            onDispatchHook = {
                config.recordStreakSent("u1", fixedNow.toLocalDateTime())
                config.markSendUncertain("u2", fixedNow.toLocalDateTime())
            }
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

        coordinator.runDispatch(force = false, triggerSource = "rollover")
        assertEquals(1, notifier.completeCount)
        val summary = notifier.lastCompleteResult!!
        assertEquals(listOf("Sillaphat"), summary.sentNames)
        assertEquals(listOf("PurinS."), summary.uncertainNames)
        assertTrue(summary.failedNames.isEmpty())
    }

    @Test
    fun dozeNetworkWarmupWaitsForConnectivityOnScheduledRunAndPassesUnifiedTargetDate() = runTest {
        val fixedNow = ZonedDateTime.of(2026, 12, 13, 0, 3, 50, 0, ZoneId.of("UTC"))
        val config = ConfigStore(File(tempFolder.root, "config.json")).apply {
            mergeFetchedConversations(listOf(ConversationSummary("u1", "Sillaphat")))
            setFriendEnabled("u1", true)
        }
        val logs = ActivityLogStore(File(tempFolder.root, "log.json"))
        val alarms = FakeAlarmScheduler()
        val notifier = FakeNotifier()
        val engine = FakeEngine(
            dispatchOutcome = DispatchResult(sentCount = 1, sentNames = listOf("Sillaphat")),
            onDispatchHook = { config.recordStreakSent("u1", fixedNow.toLocalDateTime()) }
        )

        var lastAwaitTimeout = -1L
        val warmingConnectivity = object : ConnectivityPort {
            override fun isOnline(): Boolean = false
            override suspend fun awaitOnline(timeoutMs: Long): Boolean {
                lastAwaitTimeout = timeoutMs
                return timeoutMs > 0L
            }
        }

        val coordinator = DispatchCoordinator(
            configStore = config,
            logStore = logs,
            engine = engine,
            alarmScheduler = alarms,
            connectivity = warmingConnectivity,
            notifier = notifier,
            clock = { fixedNow }
        )

        val scheduledRes = coordinator.runDispatch(force = false, triggerSource = "rollover")
        assertEquals(DispatchCoordinator.NETWORK_WARMUP_MS, lastAwaitTimeout)
        assertEquals(1, scheduledRes.sentCount)
        assertEquals("2026-12-13", engine.lastDispatchTargetDate)
        assertTrue(alarms.scheduledRetries.isEmpty())

        // Forced manual run uses 0ms warmup so UI responds immediately if offline
        val manualRes = coordinator.runDispatch(force = true, triggerSource = "manual")
        assertEquals(0L, lastAwaitTimeout)
        assertTrue(manualRes.networkError)
    }
}
