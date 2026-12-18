package com.tiktokstreakbot.scheduler

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.tiktokstreakbot.BuildConfig
import com.tiktokstreakbot.TikTokStreakApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch

class DispatchForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stopLock = Any()
    private var activeTasks = 0
    private var nextTaskToken = 0L
    private val activeTaskTokens = HashSet<Long>()
    private val activeWakeLocks = HashSet<PowerManager.WakeLock>()
    private var latestStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as TikTokStreakApp
        val action = intent?.action ?: ACTION_DISPATCH_SCHEDULED
        val accountId = intent?.getStringExtra(EXTRA_ACCOUNT_ID)?.trim()?.takeIf { it.isNotEmpty() }
        val statusText = when (action) {
            ACTION_REFRESH_INBOX -> "Syncing TikTok inbox..."
            ACTION_SEND_TEST -> "Sending test streak..."
            ACTION_SEND_GROUP_TEST -> "Sending group test streaks..."
            else -> if (BuildConfig.IS_MULTI_ACCOUNT && accountId == null) {
                "Running Master Terminal streak queue..."
            } else {
                "Sending TikTok streaks..."
            }
        }

        val notif = app.notificationHelper.buildRunningNotification(statusText)
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NotificationHelper.NOTIF_ID_RUNNING, notif, fgType)

        // Acquire service WakeLock synchronously BEFORE releasing AlarmReceiver's handoff lock
        // and scale duration dynamically for multi-account staggered sequential queues.
        val wakeLockDurationMs = (PER_ACCOUNT_WAKELOCK_MS * app.activeEnabledAccountCount().toLong())
            .coerceIn(PER_ACCOUNT_WAKELOCK_MS, MAX_FLEET_WAKELOCK_MS)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TikTokStreakBot:DispatchLock").apply {
            setReferenceCounted(false)
        }
        runCatching { wakeLock.acquire(wakeLockDurationMs) }
        AlarmReceiver.releaseHandoffWakeLock()

        val taskToken = synchronized(stopLock) {
            val token = ++nextTaskToken
            activeTaskTokens.add(token)
            activeTasks = activeTaskTokens.size
            activeWakeLocks.add(wakeLock)
            latestStartId = startId
            token
        }

        serviceScope.launch {
            try {
                if (BuildConfig.IS_MULTI_ACCOUNT) {
                    handleMultiAction(app, action, intent, accountId)
                } else {
                    handleSingleAction(app, action, intent)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app.logStore.append("✗ Background service error: ${e.message ?: e::class.java.simpleName}")
            } finally {
                releaseWakeLock(wakeLock)
                val stopId = synchronized(stopLock) {
                    val removed = activeTaskTokens.remove(taskToken)
                    activeTasks = activeTaskTokens.size
                    if (removed && activeTasks <= 0) latestStartId else -1
                }
                if (stopId != -1) {
                    stopSelf(stopId)
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun handleSingleAction(
        app: TikTokStreakApp,
        action: String,
        intent: Intent?
    ) {
        when (action) {
            ACTION_DISPATCH_FORCE -> {
                app.coordinator.runDispatch(force = true, triggerSource = "manual")
            }
            ACTION_DISPATCH_SCHEDULED -> {
                app.coordinator.runDispatch(force = false, triggerSource = "scheduled")
            }
            ACTION_DISPATCH_ROLLOVER -> {
                app.coordinator.runDispatch(force = false, triggerSource = "rollover")
            }
            ACTION_DISPATCH_BOOT_CATCHUP -> {
                app.coordinator.runDispatch(force = false, triggerSource = "boot_catchup")
            }
            ACTION_DISPATCH_RETRY -> {
                val attempt = intent?.getIntExtra(EXTRA_RETRY_ATTEMPT, 1) ?: 1
                app.coordinator.runDispatch(force = false, triggerSource = "retry", retryAttempt = attempt)
            }
            ACTION_REFRESH_INBOX -> {
                app.coordinator.runRefreshInbox()
            }
            ACTION_SEND_TEST -> {
                val uid = intent?.getStringExtra(EXTRA_USER_ID).orEmpty()
                val name = intent?.getStringExtra(EXTRA_USER_NAME).orEmpty()
                val msg = intent?.getStringExtra(EXTRA_TEST_MESSAGE) ?: "🔥"
                if (uid.isNotBlank()) {
                    app.coordinator.runSendTest(uid, name, msg)
                }
            }
            ACTION_SEND_GROUP_TEST -> {
                app.coordinator.runDispatch(force = true, triggerSource = "group_test")
            }
        }
    }

    private suspend fun handleMultiAction(
        app: TikTokStreakApp,
        action: String,
        intent: Intent?,
        accountId: String?
    ) {
        when (action) {
            ACTION_DISPATCH_FORCE -> {
                if (accountId != null) {
                    app.multiCoordinator.runDispatchAccount(accountId = accountId, force = true, isGroupTest = false)
                } else {
                    app.multiCoordinator.runDispatchAll(force = true, triggerSource = "manual")
                }
            }
            ACTION_DISPATCH_SCHEDULED -> {
                app.multiCoordinator.runDispatchAll(force = false, triggerSource = "scheduled")
            }
            ACTION_DISPATCH_ROLLOVER -> {
                app.multiCoordinator.runDispatchAll(force = false, triggerSource = "rollover")
            }
            ACTION_DISPATCH_BOOT_CATCHUP -> {
                app.multiCoordinator.runDispatchAll(force = false, triggerSource = "boot_catchup")
            }
            ACTION_DISPATCH_RETRY -> {
                val attempt = intent?.getIntExtra(EXTRA_RETRY_ATTEMPT, 1) ?: 1
                app.multiCoordinator.runDispatchAll(force = false, triggerSource = "retry", retryAttempt = attempt)
            }
            ACTION_REFRESH_INBOX -> {
                if (accountId != null) {
                    app.multiCoordinator.runRefreshInbox(accountId)
                }
            }
            ACTION_SEND_TEST -> {
                val uid = intent?.getStringExtra(EXTRA_USER_ID).orEmpty()
                val name = intent?.getStringExtra(EXTRA_USER_NAME).orEmpty()
                val msg = intent?.getStringExtra(EXTRA_TEST_MESSAGE) ?: "🔥"
                if (accountId != null && uid.isNotBlank()) {
                    app.multiCoordinator.runSendTest(accountId, uid, name, msg)
                }
            }
            ACTION_SEND_GROUP_TEST -> {
                if (accountId != null) {
                    app.multiCoordinator.runDispatchAccount(accountId = accountId, force = true, isGroupTest = true)
                }
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        val app = application as? TikTokStreakApp
        app?.logStore?.append("✗ Android foreground service timeout reached; stopping cleanly.")
        serviceScope.coroutineContext.cancelChildren()
        synchronized(stopLock) {
            activeTaskTokens.clear()
            activeTasks = 0
        }
        releaseAllWakeLocks()
        AlarmReceiver.releaseHandoffWakeLock()
        stopSelf()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        releaseAllWakeLocks()
        AlarmReceiver.releaseHandoffWakeLock()
        super.onDestroy()
    }

    private fun releaseWakeLock(wakeLock: PowerManager.WakeLock) {
        synchronized(stopLock) {
            activeWakeLocks.remove(wakeLock)
        }
        if (wakeLock.isHeld) {
            runCatching { wakeLock.release() }
        }
    }

    private fun releaseAllWakeLocks() {
        val locks = synchronized(stopLock) {
            val copy = activeWakeLocks.toList()
            activeWakeLocks.clear()
            copy
        }
        for (wl in locks) {
            if (wl.isHeld) {
                runCatching { wl.release() }
            }
        }
    }

    companion object {
        const val ACTION_DISPATCH_FORCE = "com.tiktokstreakbot.ACTION_DISPATCH_FORCE"
        const val ACTION_DISPATCH_SCHEDULED = "com.tiktokstreakbot.ACTION_DISPATCH_SCHEDULED"
        const val ACTION_DISPATCH_ROLLOVER = "com.tiktokstreakbot.ACTION_DISPATCH_ROLLOVER"
        const val ACTION_DISPATCH_BOOT_CATCHUP = "com.tiktokstreakbot.ACTION_DISPATCH_BOOT_CATCHUP"
        const val ACTION_DISPATCH_RETRY = "com.tiktokstreakbot.ACTION_DISPATCH_RETRY"
        const val ACTION_REFRESH_INBOX = "com.tiktokstreakbot.ACTION_REFRESH_INBOX"
        const val ACTION_SEND_TEST = "com.tiktokstreakbot.ACTION_SEND_TEST"
        const val ACTION_SEND_GROUP_TEST = "com.tiktokstreakbot.ACTION_SEND_GROUP_TEST"

        const val EXTRA_RETRY_ATTEMPT = "extra_retry_attempt"
        const val EXTRA_ACCOUNT_ID = "extra_account_id"
        const val EXTRA_USER_ID = "extra_user_id"
        const val EXTRA_USER_NAME = "extra_user_name"
        const val EXTRA_TEST_MESSAGE = "extra_test_message"

        private const val PER_ACCOUNT_WAKELOCK_MS = 6 * 60 * 1000L
        private const val MAX_FLEET_WAKELOCK_MS = 30 * 60 * 1000L

        private fun startServiceSafely(context: Context, intent: Intent) {
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { e ->
                val app = context.applicationContext as? TikTokStreakApp
                app?.logStore?.append("✗ Could not start background service (${e::class.java.simpleName}).")
            }
        }

        fun startForceDispatch(context: Context, accountId: String? = null) {
            val intent = Intent(context, DispatchForegroundService::class.java).apply {
                action = ACTION_DISPATCH_FORCE
                accountId?.let { putExtra(EXTRA_ACCOUNT_ID, it) }
            }
            startServiceSafely(context, intent)
        }

        fun startRefreshInbox(context: Context, accountId: String? = null) {
            val intent = Intent(context, DispatchForegroundService::class.java).apply {
                action = ACTION_REFRESH_INBOX
                accountId?.let { putExtra(EXTRA_ACCOUNT_ID, it) }
            }
            startServiceSafely(context, intent)
        }

        fun startSendTest(
            context: Context,
            userId: String,
            name: String,
            message: String,
            accountId: String? = null
        ) {
            val intent = Intent(context, DispatchForegroundService::class.java).apply {
                action = ACTION_SEND_TEST
                accountId?.let { putExtra(EXTRA_ACCOUNT_ID, it) }
                putExtra(EXTRA_USER_ID, userId)
                putExtra(EXTRA_USER_NAME, name)
                putExtra(EXTRA_TEST_MESSAGE, message)
            }
            startServiceSafely(context, intent)
        }

        fun startSendGroupTest(context: Context, accountId: String? = null) {
            val intent = Intent(context, DispatchForegroundService::class.java).apply {
                action = ACTION_SEND_GROUP_TEST
                accountId?.let { putExtra(EXTRA_ACCOUNT_ID, it) }
            }
            startServiceSafely(context, intent)
        }
    }
}
