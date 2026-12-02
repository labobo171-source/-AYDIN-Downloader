package com.aydin.downloader

import android.content.Intent
import android.net.Uri
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

private data class BrowserTab(val id: Int, val url: String, val title: String)

@Composable
fun TabbedBrowserScreen(address: String, onAddress: (String) -> Unit, onDownload: (String) -> Unit) {
    val context = LocalContext.current
    var nextId by remember { mutableIntStateOf(2) }
    var tabs by remember { mutableStateOf(listOf(BrowserTab(1, address.ifBlank { "https://www.google.com" }, "تب ۱"))) }
    var selectedId by remember { mutableIntStateOf(1) }
    var field by remember { mutableStateOf(address.ifBlank { "https://www.google.com" }) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val selected = tabs.firstOrNull { it.id == selectedId } ?: tabs.first()

    fun normalize(raw: String): String {
        val value = raw.trim()
        if (value.isBlank()) return "https://www.google.com"
        return if (value.startsWith("http://") || value.startsWith("https://")) value
        else if (value.contains(".") && !value.contains(" ")) "https://$value"
        else "https://www.google.com/search?q=" + Uri.encode(value)
    }
    fun addTab(target: String = "https://www.google.com") {
        val id = nextId
        nextId += 1
        tabs = tabs + BrowserTab(id, target, "تب ${tabs.size + 1}")
        selectedId = id
        field = target
        onAddress(target)
    }
    fun openInFirefox() {
        val target = webView?.url ?: selected.url
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
            setPackage("org.mozilla.firefox")
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, "Firefox نصب نیست یا قابل اجرا نیست؛ ابتدا Firefox را نصب کنید.", Toast.LENGTH_LONG).show()
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (webView?.canGoBack() == true) webView?.goBack() }) {
                Icon(Icons.Default.ArrowBack, "بازگشت", tint = Color(0xFF00E5FF))
            }
            IconButton(onClick = { webView?.reload() }) { Icon(Icons.Default.Refresh, "بارگذاری مجدد", tint = Color(0xFF00E5FF)) }
            OutlinedTextField(
                value = field, onValueChange = { field = it }, modifier = Modifier.weight(1f), singleLine = true,
                placeholder = { Text("آدرس یا جست‌وجو") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                shape = RoundedCornerShape(13.dp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Color(0xFF00E5FF), unfocusedBorderColor = Color(0xFF2A3A50), focusedTextColor = Color.White, unfocusedTextColor = Color.White)
            )
            IconButton(onClick = {
                val target = normalize(field)
                field = target
                onAddress(target)
                webView?.loadUrl(target)
            }) { Icon(Icons.Default.ArrowForward, "برو", tint = Color(0xFF00E5FF)) }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            tabs.forEach { tab ->
                val active = tab.id == selectedId
                TextButton(onClick = {
                    if (active && tabs.size > 1) {
                        tabs = tabs.filterNot { it.id == tab.id }
                        val next = tabs.last()
                        selectedId = next.id
                        field = next.url
                        onAddress(next.url)
                    } else {
                        selectedId = tab.id
                        field = tab.url
                        onAddress(tab.url)
                    }
                }, colors = ButtonDefaults.textButtonColors(contentColor = if (active) Color(0xFF00E5FF) else Color.LightGray)) {
                    Text(tab.title, maxLines = 1, fontSize = 11.sp)
                    if (active && tabs.size > 1) {
                        Spacer(Modifier.width(3.dp))
                        Icon(Icons.Default.Close, "بستن تب", modifier = Modifier.size(14.dp))
                    }
                }
            }
            IconButton(onClick = { addTab() }) { Icon(Icons.Default.Add, "تب جدید", tint = Color(0xFF00E5FF)) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { addTab("https://accounts.firefox.com/") }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) {
                Icon(Icons.Default.AccountCircle, null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp))
                Text("حساب Firefox", fontSize = 11.sp)
            }
            Button(onClick = { openInFirefox() }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF), contentColor = Color(0xFF08111D))) {
                Icon(Icons.Default.Security, null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp))
                Text("Firefox + VPN", fontSize = 11.sp)
            }
        }
        Text("VPN فقط در Firefox فعال می‌شود؛ مرورگر داخلی از VPN فایرفاکس استفاده نمی‌کند.", color = Color(0xFF9AA8B8), fontSize = 10.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
        key(selectedId) {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
                WebView(ctx).apply {
                    webView = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (!url.isNullOrBlank()) {
                                field = url
                                onAddress(url)
                                tabs = tabs.map { tab ->
                                    if (tab.id == selectedId) tab.copy(
                                        url = url,
                                        title = (view?.title?.takeIf { it.isNotBlank() } ?: Uri.parse(url).host ?: "تب").take(18)
                                    ) else tab
                                }
                            }
                        }
                    }
                    setDownloadListener { downloadUrl, _, _, _, _ -> onDownload(downloadUrl) }
                    loadUrl(selected.url)
                }
            }, update = { webView = it })
        }
    }
}
