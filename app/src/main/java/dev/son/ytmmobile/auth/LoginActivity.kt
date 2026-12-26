// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile.auth

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.son.ytmmobile.R
import java.net.URI

object LoginHosts {
    const val HOME_URL = "https://music.youtube.com/"
    const val SIGN_IN_URL = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F"

    private val exactAllowed = setOf(
        "music.youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "accounts.google.com",
        "accounts.youtube.com",
        "consent.google.com",
        "consent.youtube.com",
        "myaccount.google.com",
        "gds.google.com",
        "ogs.google.com",
        "families.google.com",
        "ssl.gstatic.com",
    )
    private val regionalAccounts = Regex("""^accounts\.google\.[a-z]{2,3}(\.[a-z]{2})?$""")

    fun allowedHost(url: String?): String? {
        if (url.isNullOrBlank() || '\\' in url) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.port != -1 || uri.rawUserInfo != null) return null
        val host = uri.host?.lowercase() ?: return null
        if (uri.rawAuthority?.lowercase() != host) return null
        return host.takeIf { it in exactAllowed || regionalAccounts.matches(it) }
    }
}

/**
 * In-process handoff so captured cookies never traverse Binder/Intent logs.
 */
object LoginHandoff {
    @Volatile
    private var pending: String? = null

    fun put(cookie: String) {
        pending = cookie
    }

    fun take(): String? {
        val value = pending
        pending = null
        return value
    }
}

class LoginActivity : ComponentActivity() {
    private lateinit var browser: WebView
    private lateinit var statusView: TextView
    private lateinit var doneButton: Button
    private var finished = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(17, 18, 24))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val area = insets.getInsets(
                WindowInsetsCompat.Type.systemBars()
                    or WindowInsetsCompat.Type.ime()
                    or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(area.left, area.top, area.right, area.bottom)
            insets
        }

        val bar = LinearLayout(this).apply { setPadding(8, 6, 8, 6) }
        fun addAction(label: String, block: () -> Unit): Button = Button(this).apply {
            isAllCaps = false
            text = label
            textSize = 13f
            setOnClickListener { block() }
            bar.addView(this, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        addAction(getString(R.string.cancel)) { finish() }
        addAction(getString(R.string.reload)) { browser.reload() }
        doneButton = addAction(getString(R.string.login_confirm_done)) { checkAndComplete(manual = true) }
        root.addView(bar)

        statusView = TextView(this).apply {
            setPadding(24, 6, 24, 10)
            setTextColor(Color.WHITE)
            textSize = 13f
            text = getString(R.string.login_hint)
        }
        root.addView(statusView)

        browser = WebView(this)
        root.addView(browser, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        browser.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = true
        }
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        // Cross-domain sign-in handoff (accounts.google.com -> accounts.youtube.com -> music.youtube.com)
        cm.setAcceptThirdPartyCookies(browser, true)

        browser.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val target = request.url.toString()
                if (LoginHosts.allowedHost(target) != null) return false
                statusView.text = getString(R.string.login_blocked_host)
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                val host = LoginHosts.allowedHost(url)
                if (host == null) {
                    view.stopLoading()
                    statusView.text = getString(R.string.login_blocked_host)
                } else {
                    statusView.text = host
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (LoginHosts.allowedHost(url) == "music.youtube.com") {
                    checkAndComplete(manual = false)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    statusView.text = getString(R.string.login_page_error)
                }
            }
        }

        onBackPressedDispatcher.addCallback(this) {
            if (browser.canGoBack()) browser.goBack() else finish()
        }

        browser.loadUrl(LoginHosts.SIGN_IN_URL)
    }

    private fun checkAndComplete(manual: Boolean) {
        if (finished) return
        val cm = CookieManager.getInstance()
        cm.flush()
        val merged = Session.mergeCookieStrings(
            cm.getCookie("https://www.youtube.com"),
            cm.getCookie("https://music.youtube.com"),
        )
        val probe = Session(cookie = merged)
        if (probe.hasAuthCookie()) {
            finished = true
            LoginHandoff.put(merged)
            setResult(Activity.RESULT_OK)
            finish()
        } else if (manual) {
            statusView.text = getString(R.string.login_not_signed_in_yet)
        }
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        browser.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        browser.onResume()
    }

    override fun onDestroy() {
        CookieManager.getInstance().flush()
        browser.stopLoading()
        browser.webViewClient = WebViewClient()
        browser.clearHistory()
        browser.clearCache(false)
        (browser.parent as? LinearLayout)?.removeView(browser)
        browser.destroy()
        super.onDestroy()
    }
}
