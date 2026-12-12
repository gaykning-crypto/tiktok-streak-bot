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
            override fun isOnline(): Boolean = runCatching {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }.getOrDefault(false)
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
