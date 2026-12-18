package com.tiktokstreakbot.updater

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

data class AppUpdateInfo(
    val version: String,
    val tagName: String,
    val downloadUrl: String,
    val htmlUrl: String
)

sealed class UpdateCheckResult {
    data class Available(val info: AppUpdateInfo) : UpdateCheckResult()
    data object UpToDate : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

object UpdateChecker {

    const val GITHUB_REPO = "gaykning-crypto/tiktok-streak-bot"
    const val RELEASES_API_URL = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"
    const val ANDROID_ASSET_NAME = "TikTokStreakBot-android.apk"
    const val ANDROID_MULTI_ASSET_NAME = "TikTokStreakBot-multi-android.apk"
    private const val MAX_REDIRECTS = 5

    private val TRUSTED_ASSET_HOSTS = setOf(
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    fun parseVersion(raw: String?): List<Int>? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        if (cleaned.isEmpty()) return null
        val dashIdx = cleaned.indexOf('-')
        val core = if (dashIdx >= 0) {
            val suffix = cleaned.substring(dashIdx + 1)
            if (suffix.isEmpty()) return null
            cleaned.substring(0, dashIdx)
        } else {
            cleaned
        }
        if (core.isEmpty()) return null
        val parts = core.split(".")
        if (dashIdx >= 0 && parts.size < 3) return null
        val nums = ArrayList<Int>(parts.size)
        for (part in parts) {
            if (part.isEmpty() || !part.all { it.isDigit() }) return null
            nums.add(part.toIntOrNull() ?: return null)
        }
        return nums
    }

    fun isNewerVersion(current: String?, latest: String?): Boolean {
        val cur = parseVersion(current) ?: return false
        val lat = parseVersion(latest) ?: return false
        val maxLen = maxOf(cur.size, lat.size)
        for (i in 0 until maxLen) {
            val c = if (i < cur.size) cur[i] else 0
            val l = if (i < lat.size) lat[i] else 0
            if (l != c) return l > c
        }
        val curHasPrerelease = current?.trim()?.removePrefix("v")?.removePrefix("V")?.contains('-') == true
        val latHasPrerelease = latest?.trim()?.removePrefix("v")?.removePrefix("V")?.contains('-') == true
        return curHasPrerelease && !latHasPrerelease
    }

    fun isCompleteDownload(downloadedBytes: Long, contentLengthBytes: Long): Boolean {
        return downloadedBytes > 0L && (contentLengthBytes <= 0L || downloadedBytes == contentLengthBytes)
    }

    fun isTrustedDownloadUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        if (!"https".equals(uri.scheme, ignoreCase = true)) return false
        val host = uri.host?.lowercase() ?: return false
        if (host in TRUSTED_ASSET_HOSTS) return true
        if (host == "github.com") {
            val rawPath = uri.rawPath ?: return false
            if (rawPath.contains("..") || (uri.path ?: "").contains("..")) return false
            val normPath = uri.normalize().path?.lowercase() ?: return false
            return normPath.startsWith("/${GITHUB_REPO.lowercase()}/releases/")
        }
        return false
    }

    fun parseLatestReleaseJson(
        jsonText: String,
        currentVersion: String,
        expectedAssetName: String = ANDROID_ASSET_NAME
    ): AppUpdateInfo? {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) {
            return null
        }

        val tagName = root.safeString("tag_name").trim()
        if (!isNewerVersion(currentVersion, tagName)) {
            return null
        }

        val rawHtml = root.safeString("html_url").trim()
        val htmlUrl = if (isTrustedDownloadUrl(rawHtml)) {
            rawHtml
        } else {
            "https://github.com/$GITHUB_REPO/releases/latest"
        }

        val assets = root.optJSONArray("assets") ?: return null
        val targetAsset = expectedAssetName.trim().ifEmpty { ANDROID_ASSET_NAME }
        var apkUrl: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.safeString("name").trim()
            val dl = asset.safeString("browser_download_url").trim()
            if (name.equals(targetAsset, ignoreCase = true) && isTrustedDownloadUrl(dl)) {
                apkUrl = dl
                break
            }
        }
        val finalUrl = apkUrl ?: return null
        val cleanVersion = tagName.removePrefix("v").removePrefix("V")
        return AppUpdateInfo(
            version = cleanVersion,
            tagName = tagName,
            downloadUrl = finalUrl,
            htmlUrl = htmlUrl
        )
    }

    fun checkForUpdate(
        currentVersion: String,
        timeoutMs: Int = 8_000,
        expectedAssetName: String = ANDROID_ASSET_NAME
    ): AppUpdateInfo? {
        return (checkForUpdateResult(currentVersion, timeoutMs, expectedAssetName) as? UpdateCheckResult.Available)?.info
    }

    fun checkForUpdateResult(
        currentVersion: String,
        timeoutMs: Int = 8_000,
        expectedAssetName: String = ANDROID_ASSET_NAME
    ): UpdateCheckResult {
        return try {
            val conn = (URL(RELEASES_API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "TikTokStreakBot-Android/$currentVersion")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    return UpdateCheckResult.Error("GitHub Releases returned HTTP $code")
                }
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                if (runCatching { JSONObject(body) }.isFailure) {
                    return UpdateCheckResult.Error("Invalid response from GitHub Releases")
                }
                val found = parseLatestReleaseJson(body, currentVersion, expectedAssetName)
                if (found != null) UpdateCheckResult.Available(found) else UpdateCheckResult.UpToDate
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            UpdateCheckResult.Error("Could not reach GitHub Releases")
        }
    }

    fun downloadApk(
        url: String,
        destFile: File,
        onProgress: (Int) -> Unit = {},
        timeoutMs: Int = 30_000
    ): File {
        require(isTrustedDownloadUrl(url)) { "Untrusted APK download URL: $url" }
        destFile.parentFile?.mkdirs()
        val tmpFile = File(destFile.parentFile, "${destFile.name}.tmp")
        if (tmpFile.exists()) {
            runCatching { tmpFile.delete() }
        }

        try {
            var currentUrl = url
            var redirects = 0
            while (true) {
                require(isTrustedDownloadUrl(currentUrl)) { "Blocked redirect to untrusted host: $currentUrl" }
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    setRequestProperty("User-Agent", "TikTokStreakBot-Android")
                }
                try {
                    val code = conn.responseCode
                    if (code in setOf(301, 302, 303, 307, 308)) {
                        val location = conn.getHeaderField("Location")
                            ?: error("Redirect missing Location header")
                        if (++redirects > MAX_REDIRECTS) error("Too many redirects while downloading APK")
                        currentUrl = URI(currentUrl).resolve(location).toString()
                        continue
                    }
                    if (code !in 200..299) {
                        error("APK download failed with HTTP $code")
                    }

                    val totalBytes = conn.contentLengthLong
                    var downloaded = 0L
                    var lastPct = -1
                    conn.inputStream.use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                output.write(buffer, 0, read)
                                downloaded += read
                                if (totalBytes > 0L) {
                                    val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        onProgress(pct)
                                    }
                                }
                            }
                            output.fd.sync()
                        }
                    }

                    if (!isCompleteDownload(downloaded, totalBytes)) {
                        if (downloaded <= 0L) {
                            error("Downloaded APK file is empty")
                        } else {
                            error("Incomplete APK download ($downloaded of $totalBytes bytes)")
                        }
                    }
                    if (lastPct < 100) onProgress(100)

                    if (destFile.exists()) destFile.delete()
                    if (!tmpFile.renameTo(destFile)) {
                        tmpFile.copyTo(destFile, overwrite = true)
                        tmpFile.delete()
                    }
                    return destFile
                } finally {
                    conn.disconnect()
                }
            }
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            throw t
        }
    }

    private fun JSONObject.safeString(key: String): String =
        if (isNull(key)) "" else optString(key, "")
}
