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

    override fun markSessionExpired() {
        prefs.edit().putBoolean(KEY_SESSION_EXPIRED, true).apply()
        _authState.value = AuthState.SESSION_EXPIRED
    }

    override fun markAuthenticated() {
        prefs.edit().putBoolean(KEY_SESSION_EXPIRED, false).apply()
        runCatching { CookieManager.getInstance().flush() }
        _authState.value = AuthState.CONNECTED
    }

    override fun clearSession() {
        prefs.edit().putBoolean(KEY_SESSION_EXPIRED, false).apply()
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        }
        runCatching { WebStorage.getInstance().deleteAllData() }
        _authState.value = AuthState.DISCONNECTED
    }

    private fun computeAuthState(): AuthState {
        if (prefs.getBoolean(KEY_SESSION_EXPIRED, false)) {
            return AuthState.SESSION_EXPIRED
        }
        val cookies = runCatching {
            CookieManager.getInstance().getCookie("https://www.tiktok.com")
        }.getOrNull().orEmpty()

        val hasSessionToken = cookies.contains("sessionid=") ||
            cookies.contains("sessionid_ss=") ||
            cookies.contains("sid_tt=") ||
            cookies.contains("uid_tt=")

        return if (hasSessionToken) AuthState.CONNECTED else AuthState.DISCONNECTED
    }

    companion object {
        private const val PREFS_NAME = "tiktok_streak_session"
        private const val KEY_SESSION_EXPIRED = "session_expired"
    }
}
