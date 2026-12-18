package com.tiktokstreakbot

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.tiktokstreakbot.data.AccountRegistryStore
import com.tiktokstreakbot.data.AccountSlot
import com.tiktokstreakbot.data.ActivityLogStore
import com.tiktokstreakbot.data.AuthState
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.SessionStore
import com.tiktokstreakbot.data.WebViewProfileSupport
import com.tiktokstreakbot.engine.TikTokWebViewEngine
import com.tiktokstreakbot.scheduler.ConnectivityPort
import com.tiktokstreakbot.scheduler.DispatchCoordinator
import com.tiktokstreakbot.scheduler.ManagedAccountRuntime
import com.tiktokstreakbot.scheduler.MultiAccountCoordinator
import com.tiktokstreakbot.scheduler.NotificationHelper
import com.tiktokstreakbot.scheduler.StreakAlarmScheduler
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class TikTokStreakApp : Application() {

    lateinit var configStore: ConfigStore
        private set
    lateinit var logStore: ActivityLogStore
        private set
    lateinit var sessionStore: SessionStore
        private set
    lateinit var alarmScheduler: StreakAlarmScheduler
        private set
    lateinit var notificationHelper: NotificationHelper
        private set
    lateinit var webViewEngine: TikTokWebViewEngine
        private set
    lateinit var coordinator: DispatchCoordinator
        private set

    // Multi-Account Master Terminal components
    lateinit var accountRegistry: AccountRegistryStore
        private set
    lateinit var multiCoordinator: MultiAccountCoordinator
        private set
    private val accountRuntimes = ConcurrentHashMap<String, ManagedAccountRuntime>()

    override fun onCreate() {
        super.onCreate()
        configStore = ConfigStore(File(filesDir, "config.json"))
        logStore = ActivityLogStore(File(filesDir, "activity_log.json"))
        sessionStore = SessionStore(this)
        alarmScheduler = StreakAlarmScheduler(this)
        notificationHelper = NotificationHelper(this).also { it.ensureChannels() }
        webViewEngine = TikTokWebViewEngine(this, configStore, sessionStore)

        val connectivity = object : ConnectivityPort {
            private fun inspectNetwork(): Pair<Boolean, Boolean> = runCatching {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching (false to false)
                val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                hasInternet to (hasInternet && isValidated)
            }.getOrDefault(false to false)

            override fun isOnline(): Boolean = inspectNetwork().first

            override suspend fun awaitOnline(timeoutMs: Long): Boolean {
                val initial = inspectNetwork()
                if (initial.second) return true
                if (timeoutMs <= 0L) return initial.first
                val deadline = System.currentTimeMillis() + timeoutMs
                var sawInternet = initial.first
                while (System.currentTimeMillis() < deadline) {
                    kotlinx.coroutines.delay(500L)
                    val cur = inspectNetwork()
                    if (cur.second) return true
                    sawInternet = cur.first
                }
                return sawInternet
            }
        }

        coordinator = DispatchCoordinator(
            configStore = configStore,
            logStore = logStore,
            engine = webViewEngine,
            alarmScheduler = alarmScheduler,
            connectivity = connectivity,
            notifier = notificationHelper
        )

        accountRegistry = AccountRegistryStore(
            registryFile = File(filesDir, "accounts_registry.json"),
            seedDefaultIfEmpty = BuildConfig.IS_MULTI_ACCOUNT
        )
        multiCoordinator = MultiAccountCoordinator(
            globalConfigStore = configStore,
            registryStore = accountRegistry,
            runtimeProvider = { slot -> getOrCreateAccountRuntime(slot) },
            logStore = logStore,
            alarmScheduler = alarmScheduler,
            connectivity = connectivity,
            notifier = notificationHelper
        )

        if (BuildConfig.IS_MULTI_ACCOUNT) {
            for (slot in accountRegistry.getAccounts()) {
                getOrCreateAccountRuntime(slot)
            }
        }

        runCatching { alarmScheduler.rescheduleAll(configStore.getConfig()) }
    }

    fun getOrCreateAccountRuntime(slot: AccountSlot): ManagedAccountRuntime {
        val existing = accountRuntimes[slot.id]
        if (existing != null) {
            return if (existing.slot == slot) existing else existing.copy(slot = slot).also {
                accountRuntimes[slot.id] = it
            }
        }
        return synchronized(accountRuntimes) {
            accountRuntimes[slot.id]?.let { return@synchronized it }
            val acctDir = File(filesDir, "accounts/${slot.id}").apply { mkdirs() }
            val acctConfig = ConfigStore(File(acctDir, "config.json"))
            val acctSession = SessionStore(
                context = this,
                profileName = slot.profileName,
                keyPrefix = "${slot.id}_"
            )
            val acctEngine = TikTokWebViewEngine(
                appContext = this,
                configStore = acctConfig,
                sessionStore = acctSession,
                profileName = slot.profileName,
                onSelfHandleDetected = { handle ->
                    accountRegistry.updateAccountUsername(slot.id, handle)
                }
            )
            ManagedAccountRuntime(
                slot = slot,
                configStore = acctConfig,
                sessionStore = acctSession,
                engine = acctEngine
            ).also { accountRuntimes[slot.id] = it }
        }
    }

    fun getAccountRuntimeById(accountId: String): ManagedAccountRuntime? {
        val slot = accountRegistry.getAccount(accountId) ?: return null
        return getOrCreateAccountRuntime(slot)
    }

    fun resolveSessionStore(accountId: String?): SessionStore {
        if (!BuildConfig.IS_MULTI_ACCOUNT || accountId.isNullOrBlank()) {
            return sessionStore
        }
        val rt = getAccountRuntimeById(accountId)
        return (rt?.sessionStore as? SessionStore) ?: sessionStore
    }

    fun onAccountLoginCompleted(
        accountId: String?,
        accountLabel: String?,
        detectedHandle: String?
    ) {
        if (!BuildConfig.IS_MULTI_ACCOUNT || accountId.isNullOrBlank()) {
            logStore.append("✓ TikTok login successful! Syncing inbox...")
            return
        }
        if (!detectedHandle.isNullOrBlank()) {
            accountRegistry.updateAccountUsername(accountId, detectedHandle)
        }
        val tag = accountRegistry.getAccount(accountId)?.displayLabel
            ?: accountLabel?.takeIf { it.isNotBlank() }
            ?: accountId
        val handleNote = detectedHandle?.takeIf { it.isNotBlank() }?.let { " (@$it)" }.orEmpty()
        logStore.append("[$tag] ✓ TikTok login successful$handleNote! Syncing inbox...")
    }

    fun deleteAccountCompletely(accountId: String) {
        val removed = accountRegistry.removeAccount(accountId) ?: return
        val runtime = accountRuntimes.remove(accountId)
        (runtime?.sessionStore as? SessionStore)?.let { store ->
            store.clearSession()
            store.purgeAccountPrefs()
        }
        WebViewProfileSupport.deleteIsolatedProfile(removed.profileName)
        runCatching { File(filesDir, "accounts/${removed.id}").deleteRecursively() }
        logStore.append("Removed account [${removed.displayLabel}] and wiped its isolated session.")
    }

    fun activeEnabledAccountCount(): Int {
        if (!BuildConfig.IS_MULTI_ACCOUNT) return 1
        return accountRegistry.getAccounts().count { it.enabled }.coerceAtLeast(1)
    }

    fun hasAnyRetryablePendingStreaksToday(today: String): Boolean {
        if (!BuildConfig.IS_MULTI_ACCOUNT) {
            return configStore.hasRetryablePendingStreaksToday(today)
        }
        return accountRegistry.getAccounts()
            .filter { it.enabled }
            .any { slot ->
                val rt = getOrCreateAccountRuntime(slot)
                rt.sessionStore.authState.value != AuthState.SESSION_EXPIRED &&
                    rt.configStore.hasRetryablePendingStreaksToday(today)
            }
    }
}
