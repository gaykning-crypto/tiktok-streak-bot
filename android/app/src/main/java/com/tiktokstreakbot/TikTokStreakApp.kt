package com.tiktokstreakbot

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.tiktokstreakbot.data.ActivityLogStore
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.SessionStore
import com.tiktokstreakbot.engine.TikTokWebViewEngine
import com.tiktokstreakbot.scheduler.ConnectivityPort
import com.tiktokstreakbot.scheduler.DispatchCoordinator
import com.tiktokstreakbot.scheduler.NotificationHelper
import com.tiktokstreakbot.scheduler.StreakAlarmScheduler
import java.io.File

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

        runCatching { alarmScheduler.rescheduleAll(configStore.getConfig()) }
    }
}
