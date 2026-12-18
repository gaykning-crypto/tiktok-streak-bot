package com.tiktokstreakbot.data

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

class MultiProfileUnsupportedException(message: String) : IllegalStateException(message)

object WebViewProfileSupport {

    fun isOnMainThread(): Boolean =
        runCatching {
            val main = Looper.getMainLooper()
            main != null && Looper.myLooper() == main
        }.getOrDefault(false)

    fun runOnMainThread(block: () -> Unit) {
        if (isOnMainThread()) {
            block()
        } else {
            val main = runCatching { Looper.getMainLooper() }.getOrNull() ?: return
            runCatching { Handler(main).post(block) }
        }
    }

    fun isMultiProfileSupported(): Boolean =
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }
            .getOrDefault(false)

    @SuppressLint("RequiresFeature")
    fun applyProfileIfConfigured(webView: WebView, profileName: String?): CookieManager {
        val cleanProfile = profileName?.trim().orEmpty()
        if (cleanProfile.isEmpty()) {
            return CookieManager.getInstance()
        }
        if (!isMultiProfileSupported()) {
            throw MultiProfileUnsupportedException(
                "Please update 'Android System WebView' in Google Play to enable isolated Multi-Account sessions."
            )
        }
        WebViewCompat.setProfile(webView, cleanProfile)
        return ProfileStore.getInstance().getOrCreateProfile(cleanProfile).cookieManager
    }

    @SuppressLint("RequiresFeature")
    fun getCookieManagerOrNull(profileName: String?): CookieManager? {
        val cleanProfile = profileName?.trim().orEmpty()
        if (cleanProfile.isEmpty()) {
            return runCatching { CookieManager.getInstance() }.getOrNull()
        }
        if (!isOnMainThread() || !isMultiProfileSupported()) {
            return null
        }
        return runCatching {
            ProfileStore.getInstance().getOrCreateProfile(cleanProfile).cookieManager
        }.getOrNull()
    }

    @SuppressLint("RequiresFeature")
    fun getWebStorageOrNull(profileName: String?): WebStorage? {
        val cleanProfile = profileName?.trim().orEmpty()
        if (cleanProfile.isEmpty()) {
            return runCatching { WebStorage.getInstance() }.getOrNull()
        }
        if (!isOnMainThread() || !isMultiProfileSupported()) {
            return null
        }
        return runCatching {
            ProfileStore.getInstance().getOrCreateProfile(cleanProfile).webStorage
        }.getOrNull()
    }

    @SuppressLint("RequiresFeature")
    fun clearProfileData(profileName: String?) {
        runOnMainThread {
            val cm = getCookieManagerOrNull(profileName)
            runCatching {
                cm?.removeAllCookies {
                    runCatching { cm.flush() }
                }
            }
            runCatching { getWebStorageOrNull(profileName)?.deleteAllData() }
        }
    }

    @SuppressLint("RequiresFeature")
    fun deleteIsolatedProfile(profileName: String?) {
        val cleanProfile = profileName?.trim().orEmpty()
        if (cleanProfile.isEmpty() || cleanProfile.equals(Profile.DEFAULT_PROFILE_NAME, ignoreCase = true)) {
            return
        }
        runOnMainThread {
            if (!isMultiProfileSupported()) return@runOnMainThread
            val existing = runCatching { ProfileStore.getInstance().getProfile(cleanProfile) }.getOrNull()
            if (existing != null) {
                runCatching { existing.cookieManager.removeAllCookies(null) }
                runCatching { existing.webStorage.deleteAllData() }
                runCatching { ProfileStore.getInstance().deleteProfile(cleanProfile) }
            }
        }
    }
}
