package com.aydin.downloader

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.net.Uri
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.util.concurrent.Executor
import android.os.Handler
import android.os.Looper

class FirefoxSignInActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var webView: WebView
    private lateinit var status: TextView
    private var api: SpiderCoreApi? = null
    private var proxyApplied = false
    private var sessionStarted = false
    private var finishedSignIn = false
    private var signInId = ""

    private val poll = object : Runnable {
        override fun run() {
            val current = api ?: return
            val id = signInId
            if (id.isBlank() || finishedSignIn) return
            Thread({
                val result = runCatching { current.signInState(id) }
                main.post {
                    result.onSuccess { state ->
                        when (state.step) {
                            "done" -> {
                                finishedSignIn = true
                                status.text = "حساب Firefox با موفقیت به AYDIN اضافه شد."
                                closeSignInProxy()
                                main.postDelayed({ setResult(RESULT_OK); finish() }, 1400)
                            }
                            "failed", "cancelled" -> {
                                finishedSignIn = true
                                status.text = state.error.ifBlank { state.message.ifBlank { "ورود ناموفق بود" } }
                                closeSignInProxy()
                            }
                            else -> status.text = state.message.ifBlank { "در حال تأیید حساب Firefox…" }
                        }
                    }.onFailure {
                        status.text = "در حال بررسی وضعیت ورود…"
                    }
                }
            }, "fxa-signin-poll").start()
            main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(android.graphics.Color.rgb(8, 13, 24))
        }
        val header = TextView(this).apply {
            text = "ورود امن به حساب Firefox"
            textSize = 19f
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(20, 16, 20, 8)
        }
        status = TextView(this).apply {
            text = "در حال آماده‌سازی ورود امن…"
            textSize = 13f
            setTextColor(android.graphics.Color.rgb(33, 217, 243))
            setPadding(20, 4, 20, 12)
        }
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            settings.userAgentString = "Mozilla/5.0 (Android 14; Mobile; rv:145.0) Gecko/145.0 Firefox/145.0"
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return true
                    return uri.scheme != "https" || uri.host != "accounts.firefox.com"
                }
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    view?.evaluateJavascript(hookJs(), null)
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    view?.evaluateJavascript(hookJs(), null)
                }
            }
        }
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        begin()
    }

    private fun begin() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            status.text = "نسخهٔ WebView دستگاه برای ورود امن پشتیبانی کافی ندارد."
            return
        }
        WebViewCompat.addWebMessageListener(
            webView,
            "AydinFxa",
            setOf("https://accounts.firefox.com")
        ) { _, message, _, isMainFrame, _ ->
            if (!isMainFrame) return@addWebMessageListener
            val payload = message.data ?: return@addWebMessageListener
            handleWebChannel(payload)
        }

        Thread({
            try {
                val core = SpiderCoreApi.connect(this)
                api = core
                val proxyAddress = runCatching { core.openBrowserProxy() }.getOrNull()
                main.post {
                    status.text = "صفحهٔ رسمی Mozilla در حال بارگذاری است…"
                    if (proxyAddress != null && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                        val executor = Executor { command -> main.post(command) }
                        val config = ProxyConfig.Builder().addProxyRule(proxyAddress).build()
                        ProxyController.getInstance().setProxyOverride(config, executor) {
                            proxyApplied = true
                            loadSignInPage()
                        }
                    } else {
                        loadSignInPage()
                    }
                }
            } catch (error: Throwable) {
                main.post { status.text = "خطا در آماده‌سازی ورود: ${error.message ?: "خطای نامشخص"}" }
            }
        }, "fxa-signin-init").start()
    }

    private fun loadSignInPage() {
        val url = Uri.parse("https://accounts.firefox.com/").buildUpon()
            .appendQueryParameter("context", "fx_desktop_v3")
            .appendQueryParameter("service", "sync")
            .appendQueryParameter("action", "email")
            .build().toString()
        webView.loadUrl(url)
    }

    private fun hookJs(): String = """
        (function () {
          if (window.__aydinFxaHooked) return;
          window.__aydinFxaHooked = true;
          var send = function (o) {
            try { window.AydinFxa.postMessage(JSON.stringify(o)); } catch (e) {}
          };
          var onChannel = function (e) {
            var d = e.detail;
            if (typeof d === 'string') { try { d = JSON.parse(d); } catch (e) { return; } }
            if (d && d.message) send({kind:'webchannel', detail:d});
          };
          window.addEventListener('WebChannelMessageToChrome', onChannel);
          document.addEventListener('WebChannelMessageToChrome', onChannel);
          window.__armanReply = function (id, messageId, command, data) {
            var detail = {id:id, message:{messageId:messageId, command:command, data:data}};
            window.dispatchEvent(new CustomEvent('WebChannelMessageToContent', {detail:detail}));
            document.dispatchEvent(new CustomEvent('WebChannelMessageToContent', {detail:detail}));
          };
        })();
    """.trimIndent()

    private fun handleWebChannel(raw: String) {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (root.optString("kind") != "webchannel") return
        val detail = root.optJSONObject("detail") ?: return
        val id = detail.optString("id")
        val message = detail.optJSONObject("message") ?: return
        val command = message.optString("command")
        val messageId = message.opt("messageId")
        when (command) {
            "fxaccounts:fxa_status" -> reply(id, messageId, command, JSONObject()
                .put("capabilities", JSONObject()).put("signedInUser", JSONObject.NULL))
            "fxaccounts:can_link_account" -> reply(id, messageId, command, JSONObject().put("ok", true))
            "fxaccounts:login", "fxaccounts:oauth_login" -> {
                val data = message.optJSONObject("data") ?: return
                val token = data.optString("sessionToken").ifBlank { data.optString("token") }
                val email = data.optString("email")
                if (!token.matches(Regex("^[0-9a-f]{64}$")) || email.isBlank() || sessionStarted) return
                sessionStarted = true
                status.text = "اطلاعات ورود دریافت شد؛ در حال تأیید حساب…"
                Thread({
                    try {
                        val started = api?.beginBrowserSignIn(email, token)
                            ?: throw IllegalStateException("هستهٔ VPN آماده نیست")
                        signInId = started.id
                        main.post {
                            status.text = "حساب در حال تأیید است. اگر Mozilla کد امنیتی خواست، آن را همین‌جا وارد کن."
                            main.removeCallbacks(poll)
                            main.post(poll)
                        }
                    } catch (error: Throwable) {
                        main.post {
                            sessionStarted = false
                            status.text = "تأیید حساب ناموفق بود: ${error.message ?: "خطای نامشخص"}"
                        }
                    }
                }, "fxa-token-exchange").start()
            }
        }
    }

    private fun reply(id: String, messageId: Any?, command: String, data: JSONObject) {
        val messageIdJson = when (messageId) { is String -> JSONObject.quote(messageId); null -> "null"; else -> messageId.toString() }
        val js = "window.__armanReply(${JSONObject.quote(id)},$messageIdJson,${JSONObject.quote(command)},$data);"
        runOnUiThread { webView.evaluateJavascript(js, null) }
    }

    private fun closeSignInProxy() {
        main.removeCallbacks(poll)
        Thread({
            runCatching { api?.closeBrowserProxy() }
            if (proxyApplied && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                ProxyController.getInstance().clearProxyOverride(Executor { it.run() }, Runnable {})
            }
        }, "fxa-signin-cleanup").start()
        proxyApplied = false
    }

    override fun onDestroy() {
        if (signInId.isNotBlank() && !finishedSignIn) {
            val current = api
            val id = signInId
            Thread({ runCatching { current?.cancelSignIn(id) } }, "fxa-signin-cancel").start()
        }
        closeSignInProxy()
        webView.stopLoading()
        webView.destroy()
        super.onDestroy()
    }
}
