package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.AccountRegistryStore
import com.tiktokstreakbot.data.AccountSlot
import com.tiktokstreakbot.data.ActivityLogStore
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.AuthState
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.ConversationSummary
import com.tiktokstreakbot.data.DispatchResult
import com.tiktokstreakbot.data.FetchResult
import com.tiktokstreakbot.data.SessionStateProvider
import com.tiktokstreakbot.engine.StreakEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

class MultiAccountCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeSession(initial: AuthState = AuthState.CONNECTED) : SessionStateProvider {
        private val state = MutableStateFlow(initial)
        override val authState: StateFlow<AuthState> = state
        override fun refreshAuthState(): AuthState = state.value
        override fun hasValidSessionCookie(): Boolean = state.value == AuthState.CONNECTED
        override fun markSessionExpired() { state.value = AuthState.SESSION_EXPIRED }
        override fun markAuthenticated() { state.value = AuthState.CONNECTED }
        override fun clearSession() { state.value = AuthState.DISCONNECTED }
    }

    private class RecordingEngine(
        val accountId: String,
        val callOrder: MutableList<String>,
        var outcome: DispatchResult,
        val onRun: (() -> Unit)? = null
    ) : StreakEngine {
        var calls = 0
        override suspend fun fetchConversations(onLog: (String) -> Unit): FetchResult =
            FetchResult.Success(emptyList())

        override suspend fun dispatchStreaks(
            force: Boolean,
            isTest: Boolean,
            targetDate: String?,
            onLog: (String) -> Unit
        ): DispatchResult {
            calls++
            callOrder.add(accountId)
            onRun?.invoke()
            return outcome
        }

        override suspend fun sendTestMessage(
            userId: String,
            name: String,
            message: String,
            onLog: (String) -> Unit
        ): Boolean = true
    }

    private class FakeAlarms : AlarmSchedulerPort {
        val retries = mutableListOf<Int>()
        var cancelledRetry = false
        var reschedules = 0
        override fun rescheduleAll(config: AppConfig) { reschedules++ }
        override fun scheduleRetry(attempt: Int, delayMillis: Long) { retries.add(attempt) }
        override fun scheduleBootCatchup(delayMillis: Long) {}
        override fun cancelRetry() { cancelledRetry = true }
    }

    private class FakeMultiNotifier : AlertNotifierPort {
        val expiredAccounts = mutableListOf<String>()
        var multiCompleteReports: List<AccountDispatchReport> = emptyList()
        var multiExhaustedLines: List<String> = emptyList()
        override fun notifySessionExpired() {}
        override fun notifyAccountSessionExpired(accountLabel: String) {
            expiredAccounts.add(accountLabel)
        }
        override fun notifyDispatchComplete(result: DispatchResult) {}
        override fun notifyMultiDispatchComplete(reports: List<AccountDispatchReport>) {
            multiCompleteReports = reports
        }
        override fun notifyRetriesExhausted(
            failedNames: List<String>,
            sentNames: List<String>,
            uncertainNames: List<String>
        ) {}
        override fun notifyMultiRetriesExhausted(accountSummaryLines: List<String>) {
            multiExhaustedLines = accountSummaryLines
        }
    }

    @Test
    fun runsEnabledAccountsSequentiallyWithCooldownAndIsolatesSessionExpiry() = runTest {
        val fixedNow = ZonedDateTime.of(2026, 12, 18, 0, 3, 0, 0, ZoneId.of("UTC"))
        val globalCfg = ConfigStore(File(tempFolder.root, "global_config.json"))
        val registry = AccountRegistryStore(File(tempFolder.root, "registry.json"), seedDefaultIfEmpty = false)
        val a1 = registry.addAccount("Main")
        val a2 = registry.addAccount("ExpiredAlt")
        val a3 = registry.addAccount("Third")
        val a4Paused = registry.addAccount("PausedAcct")
        registry.setAccountEnabled(a4Paused.id, false)

        val callOrder = mutableListOf<String>()
        val runtimes = HashMap<String, ManagedAccountRuntime>()

        fun makeRuntime(slot: AccountSlot, outcome: DispatchResult, markSent: Boolean): ManagedAccountRuntime {
            val cs = ConfigStore(File(tempFolder.root, "${slot.id}.json")).apply {
                mergeFetchedConversations(listOf(ConversationSummary("u_${slot.id}", "Friend_${slot.label}")))
                setFriendEnabled("u_${slot.id}", true)
            }
            val ss = FakeSession()
            val eng = RecordingEngine(
                accountId = slot.id,
                callOrder = callOrder,
                outcome = outcome,
                onRun = {
                    if (outcome.sessionExpired) {
                        ss.markSessionExpired()
                    } else if (markSent) {
                        cs.recordStreakSent("u_${slot.id}", fixedNow.toLocalDateTime())
                    }
                }
            )
            return ManagedAccountRuntime(slot, cs, ss, eng)
        }

        runtimes[a1.id] = makeRuntime(
            a1,
            DispatchResult(sentCount = 1, sentNames = listOf("Friend_Main")),
            markSent = true
        )
        runtimes[a2.id] = makeRuntime(
            a2,
            DispatchResult(sessionExpired = true),
            markSent = false
        )
        runtimes[a3.id] = makeRuntime(
            a3,
            DispatchResult(sentCount = 1, sentNames = listOf("Friend_Third")),
            markSent = true
        )
        runtimes[a4Paused.id] = makeRuntime(
            a4Paused,
            DispatchResult(sentCount = 1),
            markSent = true
        )

        val logs = ActivityLogStore(File(tempFolder.root, "logs.json"))
        val alarms = FakeAlarms()
        val notifier = FakeMultiNotifier()

        val coordinator = MultiAccountCoordinator(
            globalConfigStore = globalCfg,
            registryStore = registry,
            runtimeProvider = { slot -> runtimes[slot.id]!!.copy(slot = slot) },
            logStore = logs,
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier,
            clock = { fixedNow },
            cooldownDelayMsProvider = { 20_000L }
        )

        val reports = coordinator.runDispatchAll(force = false, triggerSource = "rollover")

        // Strictly sequential order; paused account a4 never called
        assertEquals(listOf(a1.id, a2.id, a3.id), callOrder)
        // 2 cooldown gaps (between a1->a2 and a2->a3) = 40,000ms virtual time
        assertTrue(testScheduler.currentTime >= 40_000L)
        // ExpiredAlt isolated: alerted individually, did NOT block Third, and did NOT trigger retry loop
        assertEquals(listOf("ExpiredAlt"), notifier.expiredAccounts)
        assertEquals(2, reports.size)
        assertEquals(2, notifier.multiCompleteReports.size)
        assertTrue(alarms.retries.isEmpty())
        assertTrue(alarms.cancelledRetry)
        assertEquals("2026-12-18", globalCfg.getConfig().schedule.lastRolloverDoneDay)
        assertFalse(coordinator.isRunning.value)
    }

    @Test
    fun schedulesRetryWhenOneAccountHasSafeFailureAndMergesEarlierSentAccountsOnCompletion() = runTest {
        val fixedNow = ZonedDateTime.of(2026, 12, 18, 0, 4, 0, 0, ZoneId.of("UTC"))
        val globalCfg = ConfigStore(File(tempFolder.root, "global.json"))
        val registry = AccountRegistryStore(File(tempFolder.root, "reg.json"), seedDefaultIfEmpty = false)
        val a1 = registry.addAccount("Main")
        val a2 = registry.addAccount("Alt")

        val callOrder = mutableListOf<String>()
        val cs1 = ConfigStore(File(tempFolder.root, "c1.json")).apply {
            mergeFetchedConversations(listOf(ConversationSummary("f1", "Sillaphat")))
            setFriendEnabled("f1", true)
        }
        val cs2 = ConfigStore(File(tempFolder.root, "c2.json")).apply {
            mergeFetchedConversations(listOf(ConversationSummary("f2", "PurinS.")))
            setFriendEnabled("f2", true)
        }

        val eng1 = RecordingEngine(
            accountId = a1.id,
            callOrder = callOrder,
            outcome = DispatchResult(sentCount = 1, sentNames = listOf("Sillaphat")),
            onRun = { cs1.recordStreakSent("f1", fixedNow.toLocalDateTime()) }
        )
        var altShouldSucceed = false
        val eng2 = RecordingEngine(
            accountId = a2.id,
            callOrder = callOrder,
            outcome = DispatchResult(failedCount = 1, failedNames = listOf("PurinS.")),
            onRun = {
                if (altShouldSucceed) {
                    cs2.recordStreakSent("f2", fixedNow.plusMinutes(1).toLocalDateTime())
                }
            }
        )

        val runtimes = mapOf(
            a1.id to ManagedAccountRuntime(a1, cs1, FakeSession(), eng1),
            a2.id to ManagedAccountRuntime(a2, cs2, FakeSession(), eng2)
        )
        val alarms = FakeAlarms()
        val notifier = FakeMultiNotifier()
        val coordinator = MultiAccountCoordinator(
            globalConfigStore = globalCfg,
            registryStore = registry,
            runtimeProvider = { slot -> runtimes[slot.id]!! },
            logStore = ActivityLogStore(File(tempFolder.root, "log.json")),
            alarmScheduler = alarms,
            connectivity = object : ConnectivityPort { override fun isOnline() = true },
            notifier = notifier,
            clock = { fixedNow },
            cooldownDelayMsProvider = { 0L }
        )

        // Attempt 0: Main succeeds, Alt fails -> schedules retry #1, no completion notification yet
        coordinator.runDispatchAll(force = false, triggerSource = "rollover", retryAttempt = 0)
        assertEquals(listOf(1), alarms.retries)
        assertTrue(notifier.multiCompleteReports.isEmpty())

        // Retry #1: Main is skipped (already sent today!), Alt succeeds -> merged notification has BOTH Main and Alt!
        altShouldSucceed = true
        eng2.outcome = DispatchResult(sentCount = 1, sentNames = listOf("PurinS."))
        callOrder.clear()
        coordinator.runDispatchAll(force = false, triggerSource = "retry", retryAttempt = 1)
        assertEquals(listOf(a2.id), callOrder) // Main wasn't even opened again!
        assertTrue(alarms.cancelledRetry)
        assertEquals(2, notifier.multiCompleteReports.size)
        assertEquals("Main", notifier.multiCompleteReports[0].accountLabel)
        assertEquals(listOf("Sillaphat"), notifier.multiCompleteReports[0].result.sentNames)
        assertEquals("Alt", notifier.multiCompleteReports[1].accountLabel)
        assertEquals(listOf("PurinS."), notifier.multiCompleteReports[1].result.sentNames)
    }
}
