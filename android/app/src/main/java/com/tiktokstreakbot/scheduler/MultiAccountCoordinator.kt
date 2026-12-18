package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.AccountRegistryStore
import com.tiktokstreakbot.data.AccountSlot
import com.tiktokstreakbot.data.ActivityLogStore
import com.tiktokstreakbot.data.AuthState
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.DispatchResult
import com.tiktokstreakbot.data.FetchResult
import com.tiktokstreakbot.data.SessionStateProvider
import com.tiktokstreakbot.engine.StreakEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

data class ManagedAccountRuntime(
    val slot: AccountSlot,
    val configStore: ConfigStore,
    val sessionStore: SessionStateProvider,
    val engine: StreakEngine
)

class MultiAccountCoordinator(
    private val globalConfigStore: ConfigStore,
    private val registryStore: AccountRegistryStore,
    private val runtimeProvider: (AccountSlot) -> ManagedAccountRuntime,
    private val logStore: ActivityLogStore,
    private val alarmScheduler: AlarmSchedulerPort,
    private val connectivity: ConnectivityPort,
    private val notifier: AlertNotifierPort,
    private val clock: () -> ZonedDateTime = { ZonedDateTime.now() },
    private val cooldownDelayMsProvider: (Boolean) -> Long = { isForce ->
        if (isForce) Random.nextLong(6_000L, 10_001L)
        else Random.nextLong(15_000L, 32_001L)
    }
) {
    private val runningGuard = AtomicBoolean(false)
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    suspend fun runDispatchAll(
        force: Boolean,
        triggerSource: String,
        retryAttempt: Int = 0
    ): List<AccountDispatchReport> {
        if (!runningGuard.compareAndSet(false, true)) {
            val cfg = globalConfigStore.getConfig()
            runCatching { alarmScheduler.rescheduleAll(cfg) }
                .onFailure { e ->
                    logStore.append("✗ Failed to reschedule alarms: ${e.message ?: e::class.java.simpleName}")
                }
            if (!force && cfg.schedule.enabled) {
                val deferAttempt = retryAttempt.coerceAtLeast(1)
                logStore.append("Master dispatch busy — deferring $triggerSource trigger by 20s.")
                runCatching { alarmScheduler.scheduleRetry(deferAttempt, DispatchCoordinator.BUSY_DEFER_DELAY_MS) }
            } else {
                logStore.append("Master dispatch busy — skipping overlapping $triggerSource trigger.")
            }
            return emptyList()
        }

        _isRunning.value = true
        try {
            val globalCfg = globalConfigStore.getConfig()
            if (!force && !globalCfg.schedule.enabled) {
                logStore.append("Global schedule paused — skipping $triggerSource run.")
                alarmScheduler.cancelRetry()
                return emptyList()
            }

            if (triggerSource == "rollover") {
                val waitMs = RolloverCalculator.earlyRolloverWaitMillis(
                    rolloverTimeHHMM = globalCfg.schedule.rolloverTime,
                    now = clock()
                )
                if (waitMs > 0L) {
                    logStore.append("Rollover alarm arrived early — waiting ${waitMs}ms for boundary.")
                    delay(waitMs)
                }
            }

            val enabledSlots = registryStore.getAccounts().filter { it.enabled }
            if (enabledSlots.isEmpty()) {
                logStore.append("No enabled accounts in Master Terminal. Add or enable an account first.")
                alarmScheduler.cancelRetry()
                return emptyList()
            }

            val startToday = clock().toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
            logStore.append(
                "Starting Master dispatch ($triggerSource${if (retryAttempt > 0) " retry #$retryAttempt" else ""}) across ${enabledSlots.size} enabled account(s)..."
            )

            val warmupMs = if (force) 0L else DispatchCoordinator.NETWORK_WARMUP_MS
            if (!connectivity.awaitOnline(warmupMs)) {
                logStore.append("✗ Device appears offline.")
                handleMultiRetry(retryAttempt, force, startToday, enabledSlots)
                return emptyList()
            }

            if (force) {
                alarmScheduler.cancelRetry()
            }

            val allRuntimes = enabledSlots.map { runtimeProvider(it) }
            val eligibleRuntimes = allRuntimes.filter { rt ->
                val friends = rt.configStore.getConfig().friends.values.filter { it.enabled }
                if (friends.isEmpty()) {
                    if (force) {
                        logStore.append("[${rt.slot.displayLabel}] No friends selected — skipping.")
                    }
                    return@filter false
                }
                if (!force && retryAttempt > 0 && rt.sessionStore.authState.value == AuthState.SESSION_EXPIRED) {
                    return@filter false
                }
                if (force) {
                    true
                } else {
                    friends.any {
                        !(it.lastSent ?: "").startsWith(startToday) && it.lastUncertainDate != startToday
                    }
                }
            }

            if (eligibleRuntimes.isEmpty()) {
                logStore.append("All enabled accounts with selected friends are already up to date for $startToday.")
                maybeMarkRolloverDone(clock(), startToday)
                alarmScheduler.cancelRetry()
                return emptyList()
            }

            val reports = ArrayList<AccountDispatchReport>(eligibleRuntimes.size)
            var sawNetworkError = false

            for ((index, rt) in eligibleRuntimes.withIndex()) {
                val tag = rt.slot.displayLabel
                _statusBanner.value = "Running [$tag] (${index + 1}/${eligibleRuntimes.size})..."
                val res = rt.engine.dispatchStreaks(
                    force = force,
                    isTest = false,
                    targetDate = startToday
                ) { msg ->
                    logStore.append("[$tag] $msg")
                }

                if (res.sessionExpired) {
                    notifier.notifyAccountSessionExpired(tag)
                } else {
                    if (res.networkError) sawNetworkError = true
                    reports.add(AccountDispatchReport(accountLabel = tag, result = res))
                }

                if (index < eligibleRuntimes.lastIndex) {
                    val nextTag = eligibleRuntimes[index + 1].slot.displayLabel
                    val gapMs = cooldownDelayMsProvider(force).coerceAtLeast(0L)
                    if (gapMs > 0L) {
                        val secs = (gapMs / 1000L).coerceAtLeast(1L)
                        logStore.append("Anti-bot cooldown (${secs}s) before [$nextTag]...")
                        _statusBanner.value = "Cooldown ${secs}s before [$nextTag]..."
                        delay(gapMs)
                    }
                }
            }

            val postNow = clock()
            val today = postNow.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
            val crossedMidnight = today != startToday

            var anyStillPending = false
            var anyRetryablePending = false
            for (rt in allRuntimes) {
                if (rt.sessionStore.authState.value == AuthState.SESSION_EXPIRED) continue
                val enabledFriends = rt.configStore.getConfig().friends.values.filter { it.enabled }
                if (enabledFriends.isEmpty()) continue

                val acctPending = if (crossedMidnight) {
                    enabledFriends.any { f ->
                        !(f.lastSent ?: "").startsWith(startToday) && !(f.lastSent ?: "").startsWith(today)
                    }
                } else {
                    rt.configStore.hasPendingStreaksToday(today)
                }
                val acctRetryable = if (crossedMidnight) {
                    enabledFriends.any { f ->
                        !(f.lastSent ?: "").startsWith(startToday) &&
                            !(f.lastSent ?: "").startsWith(today) &&
                            f.lastUncertainDate != startToday &&
                            f.lastUncertainDate != today
                    }
                } else {
                    rt.configStore.hasRetryablePendingStreaksToday(today)
                }

                if (acctPending) anyStillPending = true
                if (acctRetryable) anyRetryablePending = true
            }

            if (!anyStillPending) {
                maybeMarkRolloverDone(postNow, today)
            }

            if ((sawNetworkError || anyRetryablePending) && !force) {
                handleMultiRetry(retryAttempt, force = false, today = today, enabledSlots = enabledSlots)
            } else {
                alarmScheduler.cancelRetry()
                if (anyStillPending && !anyRetryablePending && !sawNetworkError && !force) {
                    logStore.append("Skipped automatic retry for unconfirmed send(s) to prevent duplicate messages.")
                }
                val notifReports = buildMergedNotificationReports(reports, allRuntimes, retryAttempt, force, today)
                if (notifReports.any { it.result.sentCount > 0 || it.result.failedCount > 0 }) {
                    notifier.notifyMultiDispatchComplete(notifReports)
                }
            }

            return reports
        } finally {
            _statusBanner.value = null
            try {
                runCatching { alarmScheduler.rescheduleAll(globalConfigStore.getConfig()) }
                    .onFailure { e ->
                        logStore.append("✗ Failed to reschedule alarms: ${e.message ?: e::class.java.simpleName}")
                    }
            } finally {
                runningGuard.set(false)
                _isRunning.value = false
            }
        }
    }

    suspend fun runDispatchAccount(
        accountId: String,
        force: Boolean = true,
        isGroupTest: Boolean = false
    ): DispatchResult {
        if (!runningGuard.compareAndSet(false, true)) {
            logStore.append("Task already running — wait for current operation to finish.")
            return DispatchResult()
        }
        _isRunning.value = true
        try {
            val slot = registryStore.getAccount(accountId) ?: run {
                logStore.append("✗ Account not found.")
                return DispatchResult()
            }
            val tag = slot.displayLabel
            if (!connectivity.isOnline()) {
                logStore.append("[$tag] ✗ Device appears offline.")
                return DispatchResult(networkError = true)
            }
            _statusBanner.value = if (isGroupTest) "Testing [$tag]..." else "Running [$tag]..."
            val today = clock().toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
            val rt = runtimeProvider(slot)
            val result = rt.engine.dispatchStreaks(
                force = force,
                isTest = isGroupTest,
                targetDate = today
            ) { msg ->
                logStore.append("[$tag] $msg")
            }
            if (result.sessionExpired) {
                notifier.notifyAccountSessionExpired(tag)
            } else if (!isGroupTest && (result.sentCount > 0 || result.failedCount > 0)) {
                notifier.notifyMultiDispatchComplete(
                    listOf(AccountDispatchReport(accountLabel = tag, result = result))
                )
            }
            return result
        } finally {
            _statusBanner.value = null
            runningGuard.set(false)
            _isRunning.value = false
        }
    }

    suspend fun runRefreshInbox(accountId: String): FetchResult {
        if (!runningGuard.compareAndSet(false, true)) {
            logStore.append("Task already running — wait for it to finish before refreshing inbox.")
            return FetchResult.Error("Busy")
        }
        _isRunning.value = true
        try {
            val slot = registryStore.getAccount(accountId) ?: return FetchResult.Error("Account not found")
            val tag = slot.displayLabel
            if (!connectivity.isOnline()) {
                logStore.append("[$tag] ✗ Cannot refresh inbox while offline.")
                return FetchResult.Error("Offline")
            }
            _statusBanner.value = "Syncing [$tag] inbox..."
            val rt = runtimeProvider(slot)
            val res = rt.engine.fetchConversations { msg -> logStore.append("[$tag] $msg") }
            if (res is FetchResult.SessionExpired) {
                notifier.notifyAccountSessionExpired(tag)
            }
            return res
        } finally {
            _statusBanner.value = null
            runningGuard.set(false)
            _isRunning.value = false
        }
    }

    suspend fun runSendTest(
        accountId: String,
        userId: String,
        name: String,
        message: String
    ): Boolean {
        if (!runningGuard.compareAndSet(false, true)) {
            logStore.append("Task already running — cannot run test message right now.")
            return false
        }
        _isRunning.value = true
        try {
            val slot = registryStore.getAccount(accountId) ?: return false
            val tag = slot.displayLabel
            val rt = runtimeProvider(slot)
            if (!connectivity.isOnline()) {
                rt.configStore.recordDispatchOutcome(
                    userId = userId,
                    ok = false,
                    isTest = true,
                    failureReason = "offline"
                )
                logStore.append("[$tag] [TEST] ✗ Cannot send test while offline.")
                return false
            }
            _statusBanner.value = "Sending test [$tag] -> $name..."
            return rt.engine.sendTestMessage(userId, name, message) { msg ->
                logStore.append("[$tag] $msg")
            }
        } finally {
            _statusBanner.value = null
            runningGuard.set(false)
            _isRunning.value = false
        }
    }

    private fun maybeMarkRolloverDone(now: ZonedDateTime, today: String) {
        val rolloverTime = RolloverCalculator.parseTimeOrDefault(
            globalConfigStore.getConfig().schedule.rolloverTime,
            LocalTime.MIDNIGHT
        )
        if (!now.toLocalTime().isBefore(rolloverTime)) {
            if (globalConfigStore.getConfig().schedule.lastRolloverDoneDay != today) {
                globalConfigStore.setLastRolloverDoneDay(today)
            }
        }
    }

    private fun buildMergedNotificationReports(
        currentReports: List<AccountDispatchReport>,
        allRuntimes: List<ManagedAccountRuntime>,
        retryAttempt: Int,
        force: Boolean,
        today: String
    ): List<AccountDispatchReport> {
        if (retryAttempt <= 0 || force) return currentReports
        val reportByLabel = currentReports.associateBy { it.accountLabel }
        val merged = ArrayList<AccountDispatchReport>(allRuntimes.size)
        for (rt in allRuntimes) {
            val label = rt.slot.displayLabel
            val enabledFriends = rt.configStore.getConfig().friends.values.filter { it.enabled }
            if (enabledFriends.isEmpty()) continue
            val cur = reportByLabel[label]?.result ?: DispatchResult()

            val sentMerged = LinkedHashSet<String>().apply {
                enabledFriends.filter { (it.lastSent ?: "").startsWith(today) }.forEach { add(it.name) }
                addAll(cur.sentNames)
            }.toList()
            val uncertainMerged = LinkedHashSet<String>().apply {
                enabledFriends.filter {
                    !(it.lastSent ?: "").startsWith(today) && it.lastUncertainDate == today
                }.forEach { add(it.name) }
                addAll(cur.uncertainNames)
            }.toList()
            val failedFiltered = cur.failedNames.filterNot { it in sentMerged || it in uncertainMerged }

            val sentCount = maxOf(cur.sentCount, sentMerged.size)
            val uncertainCount = maxOf(cur.uncertainSendCount, uncertainMerged.size)
            val definiteFailed = maxOf((cur.failedCount - cur.uncertainSendCount).coerceAtLeast(0), failedFiltered.size)
            if (sentCount > 0 || definiteFailed > 0 || uncertainCount > 0) {
                merged.add(
                    AccountDispatchReport(
                        accountLabel = label,
                        result = cur.copy(
                            sentCount = sentCount,
                            failedCount = definiteFailed + uncertainCount,
                            uncertainSendCount = uncertainCount,
                            sentNames = sentMerged,
                            failedNames = failedFiltered,
                            uncertainNames = uncertainMerged
                        )
                    )
                )
            }
        }
        return merged
    }

    private fun handleMultiRetry(
        currentAttempt: Int,
        force: Boolean,
        today: String,
        enabledSlots: List<AccountSlot>
    ) {
        if (force) return
        val nextAttempt = currentAttempt + 1
        if (nextAttempt <= DispatchCoordinator.MAX_RETRIES) {
            logStore.append("Scheduling automatic retry $nextAttempt/${DispatchCoordinator.MAX_RETRIES} in 60s...")
            alarmScheduler.scheduleRetry(nextAttempt, DispatchCoordinator.RETRY_DELAY_MS)
        } else {
            alarmScheduler.cancelRetry()
            logStore.append("✗ All ${DispatchCoordinator.MAX_RETRIES} retries exhausted. Will try again at next schedule.")
            val lines = ArrayList<String>()
            for (slot in enabledSlots) {
                val rt = runtimeProvider(slot)
                val enabledFriends = rt.configStore.getConfig().friends.values.filter { it.enabled }
                val failedToday = enabledFriends
                    .filter { !(it.lastSent ?: "").startsWith(today) && it.lastUncertainDate != today }
                    .map { it.name }
                val sentToday = enabledFriends
                    .filter { (it.lastSent ?: "").startsWith(today) }
                    .map { it.name }
                if (failedToday.isNotEmpty() || sentToday.isNotEmpty()) {
                    val parts = ArrayList<String>(2)
                    if (sentToday.isNotEmpty()) parts.add("✓ ${sentToday.size} sent")
                    if (failedToday.isNotEmpty()) parts.add("✗ Failed: ${failedToday.take(5).joinToString(", ")}")
                    lines.add("[${slot.displayLabel}] ${parts.joinToString(" · ")}")
                }
            }
            notifier.notifyMultiRetriesExhausted(lines)
        }
    }
}
