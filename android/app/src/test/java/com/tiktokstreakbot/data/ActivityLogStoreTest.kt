package com.tiktokstreakbot.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime

class ActivityLogStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun persistsAndCapsEntriesAtMaxEntries() {
        val file = File(tempFolder.root, "activity_log.json")
        val store = ActivityLogStore(file, maxEntries = 3)
        val base = LocalDateTime.of(2026, 12, 11, 10, 0, 0)

        store.append("one", base)
        store.append("two", base.plusSeconds(1))
        store.append("three", base.plusSeconds(2))
        store.append("four", base.plusSeconds(3))

        val reloaded = ActivityLogStore(file, maxEntries = 3).entries.value
        assertEquals(3, reloaded.size)
        assertEquals(listOf("two", "three", "four"), reloaded.map { it.message })
    }

    @Test
    fun formatsTimestampAndClearsPersistedEntries() {
        val file = File(tempFolder.root, "activity_log.json")
        val store = ActivityLogStore(file, maxEntries = 10)
        store.append("hello", LocalDateTime.of(2026, 12, 11, 10, 5, 9))

        assertEquals(1, store.entries.value.size)
        assertEquals("12-11 10:05:09", store.entries.value.first().timestamp)
        assertEquals("hello", store.entries.value.first().message)

        store.clear()
        assertTrue(store.entries.value.isEmpty())
        assertTrue(ActivityLogStore(file, maxEntries = 10).entries.value.isEmpty())
    }

    @Test
    fun formatsRecentLogsWithinDiscordCharacterLimit() {
        val shortEntries = listOf(
            LogEntry("12-25 00:00:01", "Starting streak dispatch..."),
            LogEntry("12-25 00:00:05", "✓ Sent streak to Sillaphat")
        )
        val shortClip = ActivityLogStore.formatRecentForClipboard(shortEntries)
        assertEquals(
            "[12-25 00:00:01] Starting streak dispatch...\n[12-25 00:00:05] ✓ Sent streak to Sillaphat",
            shortClip
        )

        val manyEntries = (1..120).map { idx ->
            LogEntry("12-25 00:00:${idx.toString().padStart(2, '0')}", "Log line #$idx with detailed status message for testing Discord limit")
        }
        val capped = ActivityLogStore.formatRecentForClipboard(manyEntries)
        assertTrue("Expected <= 1850 chars, got ${capped.length}", capped.length <= ActivityLogStore.DISCORD_SAFE_CLIPBOARD_MAX_CHARS)
        assertTrue(capped.startsWith("... (latest "))
        assertTrue(capped.contains("Log line #120"))
        assertTrue(!capped.contains("Log line #1 "))
    }
}
