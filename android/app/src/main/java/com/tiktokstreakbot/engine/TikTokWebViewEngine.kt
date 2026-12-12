package com.tiktokstreakbot.engine

import android.annotation.SuppressLint
import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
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

    private enum class PageAuthState {
        READY,
        SESSION_EXPIRED,
        LOAD_FAILED
    }

    override suspend fun fetchConversations(onLog: (String) -> Unit): FetchResult =
        try {
            withOffscreenWebView { webView ->
                onLog("Loading TikTok inbox...")
                val loaded = loadMessagesPage(webView)
                if (!loaded) {
                    onLog("✗ Failed to load TikTok messages page (timeout or network error).")
                    return@withOffscreenWebView FetchResult.Error("Page load failed")
                }

                when (verifyAuthenticatedAndWaitForList(webView)) {
                    PageAuthState.SESSION_EXPIRED -> {
                        onLog("✗ TikTok session expired. Tap RE-LOGIN to sign in again.")
                        return@withOffscreenWebView FetchResult.SessionExpired
                    }
                    PageAuthState.LOAD_FAILED -> {
                        onLog("✗ TikTok inbox failed to load (blocked, CAPTCHA, or network error).")
                        return@withOffscreenWebView FetchResult.Error("Inbox failed to load")
                    }
                    PageAuthState.READY -> Unit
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
                        val resolvedId = resolveAccumulatedId(accumulated, conv)
                        val normalizedConv = if (resolvedId == conv.id) conv else conv.copy(id = resolvedId)
                        val existing = accumulated[resolvedId]
                        if (existing == null) {
                            accumulated[resolvedId] = normalizedConv
                            added++
                        } else if (existing.lastMessagePreview.isNullOrBlank() && !normalizedConv.lastMessagePreview.isNullOrBlank()) {
                            accumulated[resolvedId] = normalizedConv
                        }
                    }

                    if (step == MAX_INBOX_SCAN_SCROLLS) break
                    val scrollRes = DomScriptParser.parseScrollResult(
                        evalJs(webView, TikTokDomScripts.scriptScrollConversationList(400))
                    )
                    if (scrollRes.atEnd || !scrollRes.scrolled) {
                        if (added == 0) {
                            emptyScrollsInRow++
                        } else {
                            emptyScrollsInRow = 0
                        }
                        if (emptyScrollsInRow >= 2 || endRetries >= MAX_SCROLL_END_RETRIES) {
                            break
                        }
                        // Give infinite-scroll inbox a brief chance to lazy-load more chats
                        endRetries++
                        delay(800)
                        continue
                    }
                    emptyScrollsInRow = 0
                    endRetries = 0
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
            enabled.filter {
                !(it.lastSent ?: "").startsWith(today) && it.lastUncertainDate != today
            }
        }
        if (pending.isEmpty()) {
            val uncertainToday = enabled.count {
                !(it.lastSent ?: "").startsWith(today) && it.lastUncertainDate == today
            }
            if (uncertainToday > 0) {
                onLog("Skipped $uncertainToday friend(s) with unconfirmed send today to prevent duplicate messages.")
                return DispatchResult(skippedCount = enabled.size, uncertainSendCount = uncertainToday)
            }
            onLog("All ${enabled.size} selected friend(s) already received streaks today.")
            return DispatchResult(skippedCount = enabled.size)
        }

        val isSequential = cfg.messages.mode == MessageMode.SEQUENTIAL
        val logPrefix = if (isTest) "[GROUP TEST] " else ""
        var sent = 0
        var failed = 0
        var uncertain = 0
        val sentNames = mutableListOf<String>()
        val failedNames = mutableListOf<String>()
        val uncertainNames = mutableListOf<String>()
        val skipped = enabled.size - pending.size
        var activeSendTriggered = false
        var activeTargetName: String? = null

        return try {
            withOffscreenWebView { webView ->
                val loaded = loadMessagesPage(webView)
                if (!loaded) {
                    onLog("${logPrefix}✗ Network/timeout loading TikTok messages page.")
                    return@withOffscreenWebView DispatchResult(networkError = true)
                }

                when (verifyAuthenticatedAndWaitForList(webView)) {
                    PageAuthState.SESSION_EXPIRED -> {
                        onLog("${logPrefix}✗ TikTok session expired. Redirected to login — tap RE-LOGIN.")
                        return@withOffscreenWebView DispatchResult(sessionExpired = true)
                    }
                    PageAuthState.LOAD_FAILED -> {
                        onLog("${logPrefix}✗ TikTok inbox failed to load (blocked, CAPTCHA, or network error).")
                        return@withOffscreenWebView DispatchResult(networkError = true)
                    }
                    PageAuthState.READY -> Unit
                }

                val batchSequentialMsg = if (isSequential) configStore.getNextMessage() else null
                val seenNames = HashSet<String>()

                for (target in pending) {
                    val normName = target.name.trim().lowercase()
                    if (normName.isNotEmpty() && !seenNames.add(normName)) {
                        onLog("${logPrefix}Skipping duplicate target entry for ${target.name}.")
                        continue
                    }
                    val msg = batchSequentialMsg ?: configStore.getNextMessage()
                    onLog("${logPrefix}Sending '$msg' to ${target.name}...")
                    activeTargetName = target.name

                    val outcome = sendMessageInOpenPage(
                        webView = webView,
                        userId = target.id,
                        name = target.name,
                        message = msg,
                        logPrefix = logPrefix,
                        isTest = isTest,
                        onLog = onLog,
                        onSendTriggered = { activeSendTriggered = true },
                        onSendTriggerAborted = { activeSendTriggered = false }
                    )
                    activeSendTriggered = false
                    activeTargetName = null

                    when (outcome) {
                        SendOutcome.SENT -> {
                            sent++
                            sentNames.add(target.name)
                        }
                        SendOutcome.FAILED_SAFE_TO_RETRY -> {
                            failed++
                            failedNames.add(target.name)
                        }
                        SendOutcome.UNCERTAIN_AFTER_TRIGGER -> {
                            failed++
                            uncertain++
                            uncertainNames.add(target.name)
                        }
                    }
                }

                DispatchResult(
                    sentCount = sent,
                    failedCount = failed,
                    skippedCount = skipped,
                    uncertainSendCount = uncertain,
                    sessionExpired = false,
                    networkError = false,
                    sentNames = sentNames.toList(),
                    failedNames = failedNames.toList(),
                    uncertainNames = uncertainNames.toList()
                )
            }
        } catch (_: TimeoutCancellationException) {
            if (activeSendTriggered) {
                failed++
                uncertain++
                activeTargetName?.let { uncertainNames.add(it) }
            } else if (activeTargetName != null) {
                failed++
                failedNames.add(activeTargetName!!)
            }
            onLog("${logPrefix}✗ Streak dispatch timed out after 180s.")
            DispatchResult(
                sentCount = sent,
                failedCount = failed,
                skippedCount = skipped,
                uncertainSendCount = uncertain,
                networkError = true,
                sentNames = sentNames.toList(),
                failedNames = failedNames.toList(),
                uncertainNames = uncertainNames.toList()
            )
        }
    }

    override suspend fun sendTestMessage(
        userId: String,
        name: String,
        message: String,
        onLog: (String) -> Unit
    ): Boolean {
        var activeSendTriggered = false
        return try {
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

                when (verifyAuthenticatedAndWaitForList(webView)) {
                    PageAuthState.SESSION_EXPIRED -> {
                        configStore.recordDispatchOutcome(
                            userId = userId,
                            ok = false,
                            isTest = true,
                            failureReason = "session expired"
                        )
                        onLog("[TEST] ✗ Session expired. Tap RE-LOGIN to authenticate.")
                        return@withOffscreenWebView false
                    }
                    PageAuthState.LOAD_FAILED -> {
                        configStore.recordDispatchOutcome(
                            userId = userId,
                            ok = false,
                            isTest = true,
                            failureReason = "inbox load failed"
                        )
                        onLog("[TEST] ✗ TikTok inbox failed to load (blocked, CAPTCHA, or network error).")
                        return@withOffscreenWebView false
                    }
                    PageAuthState.READY -> Unit
                }

                val outcome = sendMessageInOpenPage(
                    webView = webView,
                    userId = userId,
                    name = label,
                    message = message,
                    logPrefix = "[TEST] ",
                    isTest = true,
                    onLog = onLog,
                    onSendTriggered = { activeSendTriggered = true },
                    onSendTriggerAborted = { activeSendTriggered = false }
                )
                activeSendTriggered = false
                outcome == SendOutcome.SENT
            }
        } catch (_: TimeoutCancellationException) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = true,
                failureReason = "timed out",
                uncertain = activeSendTriggered
            )
            onLog("[TEST] ✗ Test message timed out after 180s.")
            false
        }
    }

    private enum class SendOutcome {
        SENT,
        FAILED_SAFE_TO_RETRY,
        UNCERTAIN_AFTER_TRIGGER
    }

    private suspend fun sendMessageInOpenPage(
        webView: WebView,
        userId: String,
        name: String,
        message: String,
        logPrefix: String,
        isTest: Boolean,
        onLog: (String) -> Unit,
        onSendTriggered: () -> Unit = {},
        onSendTriggerAborted: () -> Unit = {}
    ): SendOutcome {
        val selected = findAndClickConversation(webView, userId, name)
        if (!selected) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "chat not found"
            )
            onLog("${logPrefix}✗ Could not find conversation for $name")
            return SendOutcome.FAILED_SAFE_TO_RETRY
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
            return SendOutcome.FAILED_SAFE_TO_RETRY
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
            return SendOutcome.FAILED_SAFE_TO_RETRY
        }

        // Give React / Draft.js a brief moment to finish resetting composer state after chat switch
        delay(350)

        // Step 1a: Focus composer first so Draft.js attaches SelectionState, then try paste (up to 2 attempts)
        var insertDetail = "none"
        var hasText = false
        for (pasteAttempt in 1..2) {
            evalJs(webView, TikTokDomScripts.SCRIPT_FOCUS_COMPOSER)
            delay(if (pasteAttempt == 1) 120L else 220L)
            val pasteRes = DomScriptParser.parseTypeAndSendResult(
                evalJs(webView, TikTokDomScripts.scriptInsertViaPaste(message))
            )
            delay(350)
            val afterPaste = DomScriptParser.parseComposerTextResult(
                evalJs(webView, TikTokDomScripts.scriptCheckComposerHasText(message))
            )
            if (afterPaste.present) {
                hasText = true
                insertDetail = if (pasteAttempt == 1) pasteRes.detail else "${pasteRes.detail}#2"
                break
            } else {
                insertDetail = "${pasteRes.detail}/${afterPaste.detail}"
            }
        }

        // Step 1b-1: ONLY if paste did not populate composer, try execCommand('insertText') alone
        if (!hasText) {
            val execRes = DomScriptParser.parseTypeAndSendResult(
                evalJs(webView, TikTokDomScripts.scriptInsertViaExecCommand(message))
            )
            delay(250)
            val afterExec = DomScriptParser.parseComposerTextResult(
                evalJs(webView, TikTokDomScripts.scriptCheckComposerHasText(message))
            )
            if (afterExec.present) {
                hasText = true
                insertDetail = execRes.detail
            } else {
                insertDetail = "${execRes.detail}/${afterExec.detail}"
            }
        }

        // Step 1b-2: ONLY if execCommand did not populate composer, try InputEvent('beforeinput') alone
        if (!hasText) {
            val beforeInputRes = DomScriptParser.parseTypeAndSendResult(
                evalJs(webView, TikTokDomScripts.scriptInsertViaBeforeInput(message))
            )
            delay(250)
            val afterBeforeInput = DomScriptParser.parseComposerTextResult(
                evalJs(webView, TikTokDomScripts.scriptCheckComposerHasText(message))
            )
            if (afterBeforeInput.present) {
                hasText = true
                insertDetail = beforeInputRes.detail
            } else {
                insertDetail = "${beforeInputRes.detail}/${afterBeforeInput.detail}"
            }
        }

        // Step 1c: Clear composer in JS first, then try native Android InputConnection fallback
        if (!hasText) {
            evalJs(webView, TikTokDomScripts.SCRIPT_CLEAR_AND_FOCUS_COMPOSER)
            delay(100)
            commitTextViaInputConnection(webView, message)
            delay(250)
            val afterNative = DomScriptParser.parseComposerTextResult(
                evalJs(webView, TikTokDomScripts.scriptCheckComposerHasText(message))
            )
            if (afterNative.present) {
                hasText = true
                insertDetail = "native-ic"
            } else {
                insertDetail = "native-ic/${afterNative.detail}"
            }
        }

        if (!hasText) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "type failed"
            )
            onLog("${logPrefix}✗ Could not type message for $name ($insertDetail)")
            return SendOutcome.FAILED_SAFE_TO_RETRY
        }

        // Let React 18 / Draft.js finish enabling Send button and wait for chat history to stabilize
        delay(350)
        val beforeMsgCount = waitForStableMessageCount(webView, message)

        // Confirm draft is still intact before marking uncertain and firing Send
        val preSendCheck = DomScriptParser.parseComposerTextResult(
            evalJs(webView, TikTokDomScripts.scriptCheckComposerHasText(message))
        )
        if (!preSendCheck.present) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "draft cleared before send"
            )
            onLog("${logPrefix}✗ Draft disappeared before send for $name (${preSendCheck.detail})")
            return SendOutcome.FAILED_SAFE_TO_RETRY
        }

        // Persist per-friend uncertainty immediately BEFORE firing Send so mid-send timeout never duplicates
        configStore.markSendUncertain(userId)
        onSendTriggered()

        // Step 2: Fire strictly ONE send trigger (explicit Send button OR single Enter fallback)
        val sendRes = DomScriptParser.parseTypeAndSendResult(
            evalJs(webView, TikTokDomScripts.SCRIPT_TRIGGER_SEND)
        )
        if (!sendRes.ok || sendRes.detail == "already-cleared") {
            onSendTriggerAborted()
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "send trigger aborted"
            )
            onLog("${logPrefix}✗ Send trigger aborted for $name (${sendRes.detail})")
            return SendOutcome.FAILED_SAFE_TO_RETRY
        }

        // Step 3: Verify delivery via EITHER composer clearing OR a new matching message bubble appearing
        var delivery = waitForDeliveryConfirmed(webView, message, beforeMsgCount, timeoutMs = 3_500L)
        var usedNativeEnter = false
        if (!delivery.confirmed) {
            // Re-focus editor box in JS before single native KEYCODE_ENTER fallback so focus isn't on Send button
            evalJs(webView, TikTokDomScripts.SCRIPT_FOCUS_COMPOSER)
            delay(100)
            usedNativeEnter = true
            dispatchNativeEnterKey(webView)
            delivery = waitForDeliveryConfirmed(webView, message, beforeMsgCount, timeoutMs = 2_500L)
        }

        return if (delivery.confirmed) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = true,
                isTest = isTest,
                sentMessage = message
            )
            onLog("${logPrefix}✓ Sent streak to $name (${delivery.via})")
            delay(600)
            SendOutcome.SENT
        } else {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "unconfirmed",
                uncertain = true
            )
            val diag = "type=$insertDetail, send=${sendRes.detail}${if (usedNativeEnter) "+nativeEnter" else ""}, msgs=$beforeMsgCount->${delivery.afterMsgCount}, rem='${delivery.remaining}'"
            onLog("${logPrefix}✗ Could not confirm send for $name ($diag)")
            SendOutcome.UNCERTAIN_AFTER_TRIGGER
        }
    }

    private suspend fun waitForConversationActive(
        webView: WebView,
        targetName: String,
        timeoutMs: Long = 3_500L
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
        // Fail closed if header never matched target (prevents sending into wrong or unmounted chat pane)
        return DomScriptParser.ActionBoolResult(
            ok = false,
            detail = if (sawAnyHeader) lastHeaderName else "header-unavailable"
        )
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

    private suspend fun waitForStableMessageCount(
        webView: WebView,
        expectedMessage: String,
        maxWaitMs: Long = 1_600L
    ): Int {
        val deadline = System.currentTimeMillis() + maxWaitMs
        var prev = DomScriptParser.parseMessageSnapshot(
            evalJs(webView, TikTokDomScripts.scriptCountChatMessageMatches(expectedMessage))
        )
        while (System.currentTimeMillis() < deadline) {
            delay(400)
            val cur = DomScriptParser.parseMessageSnapshot(
                evalJs(webView, TikTokDomScripts.scriptCountChatMessageMatches(expectedMessage))
            )
            if (cur.count >= 0 && cur.count == prev.count && cur.totalNodes == prev.totalNodes) {
                return cur.count
            }
            prev = cur
        }
        return prev.count
    }

    private data class DeliveryCheck(
        val confirmed: Boolean,
        val via: String = "",
        val remaining: String = "",
        val afterMsgCount: Int = -1
    )

    private suspend fun waitForDeliveryConfirmed(
        webView: WebView,
        expectedMessage: String,
        beforeMsgCount: Int,
        timeoutMs: Long = 2_500L
    ): DeliveryCheck {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastRemaining = "timeout"
        var lastCount = beforeMsgCount
        while (System.currentTimeMillis() < deadline) {
            val cleared = DomScriptParser.parseInputClearedDetail(
                evalJs(webView, TikTokDomScripts.scriptVerifyInputCleared(expectedMessage))
            )
            lastRemaining = cleared.remaining
            if (cleared.cleared) {
                return DeliveryCheck(confirmed = true, via = "cleared", remaining = "", afterMsgCount = lastCount)
            }
            if (beforeMsgCount >= 0) {
                val nowCount = DomScriptParser.parseMessageCount(
                    evalJs(webView, TikTokDomScripts.scriptCountChatMessageMatches(expectedMessage))
                )
                if (nowCount >= 0) {
                    lastCount = nowCount
                    if (nowCount > beforeMsgCount) {
                        return DeliveryCheck(confirmed = true, via = "chat-bubble", remaining = cleared.remaining, afterMsgCount = nowCount)
                    }
                }
            }
            delay(250)
        }
        return DeliveryCheck(confirmed = false, remaining = lastRemaining, afterMsgCount = lastCount)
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
        if (scanAndClickConversation(webView, userId, name, allowTruncatedPrefix = false, maxScrolls = maxScrolls)) {
            return true
        }
        if (name.trim().length >= 4 &&
            scanAndClickConversation(webView, userId, name, allowTruncatedPrefix = true, maxScrolls = maxScrolls)
        ) {
            return true
        }
        evalJs(webView, TikTokDomScripts.scriptResetConversationScroll())
        return false
    }

    private suspend fun scanAndClickConversation(
        webView: WebView,
        userId: String,
        name: String,
        allowTruncatedPrefix: Boolean,
        maxScrolls: Int
    ): Boolean {
        if (!allowTruncatedPrefix && DomScriptParser.parseSelectResult(
                evalJs(webView, TikTokDomScripts.scriptSelectConversation(userId, name, allowTruncatedPrefix = false))
            )
        ) {
            return true
        }

        evalJs(webView, TikTokDomScripts.scriptResetConversationScroll())
        delay(250)
        if (DomScriptParser.parseSelectResult(
                evalJs(webView, TikTokDomScripts.scriptSelectConversation(userId, name, allowTruncatedPrefix))
            )
        ) {
            return true
        }

        var endRetries = 0
        for (step in 1..maxScrolls) {
            val scrollRes = DomScriptParser.parseScrollResult(
                evalJs(webView, TikTokDomScripts.scriptScrollConversationList(400))
            )
            delay(400)
            if (DomScriptParser.parseSelectResult(
                    evalJs(webView, TikTokDomScripts.scriptSelectConversation(userId, name, allowTruncatedPrefix))
                )
            ) {
                return true
            }
            if (scrollRes.atEnd || !scrollRes.scrolled) {
                if (endRetries < MAX_SCROLL_END_RETRIES) {
                    endRetries++
                    delay(800)
                    if (DomScriptParser.parseSelectResult(
                            evalJs(webView, TikTokDomScripts.scriptSelectConversation(userId, name, allowTruncatedPrefix))
                        )
                    ) {
                        return true
                    }
                    continue
                }
                break
            }
            endRetries = 0
        }
        return false
    }

    private fun resolveAccumulatedId(
        accumulated: Map<String, ConversationSummary>,
        conv: ConversationSummary
    ): String {
        val existing = accumulated[conv.id] ?: return conv.id
        if (existing.name == conv.name || !conv.id.startsWith("chat_")) {
            return conv.id
        }
        return "${conv.id}_${DomScriptParser.shortNameHash(conv.name, 8)}"
    }

    private suspend fun verifyAuthenticatedAndWaitForList(webView: WebView): PageAuthState {
        checkLoginStateOrNullIfExpired(webView) ?: return PageAuthState.SESSION_EXPIRED

        val listReady = waitForConversationList(webView)
        val recheck = checkLoginStateOrNullIfExpired(webView) ?: return PageAuthState.SESSION_EXPIRED

        if (listReady || recheck.hasPositiveSignal) {
            sessionStore.markAuthenticated()
            return PageAuthState.READY
        }
        return PageAuthState.LOAD_FAILED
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

                        override fun onReceivedHttpError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            errorResponse: WebResourceResponse?
                        ) {
                            if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 400) {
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
                runCatching { webView.webViewClient = WebViewClient() }
                runCatching { webView.stopLoading() }
                runCatching { webView.loadUrl("about:blank") }
                runCatching { webView.destroy() }
            }
        }
    }

    companion object {
        private const val MAX_INBOX_SCAN_SCROLLS = 15
        private const val MAX_SCROLL_END_RETRIES = 2
    }
}
