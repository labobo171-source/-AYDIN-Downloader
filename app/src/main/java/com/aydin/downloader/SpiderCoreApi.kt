package com.aydin.downloader

import android.content.Context
import mobile.Mobile
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL

internal class SpiderCoreApi private constructor(
    private val baseUrl: String,
    private val token: String
) {
    data class SignInView(
        val id: String,
        val email: String,
        val step: String,
        val message: String,
        val error: String,
        val accountId: String
    )

    private fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        val connection = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 12_000
            readTimeout = 12_000
            setRequestProperty("X-Local-Token", token)
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) connection.outputStream.use {
                it.write(body.toString().toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = if (raw.isBlank()) JSONObject() else JSONObject(raw)
            if (code !in 200..299) throw IllegalStateException(json.optString("error").ifBlank { "Core API HTTP $code" })
            return json
        } finally {
            connection.disconnect()
        }
    }

    fun openBrowserProxy(): String =
        request("POST", "/api/signin/browser/proxy", JSONObject().put("port", 0))
            .optString("address")

    fun closeBrowserProxy() { request("DELETE", "/api/signin/browser/proxy") }

    fun beginBrowserSignIn(email: String, sessionToken: String): SignInView =
        parse(request("POST", "/api/signin/browser", JSONObject()
            .put("email", email).put("session_token", sessionToken)))

    fun signInState(id: String): SignInView =
        parse(request("GET", "/api/signin/" + id))

    fun hasUsableAccount(): Boolean {
        val accounts = request("GET", "/api/accounts").optJSONArray("accounts") ?: return false
        for (index in 0 until accounts.length()) {
            val account = accounts.optJSONObject(index) ?: continue
            if (account.optBoolean("enabled", true) && account.optString("status") == "ready") return true
        }
        return false
    }

    fun cancelSignIn(id: String) {
        request("DELETE", "/api/signin/" + id)
    }

    private fun parse(json: JSONObject) = SignInView(
        id = json.optString("id"),
        email = json.optString("email"),
        step = json.optString("step"),
        message = json.optString("message"),
        error = json.optString("error"),
        accountId = json.optString("account_id")
    )

    companion object {
        private fun prepareDashboardPort(dataDir: File) {
            if (!dataDir.exists() && !dataDir.mkdirs()) {
                throw IllegalStateException("پوشهٔ دادهٔ Firefox Spider ساخته نشد")
            }
            // Pick an available loopback port instead of the core's fixed
            // default (10820), which may be occupied by another local service.
            val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val configFile = File(dataDir, "config.json")
            val config = if (configFile.isFile) {
                runCatching { JSONObject(configFile.readText()) }.getOrElse {
                    throw IllegalStateException("فایل تنظیمات Firefox Spider قابل خواندن نیست: ${it.message}")
                }
            } else JSONObject()
            val dashboard = config.optJSONObject("dashboard") ?: JSONObject()
            dashboard.put("listen", "127.0.0.1:$port")
            config.put("dashboard", dashboard)
            configFile.writeText(config.toString(), Charsets.UTF_8)
        }

        fun connect(context: Context): SpiderCoreApi {
            val dataDir = File(context.filesDir, "firefox-spider")
            if (!Mobile.running()) {
                prepareDashboardPort(dataDir)
                Mobile.start(dataDir.absolutePath, false)
            }
            val tokenFile = File(dataDir, "local-api.token")
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline && (!tokenFile.isFile || tokenFile.length() == 0L)) {
                if (!Mobile.running()) {
                    val detail = runCatching { Mobile.lastError() }.getOrNull().orEmpty()
                    throw IllegalStateException(
                        if (detail.isNotBlank()) "هستهٔ Firefox Spider هنگام راه‌اندازی متوقف شد: $detail"
                        else "هستهٔ Firefox Spider پیش از آماده شدن API متوقف شد؛ گزارش داخلی هسته خالی است"
                    )
                }
                Thread.sleep(250)
            }
            val token = tokenFile.takeIf { it.isFile }?.readText()?.trim().orEmpty()
            if (token.isBlank()) {
                val detail = runCatching { Mobile.lastError() }.getOrNull().orEmpty()
                throw IllegalStateException(
                    if (detail.isNotBlank()) "توکن API محلی ساخته نشد: $detail"
                    else "هسته اجراست اما توکن API محلی پس از ۲۰ ثانیه ساخته نشد"
                )
            }
            val configFile = File(dataDir, "config.json")
            val config = if (configFile.isFile) runCatching { JSONObject(configFile.readText()) }.getOrNull() else null
            val listen = config?.optJSONObject("dashboard")?.optString("listen")
                ?.takeIf { !it.isNullOrBlank() } ?: "127.0.0.1:10820"
            val port = listen.substringAfterLast(':').toIntOrNull() ?: 10820
            return SpiderCoreApi("http://127.0.0.1:$port", token)
        }
    }
}
