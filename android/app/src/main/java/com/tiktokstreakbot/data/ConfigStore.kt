package com.tiktokstreakbot.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random

class ConfigStore(private val configFile: File) {

    private val lock = Any()
    private val _configFlow = MutableStateFlow(AppConfig())
    val configFlow: StateFlow<AppConfig> = _configFlow.asStateFlow()

    init {
        load()
    }

    fun getConfig(): AppConfig = synchronized(lock) { _configFlow.value }

    fun load(): AppConfig = synchronized(lock) {
        if (!configFile.exists()) {
            val fresh = AppConfig()
            _configFlow.value = fresh
            saveUnlocked(fresh)
            return fresh
        }
        val parsed = try {
            parseJson(JSONObject(configFile.readText(Charsets.UTF_8)))
        } catch (_: Exception) {
            val fresh = AppConfig()
            saveUnlocked(fresh)
            fresh
        }
        val sanitizedFriends = parsed.friends.filterValues { !isDisallowedName(it.name) }
        val result = if (sanitizedFriends.size != parsed.friends.size) {
            parsed.copy(friends = sanitizedFriends).also { saveUnlocked(it) }
        } else {
            parsed
        }
        _configFlow.value = result
        result
    }

    fun updateSchedule(
        enabled: Boolean,
        time: String,
        rolloverTime: String,
        autoSendOnBoot: Boolean,
        inboxAutoRefreshHours: Int = _configFlow.value.schedule.inboxAutoRefreshHours
    ) = synchronized(lock) {
        val current = _configFlow.value
        val validTime = if (isValidTimeHHMM(time)) time.trim() else current.schedule.time
        val validRollover = if (isValidTimeHHMM(rolloverTime)) rolloverTime.trim() else current.schedule.rolloverTime
        val validRefreshHours = normalizeAutoRefreshHours(inboxAutoRefreshHours)
        val updated = current.copy(
            schedule = current.schedule.copy(
                enabled = enabled,
                time = validTime,
                rolloverTime = validRollover,
                autoSendOnBoot = autoSendOnBoot,
                inboxAutoRefreshHours = validRefreshHours
            )
        )
        commitUnlocked(updated)
    }

    fun setLastRolloverDoneDay(day: String?) = synchronized(lock) {
        val current = _configFlow.value
        commitUnlocked(
            current.copy(schedule = current.schedule.copy(lastRolloverDoneDay = day))
        )
    }

    fun updateMessages(
        mode: MessageMode,
        defaultText: String,
        customPool: List<String>
    ) = synchronized(lock) {
        val current = _configFlow.value
        val cleanDefault = defaultText.trim().ifEmpty { "🔥" }
        val cleanPool = customPool.map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { listOf(cleanDefault) }
        val updated = current.copy(
            messages = current.messages.copy(
                mode = mode,
                defaultText = cleanDefault,
                customPool = cleanPool,
                sequentialIndex = current.messages.sequentialIndex.coerceAtLeast(0) % cleanPool.size
            )
        )
        commitUnlocked(updated)
    }

    fun getNextMessage(random: Random = Random.Default): String = synchronized(lock) {
        val current = _configFlow.value
        val msgCfg = current.messages
        return when (msgCfg.mode) {
            MessageMode.DEFAULT -> msgCfg.defaultText.ifBlank { "🔥" }
            MessageMode.RANDOM -> {
                val pool = msgCfg.customPool.filter { it.isNotBlank() }
                if (pool.isEmpty()) msgCfg.defaultText.ifBlank { "🔥" }
                else pool[random.nextInt(pool.size)]
            }
            MessageMode.SEQUENTIAL -> {
                val pool = msgCfg.customPool.filter { it.isNotBlank() }
                if (pool.isEmpty()) return msgCfg.defaultText.ifBlank { "🔥" }
                val idx = msgCfg.sequentialIndex.coerceAtLeast(0) % pool.size
                val selected = pool[idx]
                val nextIdx = (idx + 1) % pool.size
                commitUnlocked(
                    current.copy(messages = msgCfg.copy(sequentialIndex = nextIdx))
                )
                selected
            }
        }
    }

    fun mergeFetchedConversations(
        conversations: List<ConversationSummary>,
        now: LocalDateTime = LocalDateTime.now()
    ) = synchronized(lock) {
        if (conversations.isEmpty()) return
        val current = _configFlow.value
        val existing = current.friends
        val merged = LinkedHashMap<String, FriendTarget>()

        // Preserve existing enabled friends even if omitted from a partial scrape
        for ((uid, info) in existing) {
            if (info.enabled && !isDisallowedName(info.name)) {
                merged[uid] = info
            }
        }

        for (conv in conversations) {
            val cleanName = conv.name.trim()
            if (conv.id.isBlank() || isDisallowedName(cleanName)) continue
            val cleanPreview = conv.lastMessagePreview?.trim()?.ifEmpty { null }
            var prev = existing[conv.id]
            if (prev == null) {
                // Migrate legacy fallback ID (chat_* / contact_*) with identical name so one friend is never duplicated
                val legacyEntry = merged.entries.firstOrNull { (oldId, oldTarget) ->
                    oldId != conv.id &&
                        (oldId.startsWith("chat_") || oldId.startsWith("contact_")) &&
                        oldTarget.name.trim().equals(cleanName, ignoreCase = true)
                }
                if (legacyEntry != null) {
                    prev = legacyEntry.value
                    merged.remove(legacyEntry.key)
                }
            }
            merged[conv.id] = if (prev != null) {
                prev.copy(
                    id = conv.id,
                    name = cleanName,
                    lastMessagePreview = cleanPreview ?: prev.lastMessagePreview
                )
            } else {
                FriendTarget(
                    id = conv.id,
                    name = cleanName,
                    enabled = false,
                    lastMessagePreview = cleanPreview
                )
            }
        }

        if (merged.isNotEmpty()) {
            val syncedAt = now.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
            commitUnlocked(
                current.copy(
                    schedule = current.schedule.copy(lastInboxSync = syncedAt),
                    friends = merged
                )
            )
        }
    }

    fun setFriendEnabled(userId: String, enabled: Boolean) = synchronized(lock) {
        val current = _configFlow.value
        val existing = current.friends[userId] ?: return
        val updatedFriends = LinkedHashMap(current.friends)
        updatedFriends[userId] = existing.copy(enabled = enabled)
        commitUnlocked(current.copy(friends = updatedFriends))
    }

    fun setAllFriendsEnabled(enabled: Boolean) = synchronized(lock) {
        val current = _configFlow.value
        if (current.friends.isEmpty()) return
        val updatedFriends = LinkedHashMap<String, FriendTarget>(current.friends.size)
        for ((uid, target) in current.friends) {
            updatedFriends[uid] = target.copy(enabled = enabled)
        }
        commitUnlocked(current.copy(friends = updatedFriends))
    }

    fun recordStreakSent(userId: String, now: LocalDateTime = LocalDateTime.now()) = synchronized(lock) {
        val current = _configFlow.value
        val existing = current.friends[userId] ?: return
        val hhmm = now.format(DateTimeFormatter.ofPattern("HH:mm"))
        val today = now.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val updatedFriends = LinkedHashMap(current.friends)
        updatedFriends[userId] = existing.copy(
            lastSent = now.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
            streakCount = existing.streakCount + 1,
            lastStatus = "✓ Sent · $hhmm",
            lastStatusOk = true,
            lastStatusDate = today
        )
        commitUnlocked(current.copy(friends = updatedFriends))
    }

    fun recordDispatchOutcome(
        userId: String,
        ok: Boolean,
        isTest: Boolean,
        sentMessage: String = "",
        failureReason: String = "",
        now: LocalDateTime = LocalDateTime.now()
    ) = synchronized(lock) {
        val current = _configFlow.value
        val existing = current.friends[userId] ?: return
        val hhmm = now.format(DateTimeFormatter.ofPattern("HH:mm"))
        val today = now.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val updatedFriends = LinkedHashMap(current.friends)
        updatedFriends[userId] = if (ok) {
            val label = if (isTest) "✓ Test sent · $hhmm" else "✓ Sent · $hhmm"
            val preview = sentMessage.trim().takeIf { it.isNotEmpty() }?.let { "You: $it" }
                ?: existing.lastMessagePreview
            existing.copy(
                lastSent = now.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                streakCount = existing.streakCount + 1,
                lastMessagePreview = preview,
                lastStatus = label,
                lastStatusOk = true,
                lastStatusDate = today
            )
        } else {
            val reasonPart = failureReason.trim().takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""
            val label = if (isTest) "✗ Test failed · $hhmm$reasonPart" else "✗ Failed · $hhmm$reasonPart"
            existing.copy(
                lastStatus = label,
                lastStatusOk = false,
                lastStatusDate = today
            )
        }
        commitUnlocked(current.copy(friends = updatedFriends))
    }

    fun hasPendingStreaksToday(todayDateStr: String): Boolean = synchronized(lock) {
        _configFlow.value.friends.values.any { target ->
            target.enabled && !(target.lastSent ?: "").startsWith(todayDateStr)
        }
    }

    fun getTodaySummary(todayDateStr: String): Triple<Int, Int, Int> = synchronized(lock) {
        val enabled = _configFlow.value.friends.values.filter { it.enabled }
        val sent = enabled.count { (it.lastSent ?: "").startsWith(todayDateStr) }
        val pending = enabled.size - sent
        Triple(sent, enabled.size, pending)
    }

    private fun commitUnlocked(updated: AppConfig) {
        _configFlow.value = updated
        saveUnlocked(updated)
    }

    private fun saveUnlocked(config: AppConfig) {
        configFile.parentFile?.mkdirs()
        val payload = toJson(config).toString(2)
        val tmpFile = File(configFile.parentFile, "${configFile.name}.tmp")
        tmpFile.writeText(payload, Charsets.UTF_8)
        if (!tmpFile.renameTo(configFile)) {
            configFile.writeText(payload, Charsets.UTF_8)
            tmpFile.delete()
        }
    }

    private fun parseJson(root: JSONObject): AppConfig {
        val scheduleObj = root.optJSONObject("schedule") ?: JSONObject()
        val schedule = ScheduleConfig(
            enabled = scheduleObj.optBoolean("enabled", true),
            time = scheduleObj.optNullableString("time")?.takeIf(::isValidTimeHHMM) ?: "23:00",
            rolloverTime = scheduleObj.optNullableString("rollover_time")?.takeIf(::isValidTimeHHMM) ?: "00:00",
            autoSendOnBoot = scheduleObj.optBoolean("auto_send_on_boot", true),
            lastRolloverDoneDay = scheduleObj.optNullableString("last_rollover_done_day"),
            inboxAutoRefreshHours = normalizeAutoRefreshHours(scheduleObj.optInt("inbox_auto_refresh_hours", 12)),
            lastInboxSync = scheduleObj.optNullableString("last_inbox_sync")
        )

        val msgObj = root.optJSONObject("messages") ?: JSONObject()
        val poolArr = msgObj.optJSONArray("custom_pool")
        val pool = if (poolArr != null && poolArr.length() > 0) {
            (0 until poolArr.length()).mapNotNull { idx ->
                if (poolArr.isNull(idx)) null
                else poolArr.optString(idx, "").trim().ifEmpty { null }
            }.ifEmpty { MessagesConfig.DEFAULT_POOL }
        } else {
            MessagesConfig.DEFAULT_POOL
        }
        val messages = MessagesConfig(
            mode = MessageMode.fromKey(msgObj.optNullableString("mode") ?: "default"),
            defaultText = msgObj.optNullableString("default_text") ?: "🔥",
            customPool = pool,
            sequentialIndex = msgObj.optInt("sequential_index", 0).coerceAtLeast(0)
        )

        val friendsRoot = root.optJSONObject("friends") ?: JSONObject()
        val selectedObj = friendsRoot.optJSONObject("selected") ?: JSONObject()
        val friends = LinkedHashMap<String, FriendTarget>()
        val keys = selectedObj.keys()
        while (keys.hasNext()) {
            val uid = keys.next()
            val item = selectedObj.optJSONObject(uid) ?: continue
            val rawName = if (item.isNull("name")) uid else item.optString("name", uid)
            friends[uid] = FriendTarget(
                id = uid,
                name = rawName.trim(),
                enabled = item.optBoolean("enabled", false),
                lastSent = item.optNullableString("last_sent"),
                streakCount = item.optInt("streak_count", 0).coerceAtLeast(0),
                lastMessagePreview = item.optNullableString("last_message_preview"),
                lastStatus = item.optNullableString("last_status"),
                lastStatusOk = if (item.has("last_status_ok") && !item.isNull("last_status_ok")) {
                    item.optBoolean("last_status_ok")
                } else {
                    null
                },
                lastStatusDate = item.optNullableString("last_status_date")
            )
        }

        return AppConfig(
            version = root.optNullableString("version") ?: "1.0.0",
            schedule = schedule,
            messages = messages,
            friends = friends
        )
    }

    private fun JSONObject.optNullableString(key: String): String? =
        if (isNull(key)) null else optString(key, "").ifBlank { null }

    private fun toJson(config: AppConfig): JSONObject {
        val scheduleObj = JSONObject().apply {
            put("enabled", config.schedule.enabled)
            put("time", config.schedule.time)
            put("rollover_time", config.schedule.rolloverTime)
            put("auto_send_on_boot", config.schedule.autoSendOnBoot)
            put("last_rollover_done_day", config.schedule.lastRolloverDoneDay ?: JSONObject.NULL)
            put("inbox_auto_refresh_hours", normalizeAutoRefreshHours(config.schedule.inboxAutoRefreshHours))
            put("last_inbox_sync", config.schedule.lastInboxSync ?: JSONObject.NULL)
        }

        val poolArr = JSONArray().apply {
            config.messages.customPool.forEach { put(it) }
        }
        val messagesObj = JSONObject().apply {
            put("mode", config.messages.mode.key)
            put("default_text", config.messages.defaultText)
            put("custom_pool", poolArr)
            put("sequential_index", config.messages.sequentialIndex)
        }

        val selectedObj = JSONObject()
        for ((uid, friend) in config.friends) {
            selectedObj.put(
                uid,
                JSONObject().apply {
                    put("name", friend.name)
                    put("enabled", friend.enabled)
                    put("last_sent", friend.lastSent ?: JSONObject.NULL)
                    put("streak_count", friend.streakCount)
                    put("last_message_preview", friend.lastMessagePreview ?: JSONObject.NULL)
                    put("last_status", friend.lastStatus ?: JSONObject.NULL)
                    put("last_status_ok", friend.lastStatusOk ?: JSONObject.NULL)
                    put("last_status_date", friend.lastStatusDate ?: JSONObject.NULL)
                }
            )
        }
        val friendsObj = JSONObject().apply {
            put("selected", selectedObj)
        }

        return JSONObject().apply {
            put("version", config.version)
            put("schedule", scheduleObj)
            put("messages", messagesObj)
            put("friends", friendsObj)
        }
    }

    companion object {
        private val TIME_REGEX = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

        val DISALLOWED_PHRASES = listOf(
            "started following you",
            "liked your video",
            "mentioned you",
            "commented on",
            "system notifications",
            "you shared a video",
            "shared a video",
            "deleted a message",
            "sent a sticker",
            "you sent a sticker",
            "sent a photo",
            "sent an audio",
            "this message type isn’t supported",
            "this message type isn't supported",
            "download tiktok app to view this message",
            "left the group",
            "damn it worked"
        )

        fun isDisallowedName(name: String): Boolean {
            val trimmed = name.trim()
            if (trimmed.isEmpty()) return true
            val lower = trimmed.lowercase()
            return DISALLOWED_PHRASES.any { lower.contains(it) }
        }

        fun isValidTimeHHMM(value: String): Boolean = TIME_REGEX.matches(value.trim())

        val AUTO_REFRESH_HOUR_OPTIONS = listOf(0, 6, 12, 24)

        fun normalizeAutoRefreshHours(hours: Int): Int =
            if (hours in AUTO_REFRESH_HOUR_OPTIONS) hours else 12

        fun isInboxSyncDue(
            config: AppConfig,
            now: LocalDateTime = LocalDateTime.now()
        ): Boolean {
            val hours = normalizeAutoRefreshHours(config.schedule.inboxAutoRefreshHours)
            if (hours <= 0) return false
            val lastRaw = config.schedule.lastInboxSync?.trim()
            if (lastRaw.isNullOrEmpty()) return true
            val last = runCatching { LocalDateTime.parse(lastRaw) }.getOrNull() ?: return true
            return !now.isBefore(last.plusHours(hours.toLong()))
        }

        fun formatLastSyncLabel(
            lastInboxSync: String?,
            now: LocalDateTime = LocalDateTime.now()
        ): String {
            val raw = lastInboxSync?.trim()
            if (raw.isNullOrEmpty()) return "Never synced"
            val parsed = runCatching { LocalDateTime.parse(raw) }.getOrNull() ?: return "Never synced"
            val mins = Duration.between(parsed, now).toMinutes()
            return when {
                mins in 0..1 -> "Synced just now"
                mins in 2..59 -> "Synced ${mins}m ago"
                parsed.toLocalDate() == now.toLocalDate() ->
                    "Synced ${parsed.format(DateTimeFormatter.ofPattern("HH:mm"))}"
                else -> "Synced ${parsed.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))}"
            }
        }
    }
}
