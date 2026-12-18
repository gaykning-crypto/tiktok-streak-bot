package com.tiktokstreakbot.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface SessionStateProvider {
    val authState: StateFlow<AuthState>
    fun refreshAuthState(): AuthState
    fun hasValidSessionCookie(): Boolean
    fun markSessionExpired()
    fun markAuthenticated()
    fun clearSession()
}

class SessionStore(
    context: Context,
    private val profileName: String? = null,
    keyPrefix: String = ""
) : SessionStateProvider {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val prefix = keyPrefix.trim()
    private val keyExpired = "${prefix}${KEY_SESSION_EXPIRED}"
    private val keyLoggedOut = "${prefix}${KEY_LOGGED_OUT}"
    private val keyCachedCookie = "${prefix}${KEY_CACHED_COOKIE}"

    private val _authState = MutableStateFlow(computeAuthState())
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()

    override fun refreshAuthState(): AuthState {
        val state = computeAuthState()
        _authState.value = state
        return state
    }

    override fun hasValidSessionCookie(): Boolean {
        val cm = WebViewProfileSupport.getCookieManagerOrNull(profileName)
        if (cm != null) {
            val cookies = runCatching { cm.getCookie(TIKTOK_COOKIE_URL) }.getOrNull()
            val valid = parseHasValidSessionCookie(cookies)
            prefs.edit().putBoolean(keyCachedCookie, valid).apply()
            return valid
        }
        return prefs.getBoolean(keyCachedCookie, false)
    }

    override fun markSessionExpired() {
        prefs.edit().putBoolean(keyExpired, true).apply()
        _authState.value = AuthState.SESSION_EXPIRED
    }

    override fun markAuthenticated() {
        prefs.edit()
            .putBoolean(keyExpired, false)
            .putBoolean(keyLoggedOut, false)
            .putBoolean(keyCachedCookie, true)
            .apply()
        WebViewProfileSupport.runOnMainThread {
            runCatching { WebViewProfileSupport.getCookieManagerOrNull(profileName)?.flush() }
        }
        _authState.value = AuthState.CONNECTED
    }

    override fun clearSession() {
        prefs.edit()
            .putBoolean(keyExpired, false)
            .putBoolean(keyLoggedOut, true)
            .putBoolean(keyCachedCookie, false)
            .apply()
        _authState.value = AuthState.DISCONNECTED
        WebViewProfileSupport.clearProfileData(profileName)
    }

    fun purgeAccountPrefs() {
        prefs.edit()
            .remove(keyExpired)
            .remove(keyLoggedOut)
            .remove(keyCachedCookie)
            .apply()
    }

    private fun computeAuthState(): AuthState {
        if (prefs.getBoolean(keyLoggedOut, false)) {
            return AuthState.DISCONNECTED
        }
        if (prefs.getBoolean(keyExpired, false)) {
            return AuthState.SESSION_EXPIRED
        }
        return if (hasValidSessionCookie()) AuthState.CONNECTED else AuthState.DISCONNECTED
    }

    companion object {
        private const val PREFS_NAME = "tiktok_streak_session"
        private const val KEY_SESSION_EXPIRED = "session_expired"
        private const val KEY_LOGGED_OUT = "logged_out"
        private const val KEY_CACHED_COOKIE = "has_cookie_cache"
        private const val TIKTOK_COOKIE_URL = "https://www.tiktok.com"
        private val SESSION_COOKIE_NAMES = setOf("sessionid", "sessionid_ss", "sid_tt", "uid_tt")

        fun parseHasValidSessionCookie(cookieHeader: String?): Boolean {
            if (cookieHeader.isNullOrBlank()) return false
            return cookieHeader.split(';').any { pair ->
                val eqIdx = pair.indexOf('=')
                if (eqIdx <= 0) return@any false
                val name = pair.substring(0, eqIdx).trim()
                val value = pair.substring(eqIdx + 1).trim().trim('"')
                name in SESSION_COOKIE_NAMES &&
                    value.isNotEmpty() &&
                    !value.equals("deleted", ignoreCase = true) &&
                    !value.equals("null", ignoreCase = true)
            }
        }
    }
}
