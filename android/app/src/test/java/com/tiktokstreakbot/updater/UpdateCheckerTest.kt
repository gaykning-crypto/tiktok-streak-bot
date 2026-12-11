package com.tiktokstreakbot.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun parsesAndComparesSemverCorrectly() {
        assertEquals(listOf(1, 2, 0), UpdateChecker.parseVersion("v1.2.0"))
        assertEquals(listOf(1, 10, 3), UpdateChecker.parseVersion("1.10.3"))
        assertNull(UpdateChecker.parseVersion(""))
        assertNull(UpdateChecker.parseVersion("v1.2-beta"))

        assertTrue(UpdateChecker.isNewerVersion("1.1.0", "v1.2.0"))
        assertTrue(UpdateChecker.isNewerVersion("1.2.0", "1.10.0"))
        assertFalse(UpdateChecker.isNewerVersion("1.2.0", "v1.2.0"))
        assertFalse(UpdateChecker.isNewerVersion("1.3.0", "v1.2.9"))
        assertFalse(UpdateChecker.isNewerVersion("1.2.0", "bad"))
    }

    @Test
    fun validatesTrustedGitHubDownloadHostsOnly() {
        assertTrue(
            UpdateChecker.isTrustedDownloadUrl(
                "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v1.2.0/TikTokStreakBot-android.apk"
            )
        )
        assertTrue(
            UpdateChecker.isTrustedDownloadUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/12345"
            )
        )
        assertTrue(
            UpdateChecker.isTrustedDownloadUrl(
                "https://release-assets.githubusercontent.com/github-production-release-asset/999"
            )
        )
        assertFalse(
            UpdateChecker.isTrustedDownloadUrl(
                "http://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v1.2.0/TikTokStreakBot-android.apk"
            )
        )
        assertFalse(
            UpdateChecker.isTrustedDownloadUrl(
                "https://github.com/other-user/other-repo/releases/download/v1.2.0/TikTokStreakBot-android.apk"
            )
        )
        assertFalse(
            UpdateChecker.isTrustedDownloadUrl(
                "https://github.com/gaykning-crypto/tiktok-streak-bot/../other-user/other-repo/releases/download/v1.2.0/TikTokStreakBot-android.apk"
            )
        )
        assertFalse(
            UpdateChecker.isTrustedDownloadUrl("https://evil.example.com/TikTokStreakBot-android.apk")
        )
    }

    @Test
    fun parsesLatestReleaseJsonAndFiltersInvalidReleases() {
        val validJson = """
            {
              "tag_name": "v1.3.0",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/tag/v1.3.0",
              "assets": [
                {
                  "name": "TikTokStreakBot-windows.zip",
                  "browser_download_url": "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v1.3.0/TikTokStreakBot-windows.zip"
                },
                {
                  "name": "TikTokStreakBot-android.apk",
                  "browser_download_url": "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v1.3.0/TikTokStreakBot-android.apk"
                }
              ]
            }
        """.trimIndent()

        val info = UpdateChecker.parseLatestReleaseJson(validJson, currentVersion = "1.2.0")
        assertNotNull(info)
        assertEquals("1.3.0", info?.version)
        assertEquals("v1.3.0", info?.tagName)
        assertTrue(info?.downloadUrl?.endsWith("TikTokStreakBot-android.apk") == true)

        // Same version returns null
        assertNull(UpdateChecker.parseLatestReleaseJson(validJson, currentVersion = "1.3.0"))

        // Draft and prerelease ignored
        assertNull(
            UpdateChecker.parseLatestReleaseJson(validJson.replace("\"draft\": false", "\"draft\": true"), "1.0.0")
        )
        assertNull(
            UpdateChecker.parseLatestReleaseJson(validJson.replace("\"prerelease\": false", "\"prerelease\": true"), "1.0.0")
        )

        // Untrusted asset URL rejected
        val evilAssetJson = validJson.replace(
            "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v1.3.0/TikTokStreakBot-android.apk",
            "https://evil.example.com/TikTokStreakBot-android.apk"
        )
        assertNull(UpdateChecker.parseLatestReleaseJson(evilAssetJson, "1.0.0"))

        // Missing APK asset returns null
        val windowsOnlyJson = """
            {
              "tag_name": "v1.3.0",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "TikTokStreakBot-windows.zip",
                  "browser_download_url": "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v1.3.0/TikTokStreakBot-windows.zip"
                }
              ]
            }
        """.trimIndent()
        assertNull(UpdateChecker.parseLatestReleaseJson(windowsOnlyJson, "1.0.0"))

        // JSON null fields handled safely
        val nullFieldsJson = """{"tag_name":null,"draft":false,"prerelease":false,"assets":null}"""
        assertNull(UpdateChecker.parseLatestReleaseJson(nullFieldsJson, "1.0.0"))
    }
}
