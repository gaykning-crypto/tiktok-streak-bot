package com.tiktokstreakbot.engine

import android.annotation.SuppressLint
import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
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
import com.tiktokstreakbot.data.FriendTarget
import com.tiktokstreakbot.data.MessageMode
import com.tiktokstreakbot.data.MultiProfileUnsupportedException
import com.tiktokstreakbot.data.SessionStateProvider
import com.tiktokstreakbot.data.WebViewProfileSupport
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

interface StreakEngine {
    suspend fun fetchConversations(onLog: (String) -> Unit): FetchResult
    suspend fun dispatchStreaks(
        force: Boolean,
        isTest: Boolean = false,
        targetDate: String? = null,
        onLog: (String) -> Unit
    ): DispatchResult
    suspend fun sendTestMessage(userId: String, name: String, message: String, onLog: (String) -> Unit): Boolean
}

class TikTokWebViewEngine(
    private val appContext: Context,
    private val configStore: ConfigStore,
    private val sessionStore: SessionStateProvider,
    private val profileName: String? = null,
    private val onSelfHandleDetected: ((String) -> Unit)? = null
) : StreakEngine {

    private enum class PageAuthState {
        READY,
        SESSION_EXPIRED,
        LOAD_FAILED
    }

    private class WebViewSession(
        val webView: WebView,
        val cookieManager: CookieManager,
        val rendererCrashed: AtomicBoolean = AtomicBoolean(false)
    )

    override suspend fun fetchConversations(onLog: (String) -> Unit): FetchResult =
        try {
            withOffscreenWebView(timeoutMs = DEFAULT_WEBVIEW_TIMEOUT_MS) { session ->
                onLog("Loading TikTok inbox...")
                val loaded = loadMessagesPage(session)
                if (!loaded) {
                    val reason = if (session.rendererCrashed.get()) "WebView renderer restarted" else "Page load failed"
                    onLog("✗ Failed to load TikTok messages page ($reason).")
                    return@withOffscreenWebView FetchResult.Error(reason)
                }

                when (verifyAuthenticatedAndWaitForList(session)) {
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

                evalJs(session, TikTokDomScripts.scriptResetConversationScroll())
                delay(250)

                for (step in 0..MAX_INBOX_SCAN_SCROLLS) {
                    if (session.rendererCrashed.get()) {
                        onLog("✗ WebView renderer crashed during inbox scan.")
                        return@withOffscreenWebView FetchResult.Error("WebView renderer crashed")
                    }
                    stepsScanned = step + 1
                    val raw = evalJs(session, TikTokDomScripts.SCRIPT_SCRAPE_CONVERSATIONS)
                    val batch = DomScriptParser.parseConversationsJson(raw)
                    var added = 0
                    for (conv in batch) {
                        val resolvedId = resolveAccumulatedId(accumulated, conv)
                        val normalizedConv = if (resolvedId == conv.id) conv else conv.copy(id = resolvedId)
                        val existing = accumulated[resolvedId]
                        if (existing == null) {
                            accumulated[resolvedId] = normalizedConv
                            added++
                        } else {
                            val updatedPreview = if (existing.lastMessagePreview.isNullOrBlank() && !normalizedConv.lastMessagePreview.isNullOrBlank()) {
                                normalizedConv.lastMessagePreview
                            } else {
                                existing.lastMessagePreview
                            }
                            val updatedHandle = existing.handle ?: normalizedConv.handle
                            if (updatedPreview != existing.lastMessagePreview || updatedHandle != existing.handle) {
                                accumulated[resolvedId] = existing.copy(
                                    lastMessagePreview = updatedPreview,
                                    handle = updatedHandle
                                )
                            }
                        }
                    }

                    if (step == MAX_INBOX_SCAN_SCROLLS) break
                    val scrollRes = DomScriptParser.parseScrollResult(
                        evalJs(session, TikTokDomScripts.scriptScrollConversationList(400))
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

                evalJs(session, TikTokDomScripts.scriptResetConversationScroll())

                val list = accumulated.values.toList()
                if (list.isEmpty()) {
                    onLog("Inbox returned 0 chats — keeping existing friend list intact.")
                } else {
                    configStore.mergeFetchedConversations(list)
                    onLog("✓ Synced ${list.size} chat(s) from TikTok inbox ($stepsScanned view scan(s)).")
                }
                FetchResult.Success(list)
            }
        } catch (e: MultiProfileUnsupportedException) {
            onLog("✗ ${e.message}")
            FetchResult.Error(e.message ?: "Multi-Profile unsupported")
        } catch (_: TimeoutCancellationException) {
            onLog("✗ Inbox sync timed out after 180s.")
            FetchResult.Error("Timed out after 180s")
        }

    private data class TargetRunRecord(
        val target: FriendTarget,
        val message: String,
        var outcome: SendOutcome,
        var preSendMsgCount: Int = -1,
        var preSendPreview: String? = null,
        var preSendIndex: Int = -1
    )

    override suspend fun dispatchStreaks(
        force: Boolean,
        isTest: Boolean,
        targetDate: String?,
        onLog: (String) -> Unit
    ): DispatchResult {
        val cfg = configStore.getConfig()
        val enabled = cfg.friends.values.filter { it.enabled }
        if (enabled.isEmpty()) {
            onLog("No friends selected. Enable friends in the FRIENDS tab.")
            return DispatchResult()
        }

        val today = targetDate?.takeIf { it.isNotBlank() }
            ?: LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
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
        val skipped = enabled.size - pending.size
        val timeoutMs = computeDispatchTimeoutMs(pending.size)
        val records = LinkedHashMap<String, TargetRunRecord>()
        var activeSendTriggered = false
        var activeTarget: FriendTarget? = null
        var activeMessage = ""

        fun summarizeRecords(networkError: Boolean): DispatchResult {
            val sentNames = ArrayList<String>()
            val failedNames = ArrayList<String>()
            val uncertainNames = ArrayList<String>()
            for (rec in records.values) {
                when (rec.outcome) {
                    SendOutcome.SENT -> sentNames.add(rec.target.name)
                    SendOutcome.FAILED_SAFE_TO_RETRY -> failedNames.add(rec.target.name)
                    SendOutcome.UNCERTAIN_AFTER_TRIGGER -> uncertainNames.add(rec.target.name)
                }
            }
            val definiteFailed = failedNames.size
            val uncertainCount = uncertainNames.size
            return DispatchResult(
                sentCount = sentNames.size,
                failedCount = definiteFailed + uncertainCount,
                skippedCount = skipped,
                uncertainSendCount = uncertainCount,
                sessionExpired = false,
                networkError = networkError,
                sentNames = sentNames,
                failedNames = failedNames,
                uncertainNames = uncertainNames
            )
        }

        return try {
            withOffscreenWebView(timeoutMs = timeoutMs) { session ->
                val loaded = loadMessagesPage(session)
                if (!loaded) {
                    val reason = if (session.rendererCrashed.get()) {
                        "WebView renderer crashed while loading TikTok."
                    } else {
                        "Network/timeout loading TikTok messages page."
                    }
                    onLog("${logPrefix}✗ $reason")
                    return@withOffscreenWebView DispatchResult(networkError = true)
                }

                when (verifyAuthenticatedAndWaitForList(session)) {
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

                // Pass 1: Primary dispatch pass
                for (target in pending) {
                    if (session.rendererCrashed.get()) {
                        onLog("${logPrefix}✗ WebView renderer crashed mid-run — scheduling clean retry.")
                        return@withOffscreenWebView summarizeRecords(networkError = true)
                    }
                    val normName = target.name.trim().lowercase()
                    if (normName.isNotEmpty() && !seenNames.add(normName)) {
                        onLog("${logPrefix}Skipping duplicate target entry for ${target.name}.")
                        continue
                    }
                    val msg = batchSequentialMsg ?: configStore.getNextMessage()
                    onLog("${logPrefix}Sending '$msg' to ${target.name}...")
                    activeTarget = target
                    activeMessage = msg

                    val attempt = sendMessageInOpenPage(
                        session = session,
                        userId = target.id,
                        name = target.name,
                        handle = configStore.getConfig().friends[target.id]?.handle ?: target.handle,
                        message = msg,
                        logPrefix = logPrefix,
                        isTest = isTest,
                        onLog = onLog,
                        onSendTriggered = { activeSendTriggered = true },
                        onSendTriggerAborted = { activeSendTriggered = false }
                    )
                    activeSendTriggered = false
                    activeTarget = null

                    records[target.id] = TargetRunRecord(
                        target = target,
                        message = msg,
                        outcome = attempt.outcome,
                        preSendMsgCount = attempt.preSendMsgCount,
                        preSendPreview = attempt.preSendPreview,
                        preSendIndex = attempt.preSendIndex
                    )

                    if (session.rendererCrashed.get()) {
                        onLog("${logPrefix}✗ WebView renderer stopped — deferring remaining chats to retry.")
                        return@withOffscreenWebView summarizeRecords(networkError = true)
                    }
                }

                // Pass 1b: 1x warm in-session retry ONLY for safe pre-trigger failures
                val safeRetryRecords = records.values.filter { it.outcome == SendOutcome.FAILED_SAFE_TO_RETRY }
                if (safeRetryRecords.isNotEmpty() && !session.rendererCrashed.get()) {
                    onLog("${logPrefix}Retrying ${safeRetryRecords.size} safe-failed chat(s) in open session...")
                    evalJs(session, TikTokDomScripts.scriptResetConversationScroll())
                    delay(500)
                    for (rec in safeRetryRecords) {
                        if (session.rendererCrashed.get()) break
                        onLog("${logPrefix}Warm retry '${rec.message}' to ${rec.target.name}...")
                        activeTarget = rec.target
                        activeMessage = rec.message
                        val retryAttempt = sendMessageInOpenPage(
                            session = session,
                            userId = rec.target.id,
                            name = rec.target.name,
                            handle = configStore.getConfig().friends[rec.target.id]?.handle ?: rec.target.handle,
                            message = rec.message,
                            logPrefix = logPrefix,
                            isTest = isTest,
                            onLog = onLog,
                            onSendTriggered = { activeSendTriggered = true },
                            onSendTriggerAborted = { activeSendTriggered = false }
                        )
                        activeSendTriggered = false
                        activeTarget = null
                        rec.outcome = retryAttempt.outcome
                        rec.preSendMsgCount = retryAttempt.preSendMsgCount
                        rec.preSendPreview = retryAttempt.preSendPreview
                        rec.preSendIndex = retryAttempt.preSendIndex
                    }
                }

                // Pass 2: Read-Only Server-Reload Reconciliation for any unconfirmed sends
                val uncertainRecords = records.values.filter { it.outcome == SendOutcome.UNCERTAIN_AFTER_TRIGGER }
                if (uncertainRecords.isNotEmpty() && !session.rendererCrashed.get()) {
                    reconcileUncertainTargetsPass2(
                        session = session,
                        uncertainRecords = uncertainRecords,
                        logPrefix = logPrefix,
                        isTest = isTest,
                        onLog = onLog,
                        onActiveRetryStart = { tgt, msg ->
                            activeTarget = tgt
                            activeMessage = msg
                        },
                        onSendTriggered = { activeSendTriggered = true },
                        onSendTriggerAborted = { activeSendTriggered = false },
                        onActiveRetryEnd = {
                            activeSendTriggered = false
                            activeTarget = null
                        }
                    )
                }

                // Drain in-flight HTTP POSTs before tearing down WebView so final friend never cuts off
                val hadAnySend = records.values.any {
                    it.outcome == SendOutcome.SENT || it.outcome == SendOutcome.UNCERTAIN_AFTER_TRIGGER
                }
                if (hadAnySend && !session.rendererCrashed.get()) {
                    drainInFlightNetwork(session)
                }

                summarizeRecords(networkError = session.rendererCrashed.get())
            }
        } catch (_: TimeoutCancellationException) {
            val inFlightTarget = activeTarget
            if (inFlightTarget != null) {
                val timeoutOutcome = if (activeSendTriggered) {
                    configStore.recordDispatchOutcome(
                        userId = inFlightTarget.id,
                        ok = false,
                        isTest = isTest,
                        failureReason = "timed out",
                        uncertain = true
                    )
                    SendOutcome.UNCERTAIN_AFTER_TRIGGER
                } else {
                    configStore.recordDispatchOutcome(
                        userId = inFlightTarget.id,
                        ok = false,
                        isTest = isTest,
                        failureReason = "timed out",
                        uncertain = false
                    )
                    SendOutcome.FAILED_SAFE_TO_RETRY
                }
                records[inFlightTarget.id] = TargetRunRecord(
                    target = inFlightTarget,
                    message = activeMessage,
                    outcome = timeoutOutcome
                )
            }
            onLog("${logPrefix}✗ Streak dispatch timed out after ${timeoutMs / 1000L}s.")
            summarizeRecords(networkError = true)
        } catch (e: MultiProfileUnsupportedException) {
            onLog("${logPrefix}✗ ${e.message}")
            DispatchResult(failedCount = pending.size, failedNames = pending.map { it.name })
        }
    }

    private enum class ReadOnlyVerdict {
        CONFIRMED_SENT,
        CONFIRMED_NOT_SENT,
        STILL_UNCERTAIN
    }

    private suspend fun reconcileUncertainTargetsPass2(
        session: WebViewSession,
        uncertainRecords: List<TargetRunRecord>,
        logPrefix: String,
        isTest: Boolean,
        onLog: (String) -> Unit,
        onActiveRetryStart: (FriendTarget, String) -> Unit,
        onSendTriggered: () -> Unit,
        onSendTriggerAborted: () -> Unit,
        onActiveRetryEnd: () -> Unit
    ) {
        onLog("${logPrefix}Verifying ${uncertainRecords.size} unconfirmed send(s) via fresh server reload...")
        drainInFlightNetwork(session)

        val reloaded = loadMessagesPage(session)
        if (!reloaded || session.rendererCrashed.get()) {
            onLog("${logPrefix}Reload failed during verification — keeping unconfirmed guard to prevent duplicates.")
            return
        }
        if (verifyAuthenticatedAndWaitForList(session) != PageAuthState.READY) {
            onLog("${logPrefix}Inbox unavailable on verification reload — keeping unconfirmed guard.")
            return
        }
        delay(1000)
        evalJs(session, TikTokDomScripts.scriptResetConversationScroll())
        delay(250)

        for (rec in uncertainRecords) {
            if (session.rendererCrashed.get()) break
            val latestHandle = configStore.getConfig().friends[rec.target.id]?.handle ?: rec.target.handle
            val verdict = inspectUncertainDeliveryReadOnly(session, rec, latestHandle)
            when (verdict) {
                ReadOnlyVerdict.CONFIRMED_SENT -> {
                    configStore.recordDispatchOutcome(
                        userId = rec.target.id,
                        ok = true,
                        isTest = isTest,
                        sentMessage = rec.message
                    )
                    rec.outcome = SendOutcome.SENT
                    onLog("${logPrefix}✓ Verified send to ${rec.target.name} on read-only check")
                }
                ReadOnlyVerdict.CONFIRMED_NOT_SENT -> {
                    configStore.clearSendUncertain(rec.target.id)
                    onLog("${logPrefix}Read-only check confirmed ${rec.target.name} did not receive message — retrying once...")
                    onActiveRetryStart(rec.target, rec.message)
                    val retry = sendMessageInOpenPage(
                        session = session,
                        userId = rec.target.id,
                        name = rec.target.name,
                        handle = latestHandle,
                        message = rec.message,
                        logPrefix = logPrefix,
                        isTest = isTest,
                        onLog = onLog,
                        onSendTriggered = onSendTriggered,
                        onSendTriggerAborted = onSendTriggerAborted
                    )
                    onActiveRetryEnd()
                    rec.outcome = retry.outcome
                }
                ReadOnlyVerdict.STILL_UNCERTAIN -> {
                    onLog("${logPrefix}? Could not prove delivery state for ${rec.target.name} — keeping anti-spam guard.")
                }
            }
        }
    }

    private suspend fun inspectUncertainDeliveryReadOnly(
        session: WebViewSession,
        rec: TargetRunRecord,
        handle: String?
    ): ReadOnlyVerdict {
        evalJs(session, TikTokDomScripts.scriptResetConversationScroll())
        delay(250)
        val row = DomScriptParser.parseConversationRowInspection(
            evalJs(
                session,
                TikTokDomScripts.scriptInspectConversationRow(
                    userId = rec.target.id,
                    name = rec.target.name,
                    handle = handle.orEmpty()
                )
            )
        )

        val msgNorm = rec.message.trim()
        val rowPreview = row.preview.trim()
        val prePreview = rec.preSendPreview?.trim()
        val explicitYouPreview = row.found && isExplicitYouSentPreview(rowPreview, msgNorm)
        if (explicitYouPreview && prePreview != rowPreview) {
            return ReadOnlyVerdict.CONFIRMED_SENT
        }
        // Moving to top of inbox (#0) with matching message preview when previously lower or different preview
        if (row.found && row.index == 0 && rowPreview == msgNorm &&
            ((rec.preSendIndex > 0) || (prePreview != null && prePreview != rowPreview))
        ) {
            return ReadOnlyVerdict.CONFIRMED_SENT
        }

        val selected = findAndClickConversation(session, rec.target.id, rec.target.name, handle)
        if (!selected) return ReadOnlyVerdict.STILL_UNCERTAIN
        val active = waitForConversationActive(session, rec.target.id, rec.target.name, handle)
        if (!active.ok) return ReadOnlyVerdict.STILL_UNCERTAIN

        val reloadedCount = waitForStableMessageCount(session, rec.message)
        if (rec.preSendMsgCount >= 0 && reloadedCount > rec.preSendMsgCount) {
            return ReadOnlyVerdict.CONFIRMED_SENT
        }
        if (explicitYouPreview) {
            return ReadOnlyVerdict.CONFIRMED_SENT
        }

        // Strict proof of non-delivery: valid unchanged bubble count AND unchanged non-"You:" inbox preview
        val bubbleUnchanged = rec.preSendMsgCount >= 0 && reloadedCount >= 0 && reloadedCount == rec.preSendMsgCount
        val previewUnchanged = prePreview != null && row.found && rowPreview == prePreview && !explicitYouPreview
        if (bubbleUnchanged && previewUnchanged) {
            return ReadOnlyVerdict.CONFIRMED_NOT_SENT
        }

        return ReadOnlyVerdict.STILL_UNCERTAIN
    }

    override suspend fun sendTestMessage(
        userId: String,
        name: String,
        message: String,
        onLog: (String) -> Unit
    ): Boolean {
        var activeSendTriggered = false
        return try {
            withOffscreenWebView(timeoutMs = DEFAULT_WEBVIEW_TIMEOUT_MS) { session ->
                val label = name.ifBlank { userId }
                onLog("[TEST] Preparing test message '$message' to $label...")

                val loaded = loadMessagesPage(session)
                if (!loaded) {
                    configStore.recordDispatchOutcome(
                        userId = userId,
                        ok = false,
                        isTest = true,
                        failureReason = if (session.rendererCrashed.get()) "webview crashed" else "page load failed"
                    )
                    onLog("[TEST] ✗ Failed loading TikTok messages page.")
                    return@withOffscreenWebView false
                }

                when (verifyAuthenticatedAndWaitForList(session)) {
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

                val handle = configStore.getConfig().friends[userId]?.handle
                val attempt = sendMessageInOpenPage(
                    session = session,
                    userId = userId,
                    name = label,
                    handle = handle,
                    message = message,
                    logPrefix = "[TEST] ",
                    isTest = true,
                    onLog = onLog,
                    onSendTriggered = { activeSendTriggered = true },
                    onSendTriggerAborted = { activeSendTriggered = false }
                )
                activeSendTriggered = false

                var finalOutcome = attempt.outcome
                if (finalOutcome == SendOutcome.UNCERTAIN_AFTER_TRIGGER && !session.rendererCrashed.get()) {
                    val rec = TargetRunRecord(
                        target = FriendTarget(id = userId, name = label, handle = handle),
                        message = message,
                        outcome = finalOutcome,
                        preSendMsgCount = attempt.preSendMsgCount,
                        preSendPreview = attempt.preSendPreview,
                        preSendIndex = attempt.preSendIndex
                    )
                    reconcileUncertainTargetsPass2(
                        session = session,
                        uncertainRecords = listOf(rec),
                        logPrefix = "[TEST] ",
                        isTest = true,
                        onLog = onLog,
                        onActiveRetryStart = { _, _ -> },
                        onSendTriggered = { activeSendTriggered = true },
                        onSendTriggerAborted = { activeSendTriggered = false },
                        onActiveRetryEnd = { activeSendTriggered = false }
                    )
                    finalOutcome = rec.outcome
                }

                if ((finalOutcome == SendOutcome.SENT || finalOutcome == SendOutcome.UNCERTAIN_AFTER_TRIGGER) &&
                    !session.rendererCrashed.get()
                ) {
                    drainInFlightNetwork(session)
                }

                finalOutcome == SendOutcome.SENT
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
        } catch (e: MultiProfileUnsupportedException) {
            onLog("[TEST] ✗ ${e.message}")
            false
        }
    }

    private enum class SendOutcome {
        SENT,
        FAILED_SAFE_TO_RETRY,
        UNCERTAIN_AFTER_TRIGGER
    }

    private data class AttemptResult(
        val outcome: SendOutcome,
        val preSendMsgCount: Int = -1,
        val preSendPreview: String? = null,
        val preSendIndex: Int = -1
    )

    private suspend fun sendMessageInOpenPage(
        session: WebViewSession,
        userId: String,
        name: String,
        handle: String?,
        message: String,
        logPrefix: String,
        isTest: Boolean,
        onLog: (String) -> Unit,
        onSendTriggered: () -> Unit = {},
        onSendTriggerAborted: () -> Unit = {}
    ): AttemptResult {
        if (session.rendererCrashed.get()) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "webview crashed"
            )
            return AttemptResult(SendOutcome.FAILED_SAFE_TO_RETRY)
        }

        val preRow = DomScriptParser.parseConversationRowInspection(
            evalJs(session, TikTokDomScripts.scriptInspectConversationRow(userId, name, handle.orEmpty()))
        )
        val preSendPreview = if (preRow.found) preRow.preview else null
        val preSendIndex = if (preRow.found) preRow.index else -1

        val selected = findAndClickConversation(session, userId, name, handle)
        if (!selected) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = if (session.rendererCrashed.get()) "webview crashed" else "chat not found"
            )
            onLog("${logPrefix}✗ Could not find conversation for $name")
            return AttemptResult(SendOutcome.FAILED_SAFE_TO_RETRY, preSendPreview = preSendPreview, preSendIndex = preSendIndex)
        }

        val activeCheck = waitForConversationActive(session, userId, name, handle)
        if (!activeCheck.ok) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "wrong chat open"
            )
            onLog("${logPrefix}✗ Refused to send to $name — active chat stayed on '${activeCheck.detail}'")
            return AttemptResult(SendOutcome.FAILED_SAFE_TO_RETRY, preSendPreview = preSendPreview, preSendIndex = preSendIndex)
        }

        val editorReady = waitForInputEditor(session)
        if (!editorReady) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "input not loaded"
            )
            onLog("${logPrefix}✗ Chat input box did not load for $name")
            return AttemptResult(SendOutcome.FAILED_SAFE_TO_RETRY, preSendPreview = preSendPreview, preSendIndex = preSendIndex)
        }

        // Give React / Draft.js a brief moment to finish resetting composer state after chat switch
        delay(350)

        // Step 1a: Focus composer first so Draft.js attaches SelectionState, then try paste (up to 2 attempts)
        var insertDetail = "none"
        var hasText = false
        for (pasteAttempt in 1..2) {
            evalJs(session, TikTokDomScripts.SCRIPT_FOCUS_COMPOSER)
            delay(if (pasteAttempt == 1) 120L else 220L)
            val pasteRes = DomScriptParser.parseTypeAndSendResult(
                evalJs(session, TikTokDomScripts.scriptInsertViaPaste(message))
            )
            delay(350)
            val afterPaste = DomScriptParser.parseComposerTextResult(
                evalJs(session, TikTokDomScripts.scriptCheckComposerHasText(message))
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
                evalJs(session, TikTokDomScripts.scriptInsertViaExecCommand(message))
            )
            delay(250)
            val afterExec = DomScriptParser.parseComposerTextResult(
                evalJs(session, TikTokDomScripts.scriptCheckComposerHasText(message))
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
                evalJs(session, TikTokDomScripts.scriptInsertViaBeforeInput(message))
            )
            delay(250)
            val afterBeforeInput = DomScriptParser.parseComposerTextResult(
                evalJs(session, TikTokDomScripts.scriptCheckComposerHasText(message))
            )
            if (afterBeforeInput.present) {
                hasText = true
                insertDetail = beforeInputRes.detail
            } else {
                insertDetail = "${beforeInputRes.detail}/${afterBeforeInput.detail}"
            }
        }

        // Step 1c: Clear composer in JS first, then try native Android InputConnection fallback
        if (!hasText && !session.rendererCrashed.get()) {
            evalJs(session, TikTokDomScripts.SCRIPT_CLEAR_AND_FOCUS_COMPOSER)
            delay(100)
            commitTextViaInputConnection(session.webView, message)
            delay(250)
            val afterNative = DomScriptParser.parseComposerTextResult(
                evalJs(session, TikTokDomScripts.scriptCheckComposerHasText(message))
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
                failureReason = if (session.rendererCrashed.get()) "webview crashed" else "type failed"
            )
            onLog("${logPrefix}✗ Could not type message for $name ($insertDetail)")
            return AttemptResult(SendOutcome.FAILED_SAFE_TO_RETRY, preSendPreview = preSendPreview, preSendIndex = preSendIndex)
        }

        // Let React 18 / Draft.js finish enabling Send button, wait for chat history to stabilize, and tag existing bubbles
        delay(350)
        val beforeMsgCount = waitForStableMessageCount(session, message)
        evalJs(session, TikTokDomScripts.scriptCountChatMessageMatches(message, markExisting = true))

        // Confirm draft is still intact before marking uncertain and firing Send
        val preSendCheck = DomScriptParser.parseComposerTextResult(
            evalJs(session, TikTokDomScripts.scriptCheckComposerHasText(message))
        )
        if (!preSendCheck.present) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "draft cleared before send"
            )
            onLog("${logPrefix}✗ Draft disappeared before send for $name (${preSendCheck.detail})")
            return AttemptResult(
                outcome = SendOutcome.FAILED_SAFE_TO_RETRY,
                preSendMsgCount = beforeMsgCount,
                preSendPreview = preSendPreview,
                preSendIndex = preSendIndex
            )
        }

        // Re-verify active chat header right before firing Send so a late chat switch can never send to the wrong person
        val finalHeaderCheck = DomScriptParser.parseActiveHeaderResult(
            evalJs(session, TikTokDomScripts.SCRIPT_GET_ACTIVE_CHAT_HEADER)
        )
        if (!DomScriptParser.doesHeaderMatchTarget(finalHeaderCheck, name, handle)) {
            val shown = if (finalHeaderCheck.found) finalHeaderCheck.name else {
                val d = finalHeaderCheck.diag.takeIf { it.isNotBlank() }?.let { ":$it" }.orEmpty()
                "header-unavailable$d"
            }
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "chat changed before send"
            )
            onLog("${logPrefix}✗ Refused to send to $name — active chat changed to '$shown' before send")
            return AttemptResult(
                outcome = SendOutcome.FAILED_SAFE_TO_RETRY,
                preSendMsgCount = beforeMsgCount,
                preSendPreview = preSendPreview,
                preSendIndex = preSendIndex
            )
        }

        // Persist per-friend uncertainty immediately BEFORE firing Send so mid-send timeout never duplicates
        configStore.markSendUncertain(userId)
        onSendTriggered()

        // Step 2: Fire strictly ONE send trigger (explicit Send button OR single Enter fallback)
        val sendRes = DomScriptParser.parseTypeAndSendResult(
            evalJs(session, TikTokDomScripts.SCRIPT_TRIGGER_SEND)
        )
        if (!sendRes.ok || sendRes.detail == "already-cleared") {
            if (!session.rendererCrashed.get()) {
                onSendTriggerAborted()
                configStore.clearSendUncertain(userId)
                configStore.recordDispatchOutcome(
                    userId = userId,
                    ok = false,
                    isTest = isTest,
                    failureReason = "send trigger aborted"
                )
                onLog("${logPrefix}✗ Send trigger aborted for $name (${sendRes.detail})")
                return AttemptResult(
                    outcome = SendOutcome.FAILED_SAFE_TO_RETRY,
                    preSendMsgCount = beforeMsgCount,
                    preSendPreview = preSendPreview,
                    preSendIndex = preSendIndex
                )
            }
        }

        // Step 3: Verify delivery via composer clearing, untagged new bubble (virtualized-safe), or count increase
        var delivery = waitForDeliveryConfirmed(session, message, beforeMsgCount, timeoutMs = 3_500L)
        var usedNativeEnter = false
        if (!delivery.confirmed && !session.rendererCrashed.get()) {
            // Re-focus editor box in JS before single native KEYCODE_ENTER fallback so focus isn't on Send button
            evalJs(session, TikTokDomScripts.SCRIPT_FOCUS_COMPOSER)
            delay(100)
            usedNativeEnter = true
            dispatchNativeEnterKey(session.webView)
            delivery = waitForDeliveryConfirmed(session, message, beforeMsgCount, timeoutMs = 2_500L)
        }

        return if (delivery.confirmed) {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = true,
                isTest = isTest,
                sentMessage = message
            )
            onLog("${logPrefix}✓ Sent streak to $name (${delivery.via})")
            delay(450)
            AttemptResult(
                outcome = SendOutcome.SENT,
                preSendMsgCount = beforeMsgCount,
                preSendPreview = preSendPreview,
                preSendIndex = preSendIndex
            )
        } else {
            configStore.recordDispatchOutcome(
                userId = userId,
                ok = false,
                isTest = isTest,
                failureReason = "unconfirmed",
                uncertain = true
            )
            val diag = "type=$insertDetail, send=${sendRes.detail}${if (usedNativeEnter) "+nativeEnter" else ""}, msgs=$beforeMsgCount->${delivery.afterMsgCount}, rem='${delivery.remaining}'"
            onLog("${logPrefix}? Unconfirmed send for $name ($diag)")
            AttemptResult(
                outcome = SendOutcome.UNCERTAIN_AFTER_TRIGGER,
                preSendMsgCount = beforeMsgCount,
                preSendPreview = preSendPreview,
                preSendIndex = preSendIndex
            )
        }
    }

    private suspend fun waitForConversationActive(
        session: WebViewSession,
        userId: String,
        targetName: String,
        targetHandle: String?,
        timeoutMs: Long = 3_500L
    ): DomScriptParser.ActionBoolResult {
        delay(350)
        val deadline = System.currentTimeMillis() + timeoutMs
        var sawAnyHeader = false
        var lastHeaderName = ""
        var lastDiag = ""
        while (System.currentTimeMillis() < deadline && !session.rendererCrashed.get()) {
            val header = DomScriptParser.parseActiveHeaderResult(
                evalJs(session, TikTokDomScripts.SCRIPT_GET_ACTIVE_CHAT_HEADER)
            )
            if (header.found) {
                sawAnyHeader = true
                lastHeaderName = header.name
                if (DomScriptParser.doesHeaderMatchTarget(header, targetName, targetHandle)) {
                    val isRealConvId = !userId.startsWith("chat_") && !userId.startsWith("contact_")
                    if (header.handle.isNotBlank() || isRealConvId) {
                        configStore.updateFriendIdentity(
                            userId = userId,
                            handle = header.handle.ifBlank { null },
                            latestName = if (isRealConvId) header.name else null
                        )
                    }
                    return DomScriptParser.ActionBoolResult(true, header.name)
                }
            } else if (header.diag.isNotBlank()) {
                lastDiag = header.diag
            }
            delay(200)
        }
        val unavailableDetail = if (lastDiag.isNotBlank()) "header-unavailable:$lastDiag" else "header-unavailable"
        return DomScriptParser.ActionBoolResult(
            ok = false,
            detail = if (sawAnyHeader) lastHeaderName else unavailableDetail
        )
    }

    private suspend fun waitForInputEditor(session: WebViewSession, timeoutMs: Long = 5_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !session.rendererCrashed.get()) {
            val ready = DomScriptParser.parseReadyCheck(
                evalJs(session, TikTokDomScripts.SCRIPT_HAS_INPUT_EDITOR)
            )
            if (ready) return true
            delay(250)
        }
        return false
    }

    private suspend fun waitForStableMessageCount(
        session: WebViewSession,
        expectedMessage: String,
        maxWaitMs: Long = 1_600L
    ): Int {
        val deadline = System.currentTimeMillis() + maxWaitMs
        var prev = DomScriptParser.parseMessageSnapshot(
            evalJs(session, TikTokDomScripts.scriptCountChatMessageMatches(expectedMessage))
        )
        while (System.currentTimeMillis() < deadline && !session.rendererCrashed.get()) {
            delay(400)
            val cur = DomScriptParser.parseMessageSnapshot(
                evalJs(session, TikTokDomScripts.scriptCountChatMessageMatches(expectedMessage))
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
        session: WebViewSession,
        expectedMessage: String,
        beforeMsgCount: Int,
        timeoutMs: Long = 2_500L
    ): DeliveryCheck {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastRemaining = "timeout"
        var lastCount = beforeMsgCount
        while (System.currentTimeMillis() < deadline && !session.rendererCrashed.get()) {
            val cleared = DomScriptParser.parseInputClearedDetail(
                evalJs(session, TikTokDomScripts.scriptVerifyInputCleared(expectedMessage))
            )
            lastRemaining = cleared.remaining
            if (cleared.cleared) {
                return DeliveryCheck(confirmed = true, via = "cleared", remaining = "", afterMsgCount = lastCount)
            }
            val snap = DomScriptParser.parseMessageSnapshot(
                evalJs(session, TikTokDomScripts.scriptCountChatMessageMatches(expectedMessage, markExisting = false))
            )
            if (snap.count >= 0) {
                lastCount = snap.count
                if (snap.untaggedCount > 0) {
                    return DeliveryCheck(
                        confirmed = true,
                        via = "new-bubble",
                        remaining = cleared.remaining,
                        afterMsgCount = snap.count
                    )
                }
                if (beforeMsgCount >= 0 && snap.count > beforeMsgCount) {
                    return DeliveryCheck(
                        confirmed = true,
                        via = "chat-bubble",
                        remaining = cleared.remaining,
                        afterMsgCount = snap.count
                    )
                }
            }
            delay(250)
        }
        return DeliveryCheck(confirmed = false, remaining = lastRemaining, afterMsgCount = lastCount)
    }

    private suspend fun drainInFlightNetwork(
        session: WebViewSession,
        minSettleMs: Long = MIN_POST_SEND_DRAIN_MS,
        maxWaitMs: Long = MAX_POST_SEND_DRAIN_MS
    ) {
        if (session.rendererCrashed.get()) return
        delay(minSettleMs)
        val deadline = System.currentTimeMillis() + (maxWaitMs - minSettleMs).coerceAtLeast(0L)
        while (System.currentTimeMillis() < deadline && !session.rendererCrashed.get()) {
            val state = DomScriptParser.parseNetworkFlightState(
                evalJs(session, TikTokDomScripts.SCRIPT_GET_NETWORK_FLIGHT_STATE)
            )
            if (!state.installed || state.inFlight <= 0) {
                return
            }
            delay(250)
        }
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
        session: WebViewSession,
        userId: String,
        name: String,
        handle: String?,
        maxScrolls: Int = MAX_INBOX_SCAN_SCROLLS
    ): Boolean {
        val cleanHandle = handle.orEmpty()
        if (scanAndClickConversation(session, userId, name, cleanHandle, allowTruncatedPrefix = false, maxScrolls = maxScrolls)) {
            return true
        }
        if (name.trim().length >= 4 &&
            scanAndClickConversation(session, userId, name, cleanHandle, allowTruncatedPrefix = true, maxScrolls = maxScrolls)
        ) {
            return true
        }
        evalJs(session, TikTokDomScripts.scriptResetConversationScroll())
        return false
    }

    private suspend fun scanAndClickConversation(
        session: WebViewSession,
        userId: String,
        name: String,
        handle: String,
        allowTruncatedPrefix: Boolean,
        maxScrolls: Int
    ): Boolean {
        if (session.rendererCrashed.get()) return false
        if (!allowTruncatedPrefix && DomScriptParser.parseSelectResult(
                evalJs(session, TikTokDomScripts.scriptSelectConversation(userId, name, allowTruncatedPrefix = false, handle = handle))
            )
        ) {
            return true
        }

        evalJs(session, TikTokDomScripts.scriptResetConversationScroll())
        delay(250)
        if (DomScriptParser.parseSelectResult(
                evalJs(session, TikTokDomScripts.scriptSelectConversation(userId, name, allowTruncatedPrefix, handle = handle))
            )
        ) {
            return true
        }

        var endRetries = 0
        for (step in 1..maxScrolls) {
            if (session.rendererCrashed.get()) return false
            val scrollRes = DomScriptParser.parseScrollResult(
                evalJs(session, TikTokDomScripts.scriptScrollConversationList(400))
            )
            delay(400)
            if (DomScriptParser.parseSelectResult(
                    evalJs(session, TikTokDomScripts.scriptSelectConversation(userId, name, allowTruncatedPrefix, handle = handle))
                )
            ) {
                return true
            }
            if (scrollRes.atEnd || !scrollRes.scrolled) {
                if (endRetries < MAX_SCROLL_END_RETRIES) {
                    endRetries++
                    delay(800)
                    if (DomScriptParser.parseSelectResult(
                            evalJs(session, TikTokDomScripts.scriptSelectConversation(userId, name, allowTruncatedPrefix, handle = handle))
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

    private suspend fun verifyAuthenticatedAndWaitForList(session: WebViewSession): PageAuthState {
        if (session.rendererCrashed.get()) return PageAuthState.LOAD_FAILED
        checkLoginStateOrNullIfExpired(session) ?: return PageAuthState.SESSION_EXPIRED

        val listReady = waitForConversationList(session)
        if (session.rendererCrashed.get()) return PageAuthState.LOAD_FAILED
        val recheck = checkLoginStateOrNullIfExpired(session) ?: return PageAuthState.SESSION_EXPIRED

        if (listReady || recheck.hasPositiveSignal) {
            sessionStore.markAuthenticated()
            if (onSelfHandleDetected != null && !session.rendererCrashed.get()) {
                val detected = DomScriptParser.parseSelfHandle(
                    evalJs(session, TikTokDomScripts.SCRIPT_DETECT_SELF_HANDLE)
                )
                if (!detected.isNullOrBlank()) {
                    onSelfHandleDetected.invoke(detected)
                }
            }
            return PageAuthState.READY
        }
        return PageAuthState.LOAD_FAILED
    }

    private suspend fun checkLoginStateOrNullIfExpired(session: WebViewSession): DomScriptParser.LoginCheckResult? {
        if (session.rendererCrashed.get()) return DomScriptParser.LoginCheckResult(onLoginPage = false, hasPositiveSignal = false)
        val currentUrl = withContext(Dispatchers.Main) {
            runCatching { session.webView.url.orEmpty().lowercase() }.getOrDefault("")
        }
        if (currentUrl.contains("login")) {
            sessionStore.markSessionExpired()
            return null
        }

        val check = DomScriptParser.parseLoginCheck(
            evalJs(session, TikTokDomScripts.SCRIPT_CHECK_LOGIN_STATE)
        )
        if (check.onLoginPage) {
            sessionStore.markSessionExpired()
            return null
        }
        return check
    }

    private suspend fun waitForConversationList(session: WebViewSession, timeoutMs: Long = 15_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !session.rendererCrashed.get()) {
            val ready = DomScriptParser.parseReadyCheck(
                evalJs(session, TikTokDomScripts.SCRIPT_HAS_CONVERSATION_LIST)
            )
            if (ready) return true
            delay(500)
        }
        return false
    }

    private fun createCrashSafeIdleClient(crashedFlag: AtomicBoolean): WebViewClient =
        object : WebViewClient() {
            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                crashedFlag.set(true)
                return true
            }
        }

    private suspend fun loadMessagesPage(session: WebViewSession, timeoutMs: Long = 30_000L): Boolean {
        if (session.rendererCrashed.get()) return false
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

                    session.webView.webViewClient = object : WebViewClient() {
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

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?
                        ): Boolean {
                            session.rendererCrashed.set(true)
                            finish(false)
                            return true
                        }
                    }
                    session.webView.loadUrl(TikTokDomScripts.TIKTOK_MESSAGES_URL)
                }
            }
        } ?: false
        if (ok && !session.rendererCrashed.get()) {
            delay(1500) // Allow SPA hydration after initial page finish
            evalJs(session, TikTokDomScripts.SCRIPT_INSTALL_NETWORK_OBSERVER)
        }
        return ok && !session.rendererCrashed.get()
    }

    private suspend fun evalJs(session: WebViewSession, script: String): String? {
        if (session.rendererCrashed.get()) return null
        return withTimeoutOrNull(10_000L) {
            withContext(Dispatchers.Main) {
                if (session.rendererCrashed.get()) return@withContext null
                suspendCancellableCoroutine<String?> { cont ->
                    try {
                        session.webView.evaluateJavascript(script) { value ->
                            if (cont.isActive) cont.resume(value)
                        }
                    } catch (_: Throwable) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun <T> withOffscreenWebView(
        timeoutMs: Long = DEFAULT_WEBVIEW_TIMEOUT_MS,
        block: suspend (WebViewSession) -> T
    ): T {
        val crashedFlag = AtomicBoolean(false)
        val session = withContext(Dispatchers.Main) {
            val wv = WebView(appContext)
            // Apply isolated Chromium profile BEFORE touching WebView settings or navigation
            val cm = try {
                WebViewProfileSupport.applyProfileIfConfigured(wv, profileName)
            } catch (t: Throwable) {
                runCatching { wv.destroy() }
                throw t
            }
            wv.apply {
                isFocusable = true
                isFocusableInTouchMode = true
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.databaseEnabled = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = false
                settings.userAgentString = TikTokDomScripts.DESKTOP_USER_AGENT
                settings.cacheMode = WebSettings.LOAD_DEFAULT
                webViewClient = createCrashSafeIdleClient(crashedFlag)
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(this, true)
                // Scale offscreen desktop viewport by screen density so high-DPI phones (2.5x-3.5x)
                // still render a full ~1080x800 CSS-px desktop inbox instead of a squished mobile sliver.
                val density = appContext.resources.displayMetrics.density.coerceIn(1f, 3.5f)
                val physW = (1080f * density).toInt().coerceIn(1080, 3240)
                val physH = (800f * density).toInt().coerceIn(800, 2400)
                val widthSpec = View.MeasureSpec.makeMeasureSpec(physW, View.MeasureSpec.EXACTLY)
                val heightSpec = View.MeasureSpec.makeMeasureSpec(physH, View.MeasureSpec.EXACTLY)
                measure(widthSpec, heightSpec)
                layout(0, 0, physW, physH)
                onResume()
                resumeTimers()
                requestFocus()
            }
            WebViewSession(wv, cm, crashedFlag)
        }
        return try {
            withTimeout(timeoutMs) {
                block(session)
            }
        } finally {
            withContext(Dispatchers.Main + NonCancellable) {
                runCatching { session.cookieManager.flush() }
                if (!session.rendererCrashed.get()) {
                    runCatching { session.webView.webViewClient = createCrashSafeIdleClient(session.rendererCrashed) }
                    runCatching { session.webView.stopLoading() }
                    runCatching { session.webView.loadUrl("about:blank") }
                }
                runCatching { session.webView.onPause() }
                runCatching { session.webView.removeAllViews() }
                runCatching { session.webView.destroy() }
            }
        }
    }

    companion object {
        private const val MAX_INBOX_SCAN_SCROLLS = 15
        private const val MAX_SCROLL_END_RETRIES = 2
        const val DEFAULT_WEBVIEW_TIMEOUT_MS = 180_000L
        const val MAX_DYNAMIC_WEBVIEW_TIMEOUT_MS = 330_000L
        private const val MIN_POST_SEND_DRAIN_MS = 1_200L
        private const val MAX_POST_SEND_DRAIN_MS = 3_500L

        fun computeDispatchTimeoutMs(pendingCount: Int): Long {
            val scaled = 90_000L + pendingCount.coerceAtLeast(1).toLong() * 18_000L
            return scaled.coerceIn(DEFAULT_WEBVIEW_TIMEOUT_MS, MAX_DYNAMIC_WEBVIEW_TIMEOUT_MS)
        }

        fun isExplicitYouSentPreview(preview: String, expectedMessage: String): Boolean {
            val cleanPrev = preview.trim()
            val cleanMsg = expectedMessage.trim()
            if (cleanPrev.isEmpty() || cleanMsg.isEmpty()) return false
            if (!cleanPrev.startsWith("You:", ignoreCase = true)) return false
            val body = cleanPrev.substring(4).trim()
            return body == cleanMsg
        }
    }
}
