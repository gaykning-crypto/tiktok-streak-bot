package com.tiktokstreakbot.engine

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.DispatchResult
import com.tiktokstreakbot.data.FetchResult
import com.tiktokstreakbot.data.MessageMode
import com.tiktokstreakbot.data.SessionStateProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume

interface StreakEngine {
    suspend fun fetchConversations(onLog: (String) -> Unit): FetchResult
    suspend fun dispatchStreaks(force: Boolean, onLog: (String) -> Unit): DispatchResult
    suspend fun sendTestMessage(userId: String, name: String, message: String, onLog: (String) -> Unit): Boolean
}

class TikTokWebViewEngine(
    private val appContext: Context,
    private val configStore: ConfigStore,
    private val sessionStore: SessionStateProvider
) : StreakEngine {

    override suspend fun fetchConversations(onLog: (String) -> Unit): FetchResult =
        try {
            withOffscreenWebView { webView ->
                onLog("Loading TikTok inbox...")
                val loaded = loadMessagesPage(webView)
                if (!loaded) {
                    onLog("✗ Failed to load TikTok messages page (timeout or network error).")
                    return@withOffscreenWebView FetchResult.Error("Page load failed")
                }

                if (!verifyAuthenticatedAndWaitForList(webView)) {
                    onLog("✗ TikTok session expired. Tap RE-LOGIN to sign in again.")
                    return@withOffscreenWebView FetchResult.SessionExpired
                }

                val raw = evalJs(webView, TikTokDomScripts.SCRIPT_SCRAPE_CONVERSATIONS)
                val list = DomScriptParser.parseConversationsJson(raw)
                if (list.isEmpty()) {
                    onLog("Inbox returned 0 chats — keeping existing friend list intact.")
                } else {
                    configStore.mergeFetchedConversations(list)
                    onLog("✓ Synced ${list.size} conversation(s) from TikTok inbox.")
                }
                FetchResult.Success(list)
            }
        } catch (_: TimeoutCancellationException) {
            onLog("✗ Inbox sync timed out after 180s.")
            FetchResult.Error("Timed out after 180s")
        }

    override suspend fun dispatchStreaks(
        force: Boolean,
        onLog: (String) -> Unit
    ): DispatchResult {
        val cfg = configStore.getConfig()
        val enabled = cfg.friends.values.filter { it.enabled }
        if (enabled.isEmpty()) {
            onLog("No friends selected. Enable friends in the FRIENDS tab.")
            return DispatchResult()
        }

        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val pending = if (force) {
            enabled
        } else {
            enabled.filter { !(it.lastSent ?: "").startsWith(today) }
        }
        if (pending.isEmpty()) {
            onLog("All ${enabled.size} selected friend(s) already received streaks today.")
            return DispatchResult(skippedCount = enabled.size)
        }

        val isSequential = cfg.messages.mode == MessageMode.SEQUENTIAL

        return try {
            withOffscreenWebView { webView ->
                val loaded = loadMessagesPage(webView)
                if (!loaded) {
                    onLog("✗ Network/timeout loading TikTok messages page.")
                    return@withOffscreenWebView DispatchResult(networkError = true)
                }

                if (!verifyAuthenticatedAndWaitForList(webView)) {
                    onLog("✗ TikTok session expired. Redirected to login — tap RE-LOGIN.")
                    return@withOffscreenWebView DispatchResult(sessionExpired = true)
                }

                val batchSequentialMsg = if (isSequential) configStore.getNextMessage() else null
                var sent = 0
                var failed = 0
                val skipped = enabled.size - pending.size

                for (target in pending) {
                    val msg = batchSequentialMsg ?: configStore.getNextMessage()
                    onLog("Sending '$msg' to ${target.name}...")

                    val selected = findAndClickConversation(webView, target.id, target.name)
                    if (!selected) {
                        failed++
                        onLog("✗ Could not find chat item for ${target.name}")
                        continue
                    }

                    delay(600)
                    val sendRes = DomScriptParser.parseTypeAndSendResult(
                        evalJs(webView, TikTokDomScripts.scriptTypeAndSend(msg))
                    )
                    if (!sendRes.ok) {
                        failed++
                        onLog("✗ Composer failed for ${target.name} (${sendRes.detail})")
                        continue
                    }

                    delay(1200)
                    val cleared = DomScriptParser.parseInputClearedResult(
                        evalJs(webView, TikTokDomScripts.SCRIPT_VERIFY_INPUT_CLEARED)
                    )
                    if (cleared) {
                        configStore.recordStreakSent(target.id)
                        sent++
                        onLog("✓ Sent streak to ${target.name}")
                    } else {
                        failed++
                        onLog("✗ Message did not clear composer for ${target.name}; will retry.")
                    }
                }

                DispatchResult(
                    sentCount = sent,
                    failedCount = failed,
                    skippedCount = skipped,
                    sessionExpired = false,
                    networkError = false
                )
            }
        } catch (_: TimeoutCancellationException) {
            onLog("✗ Streak dispatch timed out after 180s.")
            DispatchResult(networkError = true)
        }
    }

    override suspend fun sendTestMessage(
        userId: String,
        name: String,
        message: String,
        onLog: (String) -> Unit
    ): Boolean = try {
        withOffscreenWebView { webView ->
            val label = name.ifBlank { userId }
            onLog("[TEST] Preparing test message '$message' to $label...")

            val loaded = loadMessagesPage(webView)
            if (!loaded) {
                onLog("[TEST] ✗ Failed loading TikTok messages page.")
                return@withOffscreenWebView false
            }

            if (!verifyAuthenticatedAndWaitForList(webView)) {
                onLog("[TEST] ✗ Session expired. Tap RE-LOGIN to authenticate.")
                return@withOffscreenWebView false
            }

            val selected = findAndClickConversation(webView, userId, label)
            if (!selected) {
                onLog("[TEST] ✗ Could not find conversation for $label")
                return@withOffscreenWebView false
            }

            delay(600)
            val typed = DomScriptParser.parseTypeAndSendResult(
                evalJs(webView, TikTokDomScripts.scriptTypeAndSend(message))
            )
            if (!typed.ok) {
                onLog("[TEST] ✗ Could not type/send message (${typed.detail})")
                return@withOffscreenWebView false
            }

            delay(1200)
            val cleared = DomScriptParser.parseInputClearedResult(
                evalJs(webView, TikTokDomScripts.SCRIPT_VERIFY_INPUT_CLEARED)
            )
            if (cleared) {
                configStore.recordStreakSent(userId)
                onLog("[TEST] ✓ Test message sent to $label!")
                true
            } else {
                onLog("[TEST] ✗ Message remained in input box for $label.")
                false
            }
        }
    } catch (_: TimeoutCancellationException) {
        onLog("[TEST] ✗ Test message timed out after 180s.")
        false
    }

    private suspend fun findAndClickConversation(
        webView: WebView,
        userId: String,
        name: String,
        maxScrolls: Int = 5
    ): Boolean {
        if (DomScriptParser.parseSelectResult(
                evalJs(webView, TikTokDomScripts.scriptSelectConversation(userId, name))
            )
        ) {
            return true
        }

        evalJs(webView, TikTokDomScripts.scriptResetConversationScroll())
        delay(250)
        if (DomScriptParser.parseSelectResult(
                evalJs(webView, TikTokDomScripts.scriptSelectConversation(userId, name))
            )
        ) {
            return true
        }

        for (step in 1..maxScrolls) {
            evalJs(webView, TikTokDomScripts.scriptScrollConversationList(350))
            delay(400)
            if (DomScriptParser.parseSelectResult(
                    evalJs(webView, TikTokDomScripts.scriptSelectConversation(userId, name))
                )
            ) {
                return true
            }
        }
        evalJs(webView, TikTokDomScripts.scriptResetConversationScroll())
        return false
    }

    private suspend fun verifyAuthenticatedAndWaitForList(webView: WebView): Boolean {
        val check = checkLoginStateOrNullIfExpired(webView) ?: return false

        if (check.hasPositiveSignal) {
            sessionStore.markAuthenticated()
        }
        val listReady = waitForConversationList(webView)
        if (!listReady) {
            val recheck = checkLoginStateOrNullIfExpired(webView) ?: return false
            if (!check.hasPositiveSignal && recheck.hasPositiveSignal) {
                sessionStore.markAuthenticated()
            }
        } else if (!check.hasPositiveSignal) {
            sessionStore.markAuthenticated()
        }
        return true
    }

    private suspend fun checkLoginStateOrNullIfExpired(webView: WebView): DomScriptParser.LoginCheckResult? {
        val currentUrl = withContext(Dispatchers.Main) { webView.url.orEmpty().lowercase() }
        if (currentUrl.contains("login")) {
            sessionStore.markSessionExpired()
            return null
        }

        val check = DomScriptParser.parseLoginCheck(
            evalJs(webView, TikTokDomScripts.SCRIPT_CHECK_LOGIN_STATE)
        )
        if (check.onLoginPage) {
            sessionStore.markSessionExpired()
            return null
        }
        return check
    }

    private suspend fun waitForConversationList(webView: WebView, timeoutMs: Long = 15_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val ready = DomScriptParser.parseReadyCheck(
                evalJs(webView, TikTokDomScripts.SCRIPT_HAS_CONVERSATION_LIST)
            )
            if (ready) return true
            delay(500)
        }
        return false
    }

    private suspend fun loadMessagesPage(webView: WebView, timeoutMs: Long = 30_000L): Boolean {
        val ok = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    var settled = false
                    fun finish(result: Boolean) {
                        if (!settled && cont.isActive) {
                            settled = true
                            cont.resume(result)
                        }
                    }

                    webView.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (!url.isNullOrBlank() && url != "about:blank") {
                                finish(true)
                            }
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            if (request?.isForMainFrame == true) {
                                finish(false)
                            }
                        }
                    }
                    webView.loadUrl(TikTokDomScripts.TIKTOK_MESSAGES_URL)
                }
            }
        } ?: false
        if (ok) delay(1500) // Allow SPA hydration after initial page finish
        return ok
    }

    private suspend fun evalJs(webView: WebView, script: String): String? =
        withTimeoutOrNull(10_000L) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<String?> { cont ->
                    webView.evaluateJavascript(script) { value ->
                        if (cont.isActive) cont.resume(value)
                    }
                }
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun <T> withOffscreenWebView(block: suspend (WebView) -> T): T {
        val webView = withContext(Dispatchers.Main) {
            WebView(appContext).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.databaseEnabled = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = false
                settings.userAgentString = TikTokDomScripts.DESKTOP_USER_AGENT
                settings.cacheMode = WebSettings.LOAD_DEFAULT
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(this, true)
                val widthSpec = View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY)
                val heightSpec = View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY)
                measure(widthSpec, heightSpec)
                layout(0, 0, 1280, 900)
                onResume()
                resumeTimers()
            }
        }
        return try {
            withTimeout(180_000L) {
                block(webView)
            }
        } finally {
            withContext(Dispatchers.Main + NonCancellable) {
                runCatching { CookieManager.getInstance().flush() }
                runCatching { webView.stopLoading() }
                runCatching { webView.loadUrl("about:blank") }
                runCatching { webView.destroy() }
            }
        }
    }
}
