package com.tiktokstreakbot.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tiktokstreakbot.BuildConfig
import com.tiktokstreakbot.TikTokStreakApp
import com.tiktokstreakbot.data.AccountSlot
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.AuthState
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.LogEntry
import com.tiktokstreakbot.data.MessageMode
import com.tiktokstreakbot.scheduler.DispatchForegroundService
import com.tiktokstreakbot.scheduler.RolloverCalculator
import com.tiktokstreakbot.updater.ApkInstaller
import com.tiktokstreakbot.updater.AppUpdateInfo
import com.tiktokstreakbot.updater.UpdateCheckResult
import com.tiktokstreakbot.updater.UpdateChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

sealed class UpdateUiState {
    data object Idle : UpdateUiState()
    data object Checking : UpdateUiState()
    data object UpToDate : UpdateUiState()
    data class Available(val info: AppUpdateInfo) : UpdateUiState()
    data class Downloading(val info: AppUpdateInfo, val percent: Int) : UpdateUiState()
    data class Error(val info: AppUpdateInfo?, val message: String) : UpdateUiState()
}

data class AccountUiSnapshot(
    val slot: AccountSlot,
    val authState: AuthState,
    val config: AppConfig,
    val selectedFriendsCount: Int,
    val totalFriendsCount: Int,
    val sentTodayCount: Int,
    val unconfirmedTodayCount: Int
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as TikTokStreakApp

    val isMultiAccountEdition: Boolean = BuildConfig.IS_MULTI_ACCOUNT
    val config: StateFlow<AppConfig> = app.configStore.configFlow
    val logs: StateFlow<List<LogEntry>> = app.logStore.entries
    val authState: StateFlow<AuthState> = app.sessionStore.authState
    val isRunning: StateFlow<Boolean> = if (BuildConfig.IS_MULTI_ACCOUNT) {
        app.multiCoordinator.isRunning
    } else {
        app.coordinator.isRunning
    }
    val multiStatusBanner: StateFlow<String?> = app.multiCoordinator.statusBanner

    private val _selectedAccountId = MutableStateFlow<String?>(null)
    val selectedAccountId: StateFlow<String?> = _selectedAccountId.asStateFlow()

    private val _accountSnapshots = MutableStateFlow<List<AccountUiSnapshot>>(emptyList())
    val accountSnapshots: StateFlow<List<AccountUiSnapshot>> = _accountSnapshots.asStateFlow()

    private val _countdown = MutableStateFlow("")
    val countdown: StateFlow<String> = _countdown.asStateFlow()

    private val _todayDate = MutableStateFlow(LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE))
    val todayDate: StateFlow<String> = _todayDate.asStateFlow()

    private val _statusPulse = MutableStateFlow(false)
    val statusPulse: StateFlow<Boolean> = _statusPulse.asStateFlow()

    private val _permissions = MutableStateFlow(PermissionHelper.check(app))
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    private val _saveFeedback = MutableStateFlow<String?>(null)
    val saveFeedback: StateFlow<String?> = _saveFeedback.asStateFlow()

    private val _updateState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()
    private val updateCheckInFlight = AtomicBoolean(false)
    private val uiActive = MutableStateFlow(true)

    @Volatile
    private var lastAutoRefreshAttemptMs: Long = 0L
    @Volatile
    private var lastRefreshTriggerMs: Long = 0L
    private val perAccountAutoRefreshMs = ConcurrentHashMap<String, Long>()
    private val perAccountRefreshTriggerMs = ConcurrentHashMap<String, Long>()

    val appVersion: String = BuildConfig.VERSION_NAME

    init {
        if (isMultiAccountEdition) {
            refreshMultiSnapshots()
        }
        startCountdownLoop()
        startAuthSyncLoop()
        checkForUpdates(manual = false)
    }

    fun setUiActive(active: Boolean) {
        uiActive.value = active
    }

    private fun startCountdownLoop() {
        viewModelScope.launch {
            while (true) {
                uiActive.first { it }
                try {
                    val now = ZonedDateTime.now()
                    val today = now.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
                    _todayDate.value = today
                    _countdown.value = RolloverCalculator.nextCountdownLabel(
                        app.configStore.getConfig(),
                        now
                    )
                    if (isMultiAccountEdition) {
                        refreshMultiSnapshots(today)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                delay(1000L)
            }
        }
    }

    private fun startAuthSyncLoop() {
        viewModelScope.launch {
            while (true) {
                uiActive.first { it }
                try {
                    if (isMultiAccountEdition) {
                        for (slot in app.accountRegistry.getAccounts()) {
                            app.getOrCreateAccountRuntime(slot).sessionStore.refreshAuthState()
                        }
                        refreshMultiSnapshots()
                    } else {
                        app.sessionStore.refreshAuthState()
                    }
                    _statusPulse.value = true
                    delay(360L)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                } finally {
                    _statusPulse.value = false
                }
                delay(2640L)
            }
        }
    }

    fun refreshMultiSnapshots(todayOverride: String? = null) {
        if (!isMultiAccountEdition) return
        val today = todayOverride ?: _todayDate.value
        val slots = app.accountRegistry.getAccounts()
        val selected = _selectedAccountId.value
        if (selected != null && slots.none { it.id == selected }) {
            _selectedAccountId.value = null
        }
        val list = slots.map { slot ->
            val rt = app.getOrCreateAccountRuntime(slot)
            val cfg = rt.configStore.getConfig()
            val enabledFriends = cfg.friends.values.filter { it.enabled }
            val sent = enabledFriends.count { (it.lastSent ?: "").startsWith(today) }
            val unconfirmed = enabledFriends.count {
                !(it.lastSent ?: "").startsWith(today) && it.lastUncertainDate == today
            }
            AccountUiSnapshot(
                slot = slot,
                authState = rt.sessionStore.authState.value,
                config = cfg,
                selectedFriendsCount = enabledFriends.size,
                totalFriendsCount = cfg.friends.size,
                sentTodayCount = sent,
                unconfirmedTodayCount = unconfirmed
            )
        }
        _accountSnapshots.value = list
    }

    fun refreshPermissions() {
        _permissions.value = PermissionHelper.check(app)
    }

    fun refreshPermissionsAndRescheduleIfChanged() {
        val previous = _permissions.value
        val current = PermissionHelper.check(app)
        _permissions.value = current
        if (current.exactAlarmsAllowed != previous.exactAlarmsAllowed) {
            runCatching { app.alarmScheduler.rescheduleAll(app.configStore.getConfig()) }
            if (current.exactAlarmsAllowed) {
                app.logStore.append("Exact Alarms permission granted — upgraded scheduled alarms.")
            }
        }
    }

    fun refreshAuthNow() {
        if (isMultiAccountEdition) {
            for (slot in app.accountRegistry.getAccounts()) {
                app.getOrCreateAccountRuntime(slot).sessionStore.refreshAuthState()
            }
            refreshMultiSnapshots()
        } else {
            app.sessionStore.refreshAuthState()
        }
    }

    // ---- Single Edition Actions ----

    fun logout() {
        if (isRunning.value) return
        app.sessionStore.clearSession()
        app.logStore.append("Disconnected TikTok session.")
    }

    fun runNow() {
        DispatchForegroundService.startForceDispatch(app)
    }

    fun refreshInbox() {
        if (isRunning.value) return
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastRefreshTriggerMs < REFRESH_DEBOUNCE_MS) return
        lastRefreshTriggerMs = nowMs
        lastAutoRefreshAttemptMs = nowMs
        DispatchForegroundService.startRefreshInbox(app)
    }

    fun maybeAutoRefreshInbox() {
        if (isMultiAccountEdition) return
        if (authState.value != AuthState.CONNECTED || isRunning.value) return
        val cfg = app.configStore.getConfig()
        if (!ConfigStore.isInboxSyncDue(cfg)) return
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastAutoRefreshAttemptMs < AUTO_REFRESH_ATTEMPT_COOLDOWN_MS) return
        if (nowMs - lastRefreshTriggerMs < REFRESH_DEBOUNCE_MS) return
        lastRefreshTriggerMs = nowMs
        lastAutoRefreshAttemptMs = nowMs
        val hours = ConfigStore.normalizeAutoRefreshHours(cfg.schedule.inboxAutoRefreshHours)
        val reason = if (cfg.schedule.lastInboxSync.isNullOrBlank()) "first sync" else "last sync > ${hours}h ago"
        app.logStore.append("Auto-refreshing TikTok inbox ($reason)...")
        DispatchForegroundService.startRefreshInbox(app)
    }

    fun toggleFriend(userId: String, enabled: Boolean) {
        app.configStore.setFriendEnabled(userId, enabled)
    }

    fun setAllFriendsEnabled(enabled: Boolean) {
        app.configStore.setAllFriendsEnabled(enabled)
        app.logStore.append(if (enabled) "Selected all friends." else "Cleared friend selection.")
    }

    fun sendTest(userId: String, name: String) {
        val msg = app.configStore.getConfig().messages.defaultText.ifBlank { "🔥" }
        DispatchForegroundService.startSendTest(app, userId, name, msg)
    }

    fun sendGroupTest() {
        val count = app.configStore.getConfig().friends.values.count { it.enabled }
        if (count == 0) {
            app.logStore.append("[GROUP TEST] Select at least one friend in FRIENDS first.")
            return
        }
        DispatchForegroundService.startSendGroupTest(app)
    }

    // ---- Multi-Account Master Terminal Actions ----

    fun selectAccountView(accountId: String?) {
        _selectedAccountId.value = accountId
        clearSaveFeedback()
        if (accountId != null) {
            maybeAutoRefreshAccountInbox(accountId)
        }
    }

    fun addAccount(label: String): AccountSlot {
        val created = app.accountRegistry.addAccount(label)
        app.getOrCreateAccountRuntime(created)
        app.logStore.append("Added isolated account [${created.displayLabel}]. Tap LOGIN to connect TikTok.")
        refreshMultiSnapshots()
        return created
    }

    fun renameAccount(accountId: String, newLabel: String) {
        val clean = newLabel.trim()
        if (clean.isEmpty()) return
        app.accountRegistry.renameAccount(accountId, clean)
        refreshMultiSnapshots()
    }

    fun setAccountEnabled(accountId: String, enabled: Boolean) {
        app.accountRegistry.setAccountEnabled(accountId, enabled)
        val label = app.accountRegistry.getAccount(accountId)?.displayLabel ?: accountId
        app.logStore.append("[$label] Account ${if (enabled) "enabled" else "paused"} in Master queue.")
        refreshMultiSnapshots()
    }

    fun logoutAccount(accountId: String) {
        if (isRunning.value) return
        val rt = app.getAccountRuntimeById(accountId) ?: return
        rt.sessionStore.clearSession()
        app.logStore.append("[${rt.slot.displayLabel}] Disconnected isolated TikTok session.")
        refreshMultiSnapshots()
    }

    fun deleteAccount(accountId: String) {
        if (isRunning.value) return
        if (_selectedAccountId.value == accountId) {
            _selectedAccountId.value = null
        }
        app.deleteAccountCompletely(accountId)
        refreshMultiSnapshots()
    }

    fun runAllAccounts() {
        DispatchForegroundService.startForceDispatch(app, accountId = null)
    }

    fun runSingleAccount(accountId: String) {
        DispatchForegroundService.startForceDispatch(app, accountId = accountId)
    }

    fun refreshAccountInbox(accountId: String) {
        if (isRunning.value) return
        val nowMs = System.currentTimeMillis()
        val lastTrigger = perAccountRefreshTriggerMs[accountId] ?: 0L
        if (nowMs - lastTrigger < REFRESH_DEBOUNCE_MS) return
        perAccountRefreshTriggerMs[accountId] = nowMs
        perAccountAutoRefreshMs[accountId] = nowMs
        DispatchForegroundService.startRefreshInbox(app, accountId = accountId)
    }

    fun maybeAutoRefreshAccountInbox(accountId: String) {
        if (isRunning.value) return
        val rt = app.getAccountRuntimeById(accountId) ?: return
        if (rt.sessionStore.refreshAuthState() != AuthState.CONNECTED) return
        val globalHours = ConfigStore.normalizeAutoRefreshHours(
            app.configStore.getConfig().schedule.inboxAutoRefreshHours
        )
        val acctCfg = rt.configStore.getConfig()
        val effectiveCfg = acctCfg.copy(
            schedule = acctCfg.schedule.copy(inboxAutoRefreshHours = globalHours)
        )
        if (!ConfigStore.isInboxSyncDue(effectiveCfg)) return
        val nowMs = System.currentTimeMillis()
        val lastAuto = perAccountAutoRefreshMs[accountId] ?: 0L
        val lastTrigger = perAccountRefreshTriggerMs[accountId] ?: 0L
        if (nowMs - lastAuto < AUTO_REFRESH_ATTEMPT_COOLDOWN_MS) return
        if (nowMs - lastTrigger < REFRESH_DEBOUNCE_MS) return
        perAccountRefreshTriggerMs[accountId] = nowMs
        perAccountAutoRefreshMs[accountId] = nowMs
        val reason = if (acctCfg.schedule.lastInboxSync.isNullOrBlank()) "first sync" else "last sync > ${globalHours}h ago"
        app.logStore.append("[${rt.slot.displayLabel}] Auto-refreshing inbox ($reason)...")
        DispatchForegroundService.startRefreshInbox(app, accountId = accountId)
    }

    fun toggleAccountFriend(accountId: String, userId: String, enabled: Boolean) {
        val rt = app.getAccountRuntimeById(accountId) ?: return
        rt.configStore.setFriendEnabled(userId, enabled)
        refreshMultiSnapshots()
    }

    fun setAllAccountFriendsEnabled(accountId: String, enabled: Boolean) {
        val rt = app.getAccountRuntimeById(accountId) ?: return
        rt.configStore.setAllFriendsEnabled(enabled)
        app.logStore.append("[${rt.slot.displayLabel}] ${if (enabled) "Selected all friends." else "Cleared friend selection."}")
        refreshMultiSnapshots()
    }

    fun sendAccountTest(accountId: String, userId: String, name: String) {
        val rt = app.getAccountRuntimeById(accountId) ?: return
        val msg = rt.configStore.getConfig().messages.defaultText.ifBlank { "🔥" }
        DispatchForegroundService.startSendTest(app, userId, name, msg, accountId = accountId)
    }

    fun sendAccountGroupTest(accountId: String) {
        val rt = app.getAccountRuntimeById(accountId) ?: return
        val count = rt.configStore.getConfig().friends.values.count { it.enabled }
        if (count == 0) {
            app.logStore.append("[${rt.slot.displayLabel}] [GROUP TEST] Select at least one friend first.")
            return
        }
        DispatchForegroundService.startSendGroupTest(app, accountId = accountId)
    }

    fun saveGlobalScheduleOnly(
        enabled: Boolean,
        dailyTime: String,
        rolloverTime: String,
        autoSendOnBoot: Boolean,
        inboxAutoRefreshHours: Int
    ) {
        val cleanDaily = dailyTime.trim()
        val cleanRollover = rolloverTime.trim()
        if (!ConfigStore.isValidTimeHHMM(cleanDaily)) {
            _saveFeedback.value = "Invalid Daily Run Time (use 24h HH:MM, e.g. 23:00)"
            return
        }
        if (!ConfigStore.isValidTimeHHMM(cleanRollover)) {
            _saveFeedback.value = "Invalid Rollover Time (use 24h HH:MM, e.g. 00:00)"
            return
        }
        val normalizedRefresh = ConfigStore.normalizeAutoRefreshHours(inboxAutoRefreshHours)
        app.configStore.updateSchedule(
            enabled = enabled,
            time = cleanDaily,
            rolloverTime = cleanRollover,
            autoSendOnBoot = autoSendOnBoot,
            inboxAutoRefreshHours = normalizedRefresh
        )
        app.alarmScheduler.rescheduleAll(app.configStore.getConfig())
        val refreshText = if (normalizedRefresh == 0) "Off" else "${normalizedRefresh}h"
        app.logStore.append("Saved Master schedule (Daily $cleanDaily, Reset $cleanRollover, Auto-Refresh $refreshText, enabled=$enabled).")
        _saveFeedback.value = "Saved! Master alarms updated."
    }

    fun saveAccountMessages(
        accountId: String,
        mode: MessageMode,
        defaultText: String,
        poolText: String
    ) {
        val rt = app.getAccountRuntimeById(accountId) ?: return
        val pool = poolText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        rt.configStore.updateMessages(
            mode = mode,
            defaultText = defaultText,
            customPool = pool
        )
        app.logStore.append("[${rt.slot.displayLabel}] Saved message settings (${mode.name}).")
        _saveFeedback.value = "Saved messages for ${rt.slot.displayLabel}!"
        refreshMultiSnapshots()
    }

    // ---- Shared Actions ----

    fun clearLogs() {
        app.logStore.clear()
    }

    fun saveScheduleAndMessages(
        enabled: Boolean,
        dailyTime: String,
        rolloverTime: String,
        autoSendOnBoot: Boolean,
        inboxAutoRefreshHours: Int,
        mode: MessageMode,
        defaultText: String,
        poolText: String
    ) {
        val cleanDaily = dailyTime.trim()
        val cleanRollover = rolloverTime.trim()
        if (!ConfigStore.isValidTimeHHMM(cleanDaily)) {
            _saveFeedback.value = "Invalid Daily Run Time (use 24h HH:MM, e.g. 23:00)"
            return
        }
        if (!ConfigStore.isValidTimeHHMM(cleanRollover)) {
            _saveFeedback.value = "Invalid Rollover Time (use 24h HH:MM, e.g. 00:00)"
            return
        }

        val normalizedRefresh = ConfigStore.normalizeAutoRefreshHours(inboxAutoRefreshHours)
        val pool = poolText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        app.configStore.updateSchedule(
            enabled = enabled,
            time = cleanDaily,
            rolloverTime = cleanRollover,
            autoSendOnBoot = autoSendOnBoot,
            inboxAutoRefreshHours = normalizedRefresh
        )
        app.configStore.updateMessages(
            mode = mode,
            defaultText = defaultText,
            customPool = pool
        )
        app.alarmScheduler.rescheduleAll(app.configStore.getConfig())
        val refreshText = if (normalizedRefresh == 0) "Off" else "${normalizedRefresh}h"
        app.logStore.append("Saved schedule (Daily $cleanDaily, Reset $cleanRollover, Auto-Refresh $refreshText, enabled=$enabled).")
        _saveFeedback.value = "Saved! Alarms updated."
    }

    fun clearSaveFeedback() {
        _saveFeedback.value = null
    }

    fun checkForUpdates(manual: Boolean = true) {
        if (_updateState.value is UpdateUiState.Downloading) return
        if (!updateCheckInFlight.compareAndSet(false, true)) return

        val previousState = _updateState.value
        if (manual) {
            if (previousState !is UpdateUiState.Available) {
                _updateState.value = UpdateUiState.Checking
            }
            app.logStore.append("Checking GitHub Releases for updates (current v$appVersion)...")
        }
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    UpdateChecker.checkForUpdateResult(
                        currentVersion = appVersion,
                        expectedAssetName = BuildConfig.ANDROID_ASSET_NAME
                    )
                }
                if (_updateState.value is UpdateUiState.Downloading) return@launch
                when (result) {
                    is UpdateCheckResult.Available -> {
                        _updateState.value = UpdateUiState.Available(result.info)
                        app.logStore.append("Update available: v${result.info.version} (current v$appVersion).")
                    }
                    UpdateCheckResult.UpToDate -> {
                        if (manual) {
                            _updateState.value = UpdateUiState.UpToDate
                            app.logStore.append("Up to date (v$appVersion).")
                        }
                    }
                    is UpdateCheckResult.Error -> {
                        if (manual) {
                            if (previousState is UpdateUiState.Available) {
                                _updateState.value = previousState
                                app.logStore.append("${result.message}; keeping v${previousState.info.version} update ready.")
                            } else {
                                _updateState.value = UpdateUiState.Error(null, result.message)
                                app.logStore.append("✗ Update check failed: ${result.message}")
                            }
                        }
                    }
                }
            } finally {
                updateCheckInFlight.set(false)
            }
        }
    }

    fun dismissUpdateBanner() {
        if (_updateState.value !is UpdateUiState.Downloading) {
            _updateState.value = UpdateUiState.Idle
        }
    }

    fun downloadAndInstallUpdate(context: Context) {
        val info = when (val state = _updateState.value) {
            is UpdateUiState.Available -> state.info
            is UpdateUiState.Error -> state.info ?: return
            else -> return
        }

        if (!ApkInstaller.canInstallPackages(context)) {
            app.logStore.append("Allow 'Install unknown apps' for TikTok Streak Bot, then tap UPDATE again.")
            runCatching { context.startActivity(ApkInstaller.unknownSourcesSettingsIntent(context)) }
            return
        }

        _updateState.value = UpdateUiState.Downloading(info, 0)
        viewModelScope.launch {
            try {
                app.logStore.append("Downloading update v${info.version}...")
                val apkFile = File(app.cacheDir, "updates/${BuildConfig.ANDROID_ASSET_NAME}")
                withContext(Dispatchers.IO) {
                    UpdateChecker.downloadApk(
                        url = info.downloadUrl,
                        destFile = apkFile,
                        onProgress = { pct ->
                            _updateState.value = UpdateUiState.Downloading(info, pct)
                        }
                    )
                }
                _updateState.value = UpdateUiState.Available(info)
                val launched = ApkInstaller.installApk(app, apkFile)
                if (launched) {
                    app.logStore.append("Opened Android installer for v${info.version}.")
                } else {
                    _updateState.value = UpdateUiState.Error(info, "Could not open installer")
                    app.logStore.append("✗ Could not launch Android APK installer.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: "Download failed"
                _updateState.value = UpdateUiState.Error(info, msg)
                app.logStore.append("✗ Update download failed: $msg")
            }
        }
    }

    companion object {
        private const val AUTO_REFRESH_ATTEMPT_COOLDOWN_MS = 5 * 60 * 1000L
        private const val REFRESH_DEBOUNCE_MS = 3_000L
    }
}
