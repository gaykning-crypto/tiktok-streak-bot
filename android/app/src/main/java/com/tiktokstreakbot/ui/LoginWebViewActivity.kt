package com.tiktokstreakbot.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.os.Message
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.tiktokstreakbot.TikTokStreakApp
import com.tiktokstreakbot.data.AuthState
import com.tiktokstreakbot.engine.DomScriptParser
import com.tiktokstreakbot.engine.TikTokDomScripts
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LoginWebViewActivity : ComponentActivity() {

    private var webView: WebView? = null
    private var popupDialog: AlertDialog? = null
    private var loginCompleted = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val wv = webView
                    if (wv != null && wv.canGoBack()) {
                        wv.goBack()
                    } else {
                        setResult(RESULT_CANCELED)
                        finish()
                    }
                }
            }
        )

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#1A1A1A"))
            setPadding(24, 24, 24, 24)
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = "LOGIN TO TIKTOK"
            setTextColor(Color.WHITE)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val cancelBtn = Button(this).apply {
            text = "CANCEL"
            setBackgroundColor(Color.parseColor("#2B2B2B"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                setResult(RESULT_CANCELED)
                finish()
            }
        }

        topBar.addView(title)
        topBar.addView(cancelBtn)

        val wv = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            configureLoginWebView(this)
        }
        webView = wv

        root.addView(topBar)
        root.addView(wv)
        setContentView(root)

        val app = application as TikTokStreakApp
        val shouldClearCookies = intent.getBooleanExtra(EXTRA_CLEAR_COOKIES, false) ||
            app.sessionStore.authState.value == AuthState.SESSION_EXPIRED

        if (shouldClearCookies) {
            runCatching { WebStorage.getInstance().deleteAllData() }
            val cleared = runCatching {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies {
                    runCatching { cm.flush() }
                    wv.post {
                        if (!isFinishing && !isDestroyed) {
                            wv.loadUrl(TikTokDomScripts.TIKTOK_MESSAGES_URL)
                            startLoginPolling(wv)
                        }
                    }
                }
            }.isSuccess
            if (!cleared) {
                wv.loadUrl(TikTokDomScripts.TIKTOK_MESSAGES_URL)
                startLoginPolling(wv)
            }
        } else {
            wv.loadUrl(TikTokDomScripts.TIKTOK_MESSAGES_URL)
            startLoginPolling(wv)
        }
    }

    private fun createCrashSafeIdleClient(): WebViewClient = object : WebViewClient() {
        override fun onRenderProcessGone(
            view: WebView?,
            detail: RenderProcessGoneDetail?
        ): Boolean = true
    }

    private fun createSafeLoginWebViewClient(): WebViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            val scheme = request?.url?.scheme?.lowercase() ?: return false
            // Allow standard http(s)/about navigations; block custom schemes (tiktok://, intent://, etc.)
            return scheme != "http" && scheme != "https" && scheme != "about"
        }

        override fun onRenderProcessGone(
            view: WebView?,
            detail: RenderProcessGoneDetail?
        ): Boolean {
            val app = application as? TikTokStreakApp
            app?.logStore?.append("✗ Login browser renderer stopped — tap LOGIN to retry.")
            if (!isFinishing && !isDestroyed) {
                setResult(RESULT_CANCELED)
                finish()
            }
            return true
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureLoginWebView(target: WebView) {
        target.settings.javaScriptEnabled = true
        target.settings.domStorageEnabled = true
        target.settings.databaseEnabled = true
        target.settings.useWideViewPort = true
        target.settings.loadWithOverviewMode = true
        target.settings.setSupportZoom(true)
        target.settings.builtInZoomControls = true
        target.settings.displayZoomControls = false
        target.settings.userAgentString = TikTokDomScripts.DESKTOP_USER_AGENT
        target.settings.javaScriptCanOpenWindowsAutomatically = true
        target.settings.setSupportMultipleWindows(true)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(target, true)

        target.webViewClient = createSafeLoginWebViewClient()
        target.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                if (isFinishing || isDestroyed) return false
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false

                lateinit var dialogRef: AlertDialog
                val popupHeight = (resources.displayMetrics.heightPixels * 0.75f).toInt().coerceAtLeast(480)
                val popupContainer = FrameLayout(this@LoginWebViewActivity).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        popupHeight
                    )
                }
                val popup = WebView(this@LoginWebViewActivity).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        popupHeight
                    )
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.setSupportZoom(true)
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    settings.userAgentString = TikTokDomScripts.DESKTOP_USER_AGENT
                    isFocusable = true
                    isFocusableInTouchMode = true
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)
                    webViewClient = createSafeLoginWebViewClient()
                    webChromeClient = object : WebChromeClient() {
                        override fun onCloseWindow(window: WebView?) {
                            dialogRef.dismiss()
                        }
                    }
                }
                popupContainer.addView(popup)

                popupDialog?.dismiss()
                dialogRef = AlertDialog.Builder(this@LoginWebViewActivity)
                    .setView(popupContainer)
                    .setNegativeButton("Close") { d, _ -> d.dismiss() }
                    .setOnDismissListener {
                        if (popupDialog === dialogRef) {
                            popupDialog = null
                        }
                        runCatching { popup.webViewClient = createCrashSafeIdleClient() }
                        runCatching { popup.webChromeClient = null }
                        runCatching { popup.stopLoading() }
                        runCatching { popup.loadUrl("about:blank") }
                        runCatching { (popup.parent as? ViewGroup)?.removeView(popup) }
                        runCatching { popup.destroy() }
                    }
                    .show()
                dialogRef.window?.clearFlags(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                )
                popup.requestFocus()
                popupDialog = dialogRef

                transport.webView = popup
                resultMsg.sendToTarget()
                return true
            }
        }
    }

    private fun startLoginPolling(wv: WebView) {
        val app = application as TikTokStreakApp
        lifecycleScope.launch {
            while (isActive && !loginCompleted) {
                delay(1000L)
                if (isFinishing || isDestroyed) break
                wv.evaluateJavascript(TikTokDomScripts.SCRIPT_CHECK_LOGIN_STATE) { raw ->
                    if (loginCompleted || isFinishing || isDestroyed) return@evaluateJavascript
                    val check = DomScriptParser.parseLoginCheck(raw)
                    if (check.hasPositiveSignal && app.sessionStore.hasValidSessionCookie()) {
                        loginCompleted = true
                        popupDialog?.dismiss()
                        runCatching { CookieManager.getInstance().flush() }
                        app.sessionStore.markAuthenticated()
                        app.logStore.append("✓ TikTok login successful! Syncing inbox...")
                        setResult(RESULT_OK)
                        finish()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        runCatching { webView?.onResume() }
    }

    override fun onPause() {
        runCatching { webView?.onPause() }
        super.onPause()
    }

    override fun onDestroy() {
        popupDialog?.dismiss()
        popupDialog = null
        webView?.let { wv ->
            runCatching { CookieManager.getInstance().flush() }
            runCatching { wv.webViewClient = createCrashSafeIdleClient() }
            runCatching { wv.webChromeClient = null }
            runCatching { wv.stopLoading() }
            runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
            runCatching { wv.destroy() }
        }
        webView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CLEAR_COOKIES = "clear_cookies"
    }
}
