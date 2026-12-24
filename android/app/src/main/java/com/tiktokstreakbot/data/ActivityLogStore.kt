package com.tiktokstreakbot.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

class ActivityLogStore(
    private val logFile: File,
    private val maxEntries: Int = 500
) {
    private val lock = Any()
    private val nextId = AtomicLong(1L)
    private val timeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    init {
        load()
    }

    private fun load() = synchronized(lock) {
        if (!logFile.exists()) {
            _entries.value = emptyList()
            return
        }
        val list = try {
            val arr = JSONArray(logFile.readText(Charsets.UTF_8))
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                LogEntry(
                    timestamp = obj.optString("timestamp", ""),
                    message = obj.optString("message", ""),
                    id = nextId.getAndIncrement()
                )
            }.takeLast(maxEntries)
        } catch (_: Exception) {
            emptyList()
        }
        _entries.value = list
    }

    fun append(message: String, now: LocalDateTime = LocalDateTime.now()) = synchronized(lock) {
        val entry = LogEntry(
            timestamp = now.format(timeFormatter),
            message = message,
            id = nextId.getAndIncrement()
        )
        val updated = (_entries.value + entry).takeLast(maxEntries)
        _entries.value = updated
        persistUnlocked(updated)
    }

    fun clear() = synchronized(lock) {
        _entries.value = emptyList()
        persistUnlocked(emptyList())
    }

    private fun persistUnlocked(list: List<LogEntry>) {
        runCatching {
            logFile.parentFile?.mkdirs()
            val arr = JSONArray()
            for (item in list) {
                arr.put(
                    JSONObject().apply {
                        put("timestamp", item.timestamp)
                        put("message", item.message)
                    }
                )
            }
            val payload = arr.toString()
            val tmp = File(logFile.parentFile, "${logFile.name}.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(logFile)) {
                logFile.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    companion object {
        const val DISCORD_SAFE_CLIPBOARD_MAX_CHARS = 1850

        fun formatRecentForClipboard(
            entries: List<LogEntry>,
            maxChars: Int = DISCORD_SAFE_CLIPBOARD_MAX_CHARS
        ): String {
            if (entries.isEmpty() || maxChars <= 0) return ""
            val formatted = entries.map { "[${it.timestamp}] ${it.message}" }
            val full = formatted.joinToString("\n")
            if (full.length <= maxChars) return full

            val headerBudget = 44 // e.g. "... (latest 999 of 999 lines)\n"
            val bodyBudget = (maxChars - headerBudget).coerceAtLeast(120)
            val chosenReversed = ArrayList<String>()
            var used = 0
            for (i in formatted.lastIndex downTo 0) {
                val line = formatted[i]
                val extra = if (chosenReversed.isEmpty()) line.length else line.length + 1
                if (chosenReversed.isNotEmpty() && used + extra > bodyBudget) break
                if (chosenReversed.isEmpty() && line.length > bodyBudget) {
                    chosenReversed.add(line.takeLast(bodyBudget))
                    break
                }
                chosenReversed.add(line)
                used += extra
            }
            val selected = chosenReversed.asReversed()
            val prefix = "... (latest ${selected.size} of ${formatted.size} lines)\n"
            val result = prefix + selected.joinToString("\n")
            return if (result.length <= maxChars) result else result.takeLast(maxChars)
        }
    }
}
