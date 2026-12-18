package com.tiktokstreakbot.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UpdateCheckerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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

        // Dual-edition flavor isolation: Multi only selects TikTokStreakBot-multi-android.apk, Single only selects TikTokStreakBot-android.apk
        val dualEditionJson = """
            {
              "tag_name": "v1.6.0",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/tag/v1.6.0",
              "assets": [
                {
                  "name": "TikTokStreakBot-android.apk",
                  "browser_download_url": "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v1.6.0/TikTokStreakBot-android.apk"
                },
                {
                  "name": "TikTokStreakBot-multi-android.apk",
                  "browser_download_url": "https://github.com/gaykning-crypto/tiktok-streak-bot/releases/download/v1.6.0/TikTokStreakBot-multi-android.apk"
                }
              ]
            }
        """.trimIndent()

        val singleUpdate = UpdateChecker.parseLatestReleaseJson(
            dualEditionJson,
            currentVersion = "1.5.0",
            expectedAssetName = UpdateChecker.ANDROID_ASSET_NAME
        )
        val multiUpdate = UpdateChecker.parseLatestReleaseJson(
            dualEditionJson,
            currentVersion = "1.5.0",
            expectedAssetName = UpdateChecker.ANDROID_MULTI_ASSET_NAME
        )
        assertTrue(singleUpdate?.downloadUrl?.endsWith("TikTokStreakBot-android.apk") == true)
        assertTrue(multiUpdate?.downloadUrl?.endsWith("TikTokStreakBot-multi-android.apk") == true)
        // Multi returns null if release only has Single APK
        assertNull(
            UpdateChecker.parseLatestReleaseJson(
                validJson,
                currentVersion = "1.2.0",
                expectedAssetName = UpdateChecker.ANDROID_MULTI_ASSET_NAME
            )
        )
    }

    @Test
    fun handlesSemverPrereleaseSuffixesCorrectly() {
        assertEquals(listOf(1, 4, 0), UpdateChecker.parseVersion("1.4.0-rc1"))
        assertEquals(listOf(1, 4, 0), UpdateChecker.parseVersion("v1.4.0-beta.2"))
        assertNull(UpdateChecker.parseVersion("v1.4.0-"))

        assertTrue(UpdateChecker.isNewerVersion("1.4.0-rc1", "v1.4.0"))
        assertTrue(UpdateChecker.isNewerVersion("1.4.0-rc1", "v1.4.1"))
        assertFalse(UpdateChecker.isNewerVersion("1.4.0", "v1.4.0-rc1"))
        assertFalse(UpdateChecker.isNewerVersion("1.4.0-rc1", "v1.4.0-rc2"))
    }

    @Test
    fun validatesDownloadIntegrityAndCleansTempOnInvalidUrl() {
        assertFalse(UpdateChecker.isCompleteDownload(0L, 100L))
        assertFalse(UpdateChecker.isCompleteDownload(0L, -1L))
        assertFalse(UpdateChecker.isCompleteDownload(50L, 100L))
        assertTrue(UpdateChecker.isCompleteDownload(100L, 100L))
        assertTrue(UpdateChecker.isCompleteDownload(1024L, -1L))

        val dest = File(tempFolder.root, "update.apk")
        val tmp = File(tempFolder.root, "update.apk.tmp")
        var threw = false
        try {
            UpdateChecker.downloadApk("https://evil.example.com/update.apk", dest)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        assertFalse(tmp.exists())
        assertFalse(dest.exists())
    }
}
