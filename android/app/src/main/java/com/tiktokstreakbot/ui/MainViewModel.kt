package com.tiktokstreakbot.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tiktokstreakbot.TikTokStreakApp
import com.tiktokstreakbot.data.AppConfig
import com.tiktokstreakbot.data.AuthState
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.LogEntry
import com.tiktokstreakbot.data.MessageMode
import com.tiktokstreakbot.scheduler.DispatchForegroundService
import com.tiktokstreakbot.scheduler.RolloverCalculator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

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

    init {
        startCountdownLoop()
        startAuthSyncLoop()
    }

    private fun startCountdownLoop() {
        viewModelScope.launch {
            while (true) {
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

    fun refreshAuthNow() {
        app.sessionStore.refreshAuthState()
    }

    fun logout() {
        app.sessionStore.clearSession()
        app.logStore.append("Disconnected TikTok session.")
    }

    fun runNow() {
        DispatchForegroundService.startForceDispatch(app)
    }

    fun refreshInbox() {
        DispatchForegroundService.startRefreshInbox(app)
    }

    fun toggleFriend(userId: String, enabled: Boolean) {
        app.configStore.setFriendEnabled(userId, enabled)
    }

    fun sendTest(userId: String, name: String) {
        val msg = app.configStore.getConfig().messages.defaultText.ifBlank { "🔥" }
        DispatchForegroundService.startSendTest(app, userId, name, msg)
    }

    fun clearLogs() {
        app.logStore.clear()
    }

    fun saveScheduleAndMessages(
        enabled: Boolean,
        dailyTime: String,
        rolloverTime: String,
        autoSendOnBoot: Boolean,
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

        val pool = poolText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        app.configStore.updateSchedule(
            enabled = enabled,
            time = cleanDaily,
            rolloverTime = cleanRollover,
            autoSendOnBoot = autoSendOnBoot
        )
        app.configStore.updateMessages(
            mode = mode,
            defaultText = defaultText,
            customPool = pool
        )
        app.alarmScheduler.rescheduleAll(app.configStore.getConfig())
        app.logStore.append("Saved schedule (Daily $cleanDaily, Reset $cleanRollover, enabled=$enabled).")
        _saveFeedback.value = "Saved! Alarms updated."
    }

    fun clearSaveFeedback() {
        _saveFeedback.value = null
    }
}
