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
}
