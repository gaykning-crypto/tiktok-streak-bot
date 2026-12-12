package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.ActivityLogStore
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.DispatchResult
import com.tiktokstreakbot.data.FetchResult
import com.tiktokstreakbot.engine.StreakEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

interface AlarmSchedulerPort {
    fun rescheduleAll(config: AppConfig)
    fun scheduleRetry(attempt: Int, delayMillis: Long = 60_000L)
    fun scheduleBootCatchup(delayMillis: Long = 15_000L)
    fun cancelRetry()
}

interface ConnectivityPort {
    fun isOnline(): Boolean
}

interface AlertNotifierPort {
    fun notifySessionExpired()
    fun notifyDispatchComplete(sentCount: Int, failedCount: Int)
    fun notifyRetriesExhausted()
}

class DispatchCoordinator(
    private val configStore: ConfigStore,
    private val logStore: ActivityLogStore,
    private val engine: StreakEngine,
    private val alarmScheduler: AlarmSchedulerPort,
    private val connectivity: ConnectivityPort,
    private val notifier: AlertNotifierPort,
    private val clock: () -> ZonedDateTime = { ZonedDateTime.now() }
) {
    private val runningGuard = AtomicBoolean(false)
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    suspend fun runDispatch(
        force: Boolean,
        triggerSource: String,
        retryAttempt: Int = 0
    ): DispatchResult {
        if (!runningGuard.compareAndSet(false, true)) {
            val cfg = configStore.getConfig()
            runCatching { alarmScheduler.rescheduleAll(cfg) }
                .onFailure { e ->
                    logStore.append("✗ Failed to reschedule alarms: ${e.message ?: e::class.java.simpleName}")
                }
            if (!force && cfg.schedule.enabled) {
                val deferAttempt = retryAttempt.coerceAtLeast(1)
                logStore.append("Dispatch already in progress — deferring $triggerSource trigger by 20s.")
                runCatching { alarmScheduler.scheduleRetry(deferAttempt, BUSY_DEFER_DELAY_MS) }
            } else {
                logStore.append("Dispatch already in progress — skipping overlapping $triggerSource trigger.")
            }
            return DispatchResult()
        }
        _isRunning.value = true
        try {
            val cfg = configStore.getConfig()
            if (!force && !cfg.schedule.enabled) {
                logStore.append("Schedule paused — skipping $triggerSource run.")
                alarmScheduler.cancelRetry()
                return DispatchResult()
            }

            if (triggerSource == "rollover") {
                val waitMs = RolloverCalculator.earlyRolloverWaitMillis(
                    rolloverTimeHHMM = cfg.schedule.rolloverTime,
                    now = clock()
                )
                if (waitMs > 0L) {
                    logStore.append("Rollover alarm arrived early — waiting ${waitMs}ms for boundary.")
                    delay(waitMs)
                }
            }

            val startToday = clock().toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
            logStore.append("Starting streak dispatch ($triggerSource${if (retryAttempt > 0) " retry #$retryAttempt" else ""})...")

            if (!connectivity.isOnline()) {
                logStore.append("✗ Device appears offline.")
                handleRetry(retryAttempt, force)
                return DispatchResult(networkError = true)
            }

            val isGroupTest = triggerSource == "group_test"
            if (force && !isGroupTest) {
                alarmScheduler.cancelRetry()
            }

            val result = engine.dispatchStreaks(force = force, isTest = isGroupTest) { msg ->
                logStore.append(msg)
            }

            if (result.sessionExpired) {
                alarmScheduler.cancelRetry()
                notifier.notifySessionExpired()
                return result
            }

            if (isGroupTest) {
                return result
            }

            val postNow = clock()
            val today = postNow.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
            val crossedMidnight = today != startToday
            val stillPending = if (crossedMidnight) {
                configStore.getConfig().friends.values.any { target ->
                    target.enabled &&
                        !(target.lastSent ?: "").startsWith(startToday) &&
                        !(target.lastSent ?: "").startsWith(today)
                }
            } else {
                configStore.hasPendingStreaksToday(today)
            }
            val retryablePending = if (crossedMidnight) {
                configStore.getConfig().friends.values.any { target ->
                    target.enabled &&
                        !(target.lastSent ?: "").startsWith(startToday) &&
                        !(target.lastSent ?: "").startsWith(today) &&
                        target.lastUncertainDate != startToday &&
                        target.lastUncertainDate != today
                }
            } else {
                configStore.hasRetryablePendingStreaksToday(today)
            }

            val rolloverTime = RolloverCalculator.parseTimeOrDefault(
                configStore.getConfig().schedule.rolloverTime,
                LocalTime.MIDNIGHT
            )
            if (!configStore.hasPendingStreaksToday(today) && !postNow.toLocalTime().isBefore(rolloverTime)) {
                if (configStore.getConfig().schedule.lastRolloverDoneDay != today) {
                    configStore.setLastRolloverDoneDay(today)
                }
            }

            if ((result.networkError || retryablePending) && !force) {
                handleRetry(retryAttempt, force = false)
            } else {
                alarmScheduler.cancelRetry()
                if (stillPending && !retryablePending && !result.networkError && !force) {
                    logStore.append("Skipped automatic retry for unconfirmed send(s) to prevent duplicate messages.")
                }
                if (result.sentCount > 0 || result.failedCount > 0) {
                    notifier.notifyDispatchComplete(result.sentCount, result.failedCount)
                }
            }

            return result
        } finally {
            try {
                runCatching { alarmScheduler.rescheduleAll(configStore.getConfig()) }
                    .onFailure { e ->
                        logStore.append("✗ Failed to reschedule alarms: ${e.message ?: e::class.java.simpleName}")
                    }
            } finally {
                runningGuard.set(false)
                _isRunning.value = false
            }
        }
    }

    suspend fun runRefreshInbox(): FetchResult {
        if (!runningGuard.compareAndSet(false, true)) {
            logStore.append("Task already running — wait for it to finish before refreshing inbox.")
            return FetchResult.Error("Busy")
        }
        _isRunning.value = true
        try {
            if (!connectivity.isOnline()) {
                logStore.append("✗ Cannot refresh inbox while offline.")
                return FetchResult.Error("Offline")
            }
            val result = engine.fetchConversations { msg -> logStore.append(msg) }
            if (result is FetchResult.SessionExpired) {
                notifier.notifySessionExpired()
            }
            return result
        } finally {
            runningGuard.set(false)
            _isRunning.value = false
        }
    }

    suspend fun runSendTest(userId: String, name: String, message: String): Boolean {
        if (!runningGuard.compareAndSet(false, true)) {
            logStore.append("Task already running — cannot run test message right now.")
            return false
        }
        _isRunning.value = true
        try {
            if (!connectivity.isOnline()) {
                configStore.recordDispatchOutcome(
                    userId = userId,
                    ok = false,
                    isTest = true,
                    failureReason = "offline"
                )
                logStore.append("[TEST] ✗ Cannot send test while offline.")
                return false
            }
            return engine.sendTestMessage(userId, name, message) { msg -> logStore.append(msg) }
        } finally {
            runningGuard.set(false)
            _isRunning.value = false
        }
    }

    private fun handleRetry(currentAttempt: Int, force: Boolean) {
        if (force) return
        val nextAttempt = currentAttempt + 1
        if (nextAttempt <= MAX_RETRIES) {
            logStore.append("Scheduling automatic retry $nextAttempt/$MAX_RETRIES in 60s...")
            alarmScheduler.scheduleRetry(nextAttempt, RETRY_DELAY_MS)
        } else {
            alarmScheduler.cancelRetry()
            logStore.append("✗ All $MAX_RETRIES retries exhausted. Will try again at next schedule.")
            notifier.notifyRetriesExhausted()
        }
    }

    companion object {
        const val MAX_RETRIES = 5
        const val RETRY_DELAY_MS = 60_000L
        const val BUSY_DEFER_DELAY_MS = 20_000L
    }
}
