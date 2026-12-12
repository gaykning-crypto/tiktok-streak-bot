package com.tiktokstreakbot.data

import com.tiktokstreakbot.engine.TikTokWebViewEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import kotlin.random.Random

class ConfigStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun createsDefaultConfigWhenMissing() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        val cfg = store.getConfig()
        assertTrue(file.exists())
        assertTrue(cfg.schedule.enabled)
        assertEquals("23:00", cfg.schedule.time)
        assertEquals("00:00", cfg.schedule.rolloverTime)
        assertTrue(cfg.schedule.autoSendOnBoot)
        assertNull(cfg.schedule.lastRolloverDoneDay)
        assertEquals(MessageMode.DEFAULT, cfg.messages.mode)
        assertEquals("🔥", cfg.messages.defaultText)
        assertTrue(cfg.friends.isEmpty())
    }

    @Test
    fun sanitizesDisallowedPhrasesOnLoadAndMerge() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        store.mergeFetchedConversations(
            listOf(
                ConversationSummary("u1", "Alice"),
                ConversationSummary("u2", "Bob started following you"),
                ConversationSummary("u3", "You sent a sticker"),
                ConversationSummary("u4", "   ")
            )
        )

        val friends = store.getConfig().friends
        assertEquals(setOf("u1"), friends.keys)
        assertEquals("Alice", friends["u1"]?.name)

        // Verify load-time sanitization as well
        file.writeText(
            """
            {
              "version": "1.0.0",
              "friends": {
                "selected": {
                  "u1": { "name": "Alice", "enabled": true, "last_sent": null, "streak_count": 2 },
                  "u5": { "name": "Someone liked your video", "enabled": true, "last_sent": null, "streak_count": 0 }
                }
              }
            }
            """.trimIndent(),
            Charsets.UTF_8
        )
        val reloaded = ConfigStore(file).getConfig().friends
        assertEquals(setOf("u1"), reloaded.keys)
        assertNull(reloaded["u1"]?.lastSent)
        assertEquals(2, reloaded["u1"]?.streakCount)
    }

    @Test
    fun emptyFetchDoesNotWipeExistingFriends() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        store.mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")))
        store.setFriendEnabled("u1", true)
        store.mergeFetchedConversations(emptyList())

        val friends = store.getConfig().friends
        assertEquals(1, friends.size)
        assertTrue(friends["u1"]?.enabled == true)
    }

    @Test
    fun partialFetchPreservesEnabledFriendsAndMetadata() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        store.mergeFetchedConversations(
            listOf(
                ConversationSummary("u1", "Alice"),
                ConversationSummary("u2", "Bob")
            )
        )
        store.setFriendEnabled("u1", true)
        store.recordStreakSent("u1", LocalDateTime.of(2026, 12, 11, 23, 0, 5))

        // Partial fetch only sees u2 (renamed) and new u3; u1 is offscreen
        store.mergeFetchedConversations(
            listOf(
                ConversationSummary("u2", "Bobby"),
                ConversationSummary("u3", "Charlie")
            )
        )

        val reloaded = ConfigStore(file).getConfig().friends
        assertEquals(setOf("u1", "u2", "u3"), reloaded.keys)
        assertTrue(reloaded["u1"]?.enabled == true)
        assertEquals(1, reloaded["u1"]?.streakCount)
        assertEquals("2026-12-11T23:00:05", reloaded["u1"]?.lastSent)
        assertEquals("Bobby", reloaded["u2"]?.name)
        assertFalse(reloaded["u3"]?.enabled == true)
    }

    @Test
    fun messageModesRotateAndPersistSequentialIndex() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        assertEquals("🔥", store.getNextMessage())

        store.updateMessages(
            mode = MessageMode.SEQUENTIAL,
            defaultText = "🔥",
            customPool = listOf("Msg 1", "Msg 2")
        )
        assertEquals("Msg 1", store.getNextMessage())
        assertEquals("Msg 2", ConfigStore(file).getNextMessage())
        assertEquals("Msg 1", ConfigStore(file).getNextMessage())

        store.updateMessages(
            mode = MessageMode.RANDOM,
            defaultText = "Fallback",
            customPool = listOf("A", "B")
        )
        val picked = store.getNextMessage(Random(42))
        assertTrue(picked == "A" || picked == "B")
    }

    @Test
    fun tracksPendingStreaksAndTodaySummary() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        store.mergeFetchedConversations(
            listOf(
                ConversationSummary("u1", "Alice"),
                ConversationSummary("u2", "Bob"),
                ConversationSummary("u3", "Charlie")
            )
        )
        store.setFriendEnabled("u1", true)
        store.setFriendEnabled("u2", true)

        assertTrue(store.hasPendingStreaksToday("2026-12-11"))
        assertEquals(Triple(0, 2, 2), store.getTodaySummary("2026-12-11"))

        store.recordStreakSent("u1", LocalDateTime.of(2026, 12, 11, 0, 1, 0))
        assertTrue(store.hasPendingStreaksToday("2026-12-11"))
        assertEquals(Triple(1, 2, 1), store.getTodaySummary("2026-12-11"))

        store.recordStreakSent("u2", LocalDateTime.of(2026, 12, 11, 0, 1, 10))
        assertFalse(store.hasPendingStreaksToday("2026-12-11"))
        assertEquals(Triple(2, 2, 0), store.getTodaySummary("2026-12-11"))
    }

    @Test
    fun validates24HourTimeStrings() {
        assertTrue(ConfigStore.isValidTimeHHMM("00:00"))
        assertTrue(ConfigStore.isValidTimeHHMM("23:59"))
        assertFalse(ConfigStore.isValidTimeHHMM("24:00"))
        assertFalse(ConfigStore.isValidTimeHHMM("9:00"))
        assertFalse(ConfigStore.isValidTimeHHMM("12:60"))
        assertFalse(ConfigStore.isValidTimeHHMM("abc"))
    }

    @Test
    fun recoversFromCorruptJsonFile() {
        val file = File(tempFolder.root, "config.json")
        file.writeText("{corrupt json", Charsets.UTF_8)

        val store = ConfigStore(file)
        val cfg = store.getConfig()

        assertEquals("23:00", cfg.schedule.time)
        assertEquals(MessageMode.DEFAULT, cfg.messages.mode)
        assertTrue(cfg.friends.isEmpty())
    }

    @Test
    fun updatesScheduleAndRolloverDayWhileIgnoringInvalidTimes() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)

        store.updateSchedule(
            enabled = false,
            time = "25:99",
            rolloverTime = "01:30",
            autoSendOnBoot = false
        )
        store.setLastRolloverDoneDay("2026-12-11")

        val reloaded = ConfigStore(file).getConfig().schedule
        assertFalse(reloaded.enabled)
        assertEquals("23:00", reloaded.time)
        assertEquals("01:30", reloaded.rolloverTime)
        assertFalse(reloaded.autoSendOnBoot)
        assertEquals("2026-12-11", reloaded.lastRolloverDoneDay)
    }

    @Test
    fun clampsNegativeStreakCountOnLoad() {
        val file = File(tempFolder.root, "config.json")
        file.writeText(
            """
            {
              "version": "1.0.0",
              "friends": {
                "selected": {
                  "u1": { "name": "Alice", "enabled": true, "last_sent": null, "streak_count": -7 }
                }
              }
            }
            """.trimIndent(),
            Charsets.UTF_8
        )

        val loaded = ConfigStore(file).getConfig().friends["u1"]
        assertEquals(0, loaded?.streakCount)
    }

    @Test
    fun setAllFriendsEnabledTogglesEveryTargetAtomically() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)
        store.mergeFetchedConversations(
            listOf(
                ConversationSummary("u1", "Alice"),
                ConversationSummary("u2", "Bob")
            )
        )

        store.setAllFriendsEnabled(true)
        assertTrue(ConfigStore(file).getConfig().friends.values.all { it.enabled })

        store.setAllFriendsEnabled(false)
        assertTrue(ConfigStore(file).getConfig().friends.values.none { it.enabled })
    }

    @Test
    fun persistsMessagePreviewAndDispatchOutcomeStatus() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)
        store.mergeFetchedConversations(
            listOf(ConversationSummary("u1", "Alice", lastMessagePreview = "Hey there"))
        )
        assertEquals("Hey there", ConfigStore(file).getConfig().friends["u1"]?.lastMessagePreview)

        val tsFail = LocalDateTime.of(2026, 12, 11, 16, 20, 0)
        store.recordDispatchOutcome(
            userId = "u1",
            ok = false,
            isTest = true,
            failureReason = "not sent",
            now = tsFail
        )
        val afterFail = ConfigStore(file).getConfig().friends["u1"]!!
        assertEquals(null, afterFail.lastSent)
        assertEquals(false, afterFail.lastStatusOk)
        assertEquals("2026-12-11", afterFail.lastStatusDate)
        assertTrue(afterFail.lastStatus?.contains("Test failed") == true)

        val tsOk = LocalDateTime.of(2026, 12, 11, 16, 25, 0)
        store.recordDispatchOutcome(
            userId = "u1",
            ok = true,
            isTest = true,
            sentMessage = "🔥",
            now = tsOk
        )
        val afterOk = ConfigStore(file).getConfig().friends["u1"]!!
        assertEquals("2026-12-11T16:25:00", afterOk.lastSent)
        assertEquals(true, afterOk.lastStatusOk)
        assertEquals("✓ Test sent · 16:25", afterOk.lastStatus)
        assertEquals("You: 🔥", afterOk.lastMessagePreview)
    }

    @Test
    fun tracksLastInboxSyncAndEvaluatesAutoRefreshCooldown() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)
        val t0 = LocalDateTime.of(2026, 12, 11, 10, 0, 0)

        // Default is 12h; never synced -> due immediately
        assertEquals(12, store.getConfig().schedule.inboxAutoRefreshHours)
        assertNull(store.getConfig().schedule.lastInboxSync)
        assertTrue(ConfigStore.isInboxSyncDue(store.getConfig(), t0))
        assertEquals("Never synced", ConfigStore.formatLastSyncLabel(null, t0))

        // Syncing conversations records lastInboxSync
        store.mergeFetchedConversations(listOf(ConversationSummary("u1", "Alice")), now = t0)
        val reloaded = ConfigStore(file).getConfig()
        assertEquals("2026-12-11T10:00:00", reloaded.schedule.lastInboxSync)
        assertFalse(ConfigStore.isInboxSyncDue(reloaded, t0.plusHours(11).plusMinutes(59)))
        assertTrue(ConfigStore.isInboxSyncDue(reloaded, t0.plusHours(12)))
        assertEquals("Synced just now", ConfigStore.formatLastSyncLabel(reloaded.schedule.lastInboxSync, t0.plusSeconds(30)))
        assertEquals("Synced 25m ago", ConfigStore.formatLastSyncLabel(reloaded.schedule.lastInboxSync, t0.plusMinutes(25)))
        assertEquals("Synced 10:00", ConfigStore.formatLastSyncLabel(reloaded.schedule.lastInboxSync, t0.plusHours(3)))
        assertEquals("Synced 12-11 10:00", ConfigStore.formatLastSyncLabel(reloaded.schedule.lastInboxSync, t0.plusDays(1)))

        // Disabling auto-refresh (0) never reports due; invalid value normalizes to 12
        store.updateSchedule(true, "23:00", "00:00", true, inboxAutoRefreshHours = 0)
        assertEquals(0, ConfigStore(file).getConfig().schedule.inboxAutoRefreshHours)
        assertFalse(ConfigStore.isInboxSyncDue(store.getConfig(), t0.plusDays(5)))

        store.updateSchedule(true, "23:00", "00:00", true, inboxAutoRefreshHours = 99)
        assertEquals(12, ConfigStore(file).getConfig().schedule.inboxAutoRefreshHours)
    }

    @Test
    fun migratesLegacyFallbackIdToRealConvIdWithoutDuplicatingFriend() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)
        store.mergeFetchedConversations(listOf(ConversationSummary("chat_sillaphat", "Sillaphat")))
        store.setFriendEnabled("chat_sillaphat", true)
        store.recordStreakSent("chat_sillaphat", LocalDateTime.of(2026, 12, 12, 0, 2, 0))

        // Later inbox sync discovers real data-conv-id for the same friend
        store.mergeFetchedConversations(listOf(ConversationSummary("conv_999", "Sillaphat", "🔥")))

        val friends = ConfigStore(file).getConfig().friends
        assertEquals(1, friends.size)
        assertNull(friends["chat_sillaphat"])
        val migrated = friends["conv_999"]!!
        assertEquals("Sillaphat", migrated.name)
        assertTrue(migrated.enabled)
        assertEquals("2026-12-12T00:02:00", migrated.lastSent)
    }

    @Test
    fun handlesUncertainRetryExclusionCoexistingLegacyBackupAndEmptyValidScrape() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)
        val t0 = LocalDateTime.of(2026, 12, 12, 0, 2, 0)
        store.mergeFetchedConversations(
            listOf(
                ConversationSummary("u1", "Alice"),
                ConversationSummary("u2", "Bob")
            ),
            now = t0
        )
        store.setFriendEnabled("u1", true)

        // All-disallowed scrape must NOT wipe disabled friend u2
        store.mergeFetchedConversations(listOf(ConversationSummary("sys1", "System notifications")), now = t0.plusHours(1))
        assertTrue(store.getConfig().friends.containsKey("u2"))

        // Marking u1 uncertain excludes it from retryable pending without marking sent
        store.markSendUncertain("u1", now = t0)
        assertTrue(store.hasPendingStreaksToday("2026-12-12"))
        assertFalse(store.hasRetryablePendingStreaksToday("2026-12-12"))

        // Confirming sent clears uncertain flag and caps streakCount to +1/day
        store.recordDispatchOutcome("u1", ok = true, isTest = false, sentMessage = "🔥", now = t0.plusMinutes(1))
        assertNull(store.getConfig().friends["u1"]?.lastUncertainDate)
        assertEquals(1, store.getConfig().friends["u1"]?.streakCount)
        store.recordDispatchOutcome("u1", ok = true, isTest = true, sentMessage = "🔥", now = t0.plusMinutes(2))
        assertEquals(1, store.getConfig().friends["u1"]?.streakCount)

        // Corrupt primary config.json recovers from .bak automatically
        file.writeText("{broken json", Charsets.UTF_8)
        val recovered = ConfigStore(file).getConfig()
        assertEquals("Alice", recovered.friends["u1"]?.name)
    }

    @Test
    fun persistsHandlesMigratesRenamedSlugByHandleAndSupportsThreeStateUncertainStatus() {
        val file = File(tempFolder.root, "config.json")
        val store = ConfigStore(file)
        val t0 = LocalDateTime.of(2026, 12, 13, 0, 4, 0)

        store.mergeFetchedConversations(
            listOf(ConversationSummary("chat_purins", "PurinS.", "🔥", handle = "@PurinS")),
            now = t0
        )
        store.setFriendEnabled("chat_purins", true)
        store.recordDispatchOutcome(
            userId = "chat_purins",
            ok = false,
            isTest = false,
            failureReason = "unconfirmed",
            uncertain = true,
            now = t0
        )

        val uncertainFriend = ConfigStore(file).getConfig().friends["chat_purins"]!!
        assertEquals("purins", uncertainFriend.handle)
        assertEquals("? Unconfirmed · 00:04", uncertainFriend.lastStatus)
        assertNull(uncertainFriend.lastStatusOk)
        assertEquals("2026-12-13", uncertainFriend.lastUncertainDate)

        // Pass 2 proven non-delivery clears uncertain flag cleanly
        store.clearSendUncertain("chat_purins")
        assertNull(store.getConfig().friends["chat_purins"]?.lastUncertainDate)

        // Friend changes display nickname on TikTok ("PurinS." -> "Purin 🎄"), changing fallback slug
        store.recordStreakSent("chat_purins", now = t0.plusMinutes(1))
        store.mergeFetchedConversations(
            listOf(ConversationSummary("chat_purin", "Purin 🎄", "You: 🔥", handle = "purins")),
            now = t0.plusHours(2)
        )
        val afterRename = ConfigStore(file).getConfig().friends
        assertEquals(1, afterRename.size)
        assertNull(afterRename["chat_purins"])
        val migrated = afterRename["chat_purin"]!!
        assertTrue(migrated.enabled)
        assertEquals("Purin 🎄", migrated.name)
        assertEquals("purins", migrated.handle)
        assertEquals(1, migrated.streakCount)

        // Dynamic timeout scaling & "You: <msg>" preview helper checks
        assertEquals(180_000L, TikTokWebViewEngine.computeDispatchTimeoutMs(2))
        assertEquals(270_000L, TikTokWebViewEngine.computeDispatchTimeoutMs(10))
        assertEquals(330_000L, TikTokWebViewEngine.computeDispatchTimeoutMs(25))
        assertTrue(TikTokWebViewEngine.isExplicitYouSentPreview("You: 🔥", "🔥"))
        assertFalse(TikTokWebViewEngine.isExplicitYouSentPreview("🔥", "🔥"))
    }
}
