package com.tiktokstreakbot.engine

import android.annotation.SuppressLint
import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.ConversationSummary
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
    suspend fun dispatchStreaks(force: Boolean, isTest: Boolean = false, onLog: (String) -> Unit): DispatchResult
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

                // Allow initial inbox rows (groups + 1-on-1 chats) to finish hydrating, then scroll-scan full list
                delay(1200)
                val accumulated = LinkedHashMap<String, ConversationSummary>()
                var stepsScanned = 0
                var emptyScrollsInRow = 0
                var endRetries = 0

                evalJs(webView, TikTokDomScripts.scriptResetConversationScroll())
                delay(250)

                for (step in 0..MAX_INBOX_SCAN_SCROLLS) {
                    stepsScanned = step + 1
                    val raw = evalJs(webView, TikTokDomScripts.SCRIPT_SCRAPE_CONVERSATIONS)
                    val batch = DomScriptParser.parseConversationsJson(raw)
                    var added = 0
                    for (conv in batch) {
                        val existing = accumulated[conv.id]
                        if (existing == null) {
                            accumulated[conv.id] = conv
                            added++
                        } else if (existing.lastMessagePreview.isNullOrBlank() && !conv.lastMessagePreview.isNullOrBlank()) {
                            accumulated[conv.id] = conv
                        }
                    }

                    if (step == MAX_INBOX_SCAN_SCROLLS) break
                    val scrollRes = DomScriptParser.parseScrollResult(
                        evalJs(webView, TikTokDomScripts.scriptScrollConversationList(400))
                    )
                    if (added == 0 && step > 0) {
                        emptyScrollsInRow++
                    } else {
                        emptyScrollsInRow = 0
                    }
                    if (scrollRes.atEnd) {
                        if (endRetries < 1) {
                            // Give infinite-scroll inbox one brief chance to lazy-load more chats
                            endRetries++
                            delay(800)
                            continue
                        }
                        break
                    }
                    endRetries = 0
                    if (emptyScrollsInRow >= 2) break
                    delay(450)
                }

                evalJs(webView, TikTokDomScripts.scriptResetConversationScroll())

                val list = accumulated.values.toList()
                if (list.isEmpty()) {
                    onLog("Inbox returned 0 chats — keeping existing friend list intact.")
                } else {
                    configStore.mergeFetchedConversations(list)
                    onLog("✓ Synced ${list.size} chat(s) from TikTok inbox ($stepsScanned view scan(s)).")
                }
                FetchResult.Success(list)
            }
        } catch (_: TimeoutCancellationException) {
            onLog("✗ Inbox sync timed out after 180s.")
            FetchResult.Error("Timed out after 180s")
        }

    override suspend fun dispatchStreaks(
        force: Boolean,
        isTest: Boolean,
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
        val logPrefix = if (isTest) "[GROUP TEST] " else ""

        return try {
            withOffscreenWebView { webView ->
                val loaded = loadMessagesPage(webView)
                if (!loaded) {
                    onLog("${logPrefix}✗ Network/timeout loading TikTok messages page.")
                    return@withOffscreenWebView DispatchResult(networkError = true)
                }

                if (!verifyAuthenticatedAndWaitForList(webView)) {
                    onLog("${logPrefix}✗ TikTok session expired. Redirected to login — tap RE-LOGIN.")
                    return@withOffscreenWebView DispatchResult(sessionExpired = true)
                }

                val batchSequentialMsg = if (isSequential) configStore.getNextMessage() else null
                var sent = 0
                var failed = 0
                val skipped = enabled.size - pending.size
                val seenNames = HashSet<String>()

                for (target in pending) {
                    val normName = target.name.trim().lowercase()
                    if (normName.isNotEmpty() && !seenNames.add(normName)) {
                        onLog("${logPrefix}Skipping duplicate target entry for ${target.name}.")
                        continue
                    }
                    val msg = batchSequentialMsg ?: configStore.getNextMessage()
                    onLog("${logPrefix}Sending '$msg' to ${target.name}...")

                    val ok = sendMessageInOpenPage(
                        webView = webView,
                        userId = target.id,
                        name = target.name,
                        message = msg,
                        logPrefix = logPrefix,
                        isTest = isTest,
                        onLog = onLog
                    )
                    if (ok) {
                        sent++
                    } else {
                        failed++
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
            onLog("${logPrefix}✗ Streak dispatch timed out after 180s.")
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
                configStore.recordDispatchOutcome(
                    userId = userId,
                    ok = false,
                    isTest = true,
                    failureReason = "page load failed"
                )
                onLog("[TEST] ✗ Failed loading TikTok messages page.")
                return@withOffscreenWebView false
            }

            if (!verifyAuthenticatedAndWaitForList(webView)) {
                configStore.recordDispatchOutcome(
                    userId = userId,
                    ok = false,
                    isTest = true,
                    failureReason = "session expired"
                )
                onLog("[TEST] ✗ Session expired. Tap RE-LOGIN to authenticate.")
                return@withOffscreenWebView false
            }

            sendMessageInOpenPage(
                webView = webView,
                userId = userId,
                name = label,
                message = message,
                logPrefix = "[TEST] ",
                isTest = true,
                onLog = onLog
            )
        }
    } catch (_: TimeoutCancellationException) {
        configStore.recordDispatchOutcome(
            userId = userId,
            ok = false,
            isTest = true,
            failureReason = "timed out"
        )
        onLog("[TEST] ✗ Test message timed out after 180s.")
        false
    }

    private suspend fun sendMessageInOpenPage(
        webView: WebView,
        userId: String,
        name: String,
        message: String,
        logPrefix: String,
        isTest: Boolean,
        onLog: (String) -> Unit
    ): Boolean {
        val selected = findAndClickConversation(webView, userId, name)
        if (!selected) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "chat not found"
            )
            onLog("${logPrefix}✗ Could not find conversation for $name")
            return false
        }

        val activeCheck = waitForConversationActive(webView, name)
        if (!activeCheck.ok) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "wrong chat open"
            )
            onLog("${logPrefix}✗ Refused to send to $name — active chat stayed on '${activeCheck.detail}'")
            return false
        }

        val editorReady = waitForInputEditor(webView)
        if (!editorReady) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "input not loaded"
            )
            onLog("${logPrefix}✗ Chat input box did not load for $name")
            return false
        }

        // Step 1: Insert text using React/Draft.js/Lexical-compatible paste/execCommand/beforeinput
        var insertRes = DomScriptParser.parseTypeAndSendResult(
            evalJs(webView, TikTokDomScripts.scriptInsertMessage(message))
        )

        // Native Android InputConnection fallback if JS insertion could not populate editor
        if (!insertRes.ok) {
            commitTextViaInputConnection(webView, message)
            delay(250)
            val afterNative = DomScriptParser.parseInputClearedDetail(
                evalJs(webView, TikTokDomScripts.scriptVerifyInputCleared(message))
            )
            if (!afterNative.cleared) {
                insertRes = DomScriptParser.ActionBoolResult(true, "native-ic")
            }
        }

        if (!insertRes.ok) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "type failed"
            )
            onLog("${logPrefix}✗ Could not type message for $name (${insertRes.detail})")
            return false
        }

        // Let React 18 / Draft.js commit EditorState and mount/enable TikTok's Send button
        delay(450)

        // Step 2: Fire strictly ONE send trigger (click Send button OR single Enter fallback)
        val sendRes = DomScriptParser.parseTypeAndSendResult(
            evalJs(webView, TikTokDomScripts.SCRIPT_TRIGGER_SEND)
        )

        // Step 3: Wait patiently (up to 2.5s) for TikTok/React to clear composer before ANY fallback
        var verify = waitForInputCleared(webView, message, timeoutMs = 2_500L)
        var usedNativeEnter = false
        if (!verify.cleared) {
            // Single native trusted KEYCODE_ENTER fallback (never re-clicks Send button)
            usedNativeEnter = true
            dispatchNativeEnterKey(webView)
            verify = waitForInputCleared(webView, message, timeoutMs = 2_000L)
        }

        return if (verify.cleared) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = true,
                isTest = isTest,
                sentMessage = message
            )
            onLog("${logPrefix}✓ Sent streak to $name")
            delay(600)
            true
        } else {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "not sent"
            )
            val diag = "type=${insertRes.detail}, send=${sendRes.detail}${if (usedNativeEnter) "+nativeEnter" else ""}, rem='${verify.remaining}'"
            onLog("${logPrefix}✗ Message remained in input box for $name ($diag)")
            false
        }
    }

    private suspend fun waitForConversationActive(
        webView: WebView,
        targetName: String,
        timeoutMs: Long = 2_500L
    ): DomScriptParser.ActionBoolResult {
        // Give React a moment to switch the right-hand chat pane after clicking a row
        delay(350)
        val deadline = System.currentTimeMillis() + timeoutMs
        var sawAnyHeader = false
        var lastHeaderName = ""
        while (System.currentTimeMillis() < deadline) {
            val header = DomScriptParser.parseActiveHeaderResult(
                evalJs(webView, TikTokDomScripts.SCRIPT_GET_ACTIVE_CHAT_HEADER)
            )
            if (header.found) {
                sawAnyHeader = true
                lastHeaderName = header.name
                if (DomScriptParser.doesHeaderMatchTarget(header, targetName)) {
                    return DomScriptParser.ActionBoolResult(true, header.name)
                }
            }
            delay(200)
        }
        // Only abort if we actually observed a chat header AND it belongs to a DIFFERENT chat
        return if (sawAnyHeader) {
            DomScriptParser.ActionBoolResult(false, lastHeaderName)
        } else {
            DomScriptParser.ActionBoolResult(true, "header-unavailable")
        }
    }

    private suspend fun waitForInputEditor(webView: WebView, timeoutMs: Long = 5_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val ready = DomScriptParser.parseReadyCheck(
                evalJs(webView, TikTokDomScripts.SCRIPT_HAS_INPUT_EDITOR)
            )
            if (ready) return true
            delay(250)
        }
        return false
    }

    private suspend fun waitForInputCleared(
        webView: WebView,
        expectedMessage: String,
        timeoutMs: Long = 2_000L
    ): DomScriptParser.InputClearedResult {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last = DomScriptParser.InputClearedResult(false, "timeout")
        while (System.currentTimeMillis() < deadline) {
            last = DomScriptParser.parseInputClearedDetail(
                evalJs(webView, TikTokDomScripts.scriptVerifyInputCleared(expectedMessage))
            )
            if (last.cleared) return last
            delay(250)
        }
        return last
    }

    private suspend fun commitTextViaInputConnection(webView: WebView, text: String) {
        withContext(Dispatchers.Main) {
            runCatching {
                webView.requestFocus()
                val ic = webView.onCreateInputConnection(EditorInfo())
                ic?.commitText(text, 1)
            }
        }
    }

    private suspend fun dispatchNativeEnterKey(webView: WebView) {
        withContext(Dispatchers.Main) {
            runCatching {
                webView.requestFocus()
                webView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                webView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            }
        }
    }

    private suspend fun findAndClickConversation(
        webView: WebView,
        userId: String,
        name: String,
        maxScrolls: Int = MAX_INBOX_SCAN_SCROLLS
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
            val scrollRes = DomScriptParser.parseScrollResult(
                evalJs(webView, TikTokDomScripts.scriptScrollConversationList(400))
            )
            delay(400)
            if (DomScriptParser.parseSelectResult(
                    evalJs(webView, TikTokDomScripts.scriptSelectConversation(userId, name))
                )
            ) {
                return true
            }
            if (scrollRes.atEnd) break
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
                isFocusable = true
                isFocusableInTouchMode = true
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
                requestFocus()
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

    companion object {
        private const val MAX_INBOX_SCAN_SCROLLS = 15
    }
}
