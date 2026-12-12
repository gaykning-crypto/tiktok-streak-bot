package com.tiktokstreakbot.data

enum class MessageMode(val key: String) {
    DEFAULT("default"),
    RANDOM("random"),
    SEQUENTIAL("sequential");

    companion object {
        fun fromKey(key: String?): MessageMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}

enum class AuthState {
    CONNECTED,
    DISCONNECTED,
    SESSION_EXPIRED
}

data class ScheduleConfig(
    val enabled: Boolean = true,
    val time: String = "23:00",
    val rolloverTime: String = "00:00",
    val autoSendOnBoot: Boolean = true,
    val lastRolloverDoneDay: String? = null,
    val inboxAutoRefreshHours: Int = 12,
    val lastInboxSync: String? = null
)

data class MessagesConfig(
    val mode: MessageMode = MessageMode.DEFAULT,
    val defaultText: String = "🔥",
    val customPool: List<String> = DEFAULT_POOL,
    val sequentialIndex: Int = 0
) {
    companion object {
        val DEFAULT_POOL = listOf("🔥", "Streak! ⏰", "Daily check-in 👋", "🔥🔥🔥")
    }
}

data class FriendTarget(
    val id: String,
    val name: String,
    val enabled: Boolean = false,
    val lastSent: String? = null,
    val streakCount: Int = 0,
    val lastMessagePreview: String? = null,
    val lastStatus: String? = null,
    val lastStatusOk: Boolean? = null,
    val lastStatusDate: String? = null,
    val lastUncertainDate: String? = null,
    val handle: String? = null
)

data class ConversationSummary(
    val id: String,
    val name: String,
    val lastMessagePreview: String? = null,
    val handle: String? = null
)

data class AppConfig(
    val version: String = "1.0.0",
    val schedule: ScheduleConfig = ScheduleConfig(),
    val messages: MessagesConfig = MessagesConfig(),
    val friends: Map<String, FriendTarget> = emptyMap()
)

data class LogEntry(
    val timestamp: String,
    val message: String,
    val id: Long = 0L
)

data class DispatchResult(
    val sentCount: Int = 0,
    val failedCount: Int = 0,
    val skippedCount: Int = 0,
    val uncertainSendCount: Int = 0,
    val sessionExpired: Boolean = false,
    val networkError: Boolean = false,
    val sentNames: List<String> = emptyList(),
    val failedNames: List<String> = emptyList(),
    val uncertainNames: List<String> = emptyList()
)

sealed class FetchResult {
    data class Success(val conversations: List<ConversationSummary>) : FetchResult()
    data object SessionExpired : FetchResult()
    data class Error(val message: String) : FetchResult()
}
