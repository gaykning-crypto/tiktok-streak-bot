package com.tiktokstreakbot.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tiktokstreakbot.BuildConfig
import com.tiktokstreakbot.TikTokStreakApp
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
import java.util.concurrent.atomic.AtomicBoolean

sealed class UpdateUiState {
    data object Idle : UpdateUiState()
    data object Checking : UpdateUiState()
    data object UpToDate : UpdateUiState()
    data class Available(val info: AppUpdateInfo) : UpdateUiState()
    data class Downloading(val info: AppUpdateInfo, val percent: Int) : UpdateUiState()
    data class Error(val info: AppUpdateInfo?, val message: String) : UpdateUiState()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as TikTokStreakApp

    val config: StateFlow<AppConfig> = app.configStore.configFlow
    val logs: StateFlow<List<LogEntry>> = app.logStore.entries
    val authState: StateFlow<AuthState> = app.sessionStore.authState
    val isRunning: StateFlow<Boolean> = app.coordinator.isRunning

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

    val appVersion: String = BuildConfig.VERSION_NAME

    init {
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
                    _todayDate.value = now.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
                    _countdown.value = RolloverCalculator.nextCountdownLabel(
                        app.configStore.getConfig(),
                        now
                    )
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
                    app.sessionStore.refreshAuthState()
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
        app.sessionStore.refreshAuthState()
    }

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
                    UpdateChecker.checkForUpdateResult(currentVersion = appVersion)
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
                app.logStore.append("Downloading TikTokStreakBot v${info.version}...")
                val apkFile = File(app.cacheDir, "updates/TikTokStreakBot-update.apk")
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
