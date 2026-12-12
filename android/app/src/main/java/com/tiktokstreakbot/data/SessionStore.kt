package com.tiktokstreakbot.data

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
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

class SessionStore(context: Context) : SessionStateProvider {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _authState = MutableStateFlow(computeAuthState())
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()

    override fun refreshAuthState(): AuthState {
        val state = computeAuthState()
        _authState.value = state
        return state
    }

    override fun hasValidSessionCookie(): Boolean {
        val cookies = runCatching {
            CookieManager.getInstance().getCookie(TIKTOK_COOKIE_URL)
        }.getOrNull()
        return parseHasValidSessionCookie(cookies)
    }

    override fun markSessionExpired() {
        prefs.edit().putBoolean(KEY_SESSION_EXPIRED, true).apply()
        _authState.value = AuthState.SESSION_EXPIRED
    }

    override fun markAuthenticated() {
        prefs.edit()
            .putBoolean(KEY_SESSION_EXPIRED, false)
            .putBoolean(KEY_LOGGED_OUT, false)
            .apply()
        runCatching { CookieManager.getInstance().flush() }
        _authState.value = AuthState.CONNECTED
    }

    override fun clearSession() {
        prefs.edit()
            .putBoolean(KEY_SESSION_EXPIRED, false)
            .putBoolean(KEY_LOGGED_OUT, true)
            .apply()
        _authState.value = AuthState.DISCONNECTED
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies {
                runCatching { cm.flush() }
            }
        }
        runCatching { WebStorage.getInstance().deleteAllData() }
    }

    private fun computeAuthState(): AuthState {
        if (prefs.getBoolean(KEY_LOGGED_OUT, false)) {
            return AuthState.DISCONNECTED
        }
        if (prefs.getBoolean(KEY_SESSION_EXPIRED, false)) {
            return AuthState.SESSION_EXPIRED
        }
        return if (hasValidSessionCookie()) AuthState.CONNECTED else AuthState.DISCONNECTED
    }

    companion object {
        private const val PREFS_NAME = "tiktok_streak_session"
        private const val KEY_SESSION_EXPIRED = "session_expired"
        private const val KEY_LOGGED_OUT = "logged_out"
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
