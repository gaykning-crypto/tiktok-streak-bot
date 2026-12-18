package com.tiktokstreakbot.scheduler

import com.tiktokstreakbot.data.DispatchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationHelperTest {

    @Test
    fun formatsAllSentWithExactFriendNames() {
        val content = NotificationHelper.formatDispatchSummary(
            DispatchResult(
                sentCount = 2,
                failedCount = 0,
                sentNames = listOf("Sillaphat", "PurinS.")
            )
        )
        assertEquals("✓ Streaks Sent (2/2)", content.title)
        assertEquals("Sent: Sillaphat, PurinS.", content.shortText)
        assertEquals("✓ Sent (2): Sillaphat, PurinS.", content.bigText)
    }

    @Test
    fun formatsAllFailedWithExactFriendNames() {
        val content = NotificationHelper.formatDispatchSummary(
            DispatchResult(
                sentCount = 0,
                failedCount = 2,
                failedNames = listOf("Sillaphat", "PurinS.")
            )
        )
        assertEquals("✗ Streak Send Failed (0/2)", content.title)
        assertEquals("Failed: Sillaphat, PurinS.", content.shortText)
        assertEquals("✗ Failed (2): Sillaphat, PurinS.", content.bigText)
    }

    @Test
    fun formatsAllUnconfirmedDistinctFromDefiniteFailure() {
        val content = NotificationHelper.formatDispatchSummary(
            DispatchResult(
                sentCount = 0,
                failedCount = 1,
                uncertainSendCount = 1,
                uncertainNames = listOf("PurinS.")
            )
        )
        assertEquals("? Streak Unconfirmed (1/1)", content.title)
        assertEquals("Unconfirmed: PurinS. (check chat)", content.shortText)
        assertTrue(content.bigText.contains("? Unconfirmed (1): PurinS."))
        assertTrue(content.bigText.contains("avoid duplicates"))
    }

    @Test
    fun formatsMixedSentAndUnconfirmedClearly() {
        val content = NotificationHelper.formatDispatchSummary(
            DispatchResult(
                sentCount = 1,
                failedCount = 1,
                uncertainSendCount = 1,
                sentNames = listOf("Sillaphat"),
                uncertainNames = listOf("PurinS.")
            )
        )
        assertEquals("Streaks: 1 Sent · 1 Unconfirmed", content.title)
        assertEquals("✓ Sillaphat  |  ? PurinS.", content.shortText)
        assertEquals(
            "✓ Sent (1): Sillaphat\n? Unconfirmed (1): PurinS. (retry skipped)",
            content.bigText
        )
    }

    @Test
    fun formatsMixedSentFailedAndUnconfirmedTogether() {
        val content = NotificationHelper.formatDispatchSummary(
            DispatchResult(
                sentCount = 1,
                failedCount = 2,
                uncertainSendCount = 1,
                sentNames = listOf("Alice"),
                failedNames = listOf("Bob"),
                uncertainNames = listOf("Carol")
            )
        )
        assertEquals("Streaks: 1 Sent · 1 Failed · 1 Unconfirmed", content.title)
        assertEquals("✓ Alice  |  ✗ Bob  |  ? Carol", content.shortText)
        assertEquals(
            "✓ Sent (1): Alice\n✗ Failed (1): Bob\n? Unconfirmed (1): Carol (retry skipped)",
            content.bigText
        )
    }

    @Test
    fun truncatesVeryLongFriendListsCleanly() {
        val names = (1..18).map { "Friend$it" }
        val content = NotificationHelper.formatDispatchSummary(
            DispatchResult(sentCount = 18, sentNames = names)
        )
        assertEquals("✓ Streaks Sent (18/18)", content.title)
        assertTrue(content.shortText.endsWith("+14 more"))
        assertTrue(content.bigText.endsWith("+3 more"))
    }

    @Test
    fun formatsRetriesExhaustedWithPartialSentAndFailedNames() {
        val content = NotificationHelper.formatRetriesExhausted(
            failedNames = listOf("PurinS."),
            sentNames = listOf("Sillaphat"),
            uncertainNames = emptyList()
        )
        assertEquals("✗ Streak Send Failed (1 Sent · 1 Failed)", content.title)
        assertEquals("Failed after 5 retries: PurinS.", content.shortText)
        assertTrue(content.bigText.contains("✓ Sent (1): Sillaphat"))
        assertTrue(content.bigText.contains("✗ Failed (1): PurinS."))
        assertTrue(content.bigText.contains("All 5 retries failed"))
    }

    @Test
    fun fallsBackGracefullyWhenOnlyCountsProvided() {
        val content = NotificationHelper.formatDispatchSummary(
            DispatchResult(sentCount = 2, failedCount = 1)
        )
        assertEquals("Streaks: 2 Sent · 1 Failed", content.title)
        assertEquals("✓ 2 sent  |  ✗ 1 failed", content.shortText)
        assertEquals("✓ Sent (2)\n✗ Failed (1)", content.bigText)
    }

    @Test
    fun formatsMultiAccountFleetSummaryWithPerAccountBreakdowns() {
        val allOk = NotificationHelper.formatMultiDispatchSummary(
            listOf(
                AccountDispatchReport(
                    accountLabel = "Main",
                    result = DispatchResult(sentCount = 2, sentNames = listOf("Sillaphat", "PurinS."))
                ),
                AccountDispatchReport(
                    accountLabel = "Alt",
                    result = DispatchResult(sentCount = 1, sentNames = listOf("Carol"))
                )
            )
        )
        assertEquals("✓ Streaks Sent (3/3 · 2 accts)", allOk.title)
        assertEquals("[Main] ✓2  |  [Alt] ✓1", allOk.shortText)
        assertTrue(allOk.bigText.contains("[Main] ✓ Sent (2): Sillaphat, PurinS."))
        assertTrue(allOk.bigText.contains("[Alt] ✓ Sent (1): Carol"))

        val mixed = NotificationHelper.formatMultiDispatchSummary(
            listOf(
                AccountDispatchReport(
                    accountLabel = "Main",
                    result = DispatchResult(sentCount = 1, sentNames = listOf("Sillaphat"))
                ),
                AccountDispatchReport(
                    accountLabel = "Alt",
                    result = DispatchResult(
                        failedCount = 1,
                        uncertainSendCount = 1,
                        uncertainNames = listOf("PurinS.")
                    )
                )
            )
        )
        assertEquals("Master: 1 Sent · 1 Unconfirmed (2 accts)", mixed.title)
        assertEquals("[Main] ✓1  |  [Alt] ?1", mixed.shortText)
        assertTrue(mixed.bigText.contains("[Alt] ? Unconfirmed (1): PurinS."))
    }
}
