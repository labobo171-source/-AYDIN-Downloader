package com.aydin.downloader

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.content.ContentUris
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

private val Bg = Color(0xFF080D18)
private val Panel = Color(0xFF111B2B)
private val Cyan = Color(0xFF21D9F3)
private val Purple = Color(0xFF9B6BFF)
private val Muted = Color(0xFF91A4BA)

data class StoredDownloadFile(val id: Long, val name: String, val size: Long, val uri: String)

data class DownloadItem(
    val id: Long, val title: String, val status: Int,
    val downloaded: Long, val total: Long, val sourceUri: String, val localUri: String?
) {
    val progress: Float get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
    val statusText: String get() = when (status) {
        DownloadManager.STATUS_PENDING -> "در صف دانلود"
        DownloadManager.STATUS_RUNNING -> "در حال دانلود"
        DownloadManager.STATUS_PAUSED -> "در انتظار شبکه"
        DownloadManager.STATUS_SUCCESSFUL -> "تکمیل شد"
        DownloadManager.STATUS_FAILED -> "ناموفق"
        else -> "در انتظار"
    }
}

object PendingShare {
    private val mutableUrl = MutableStateFlow<String?>(null)
    val url = mutableUrl.asStateFlow()
    fun set(value: String?) { mutableUrl.value = value }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleShared(intent)
        setContent { AydinApp() }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShared(intent)
    }
    private fun handleShared(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim() ?: return
            val sharedUrl = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(text)?.value
            if (sharedUrl != null) PendingShare.set(sharedUrl)
        }
    }
}

private fun enqueueDownload(context: Context, raw: String): Long? {
    val uri = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return null
    if (uri.scheme !in listOf("http", "https") || uri.host.isNullOrBlank()) return null
    return runCatching {
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val guessed = URLUtil.guessFileName(uri.toString(), null, null).ifBlank {
            "aydin_download_" + System.currentTimeMillis()
        }
        val safeName = guessed.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(120)
        val request = DownloadManager.Request(uri)
            .setTitle(safeName)
            .setDescription("AYDIN Downloader")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "AYDIN/" + safeName)
        val cookies = CookieManager.getInstance().getCookie(uri.toString())
        if (!cookies.isNullOrBlank()) request.addRequestHeader("Cookie", cookies)
        request.addRequestHeader("User-Agent", System.getProperty("http.agent") ?: "Android")
        manager.enqueue(request)
    }.getOrNull()
}

private fun readAydinFiles(context: Context): List<StoredDownloadFile> {
    if (Build.VERSION.SDK_INT < 29) return emptyList()
    val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.RELATIVE_PATH)
    val result = mutableListOf<StoredDownloadFile>()
    context.contentResolver.query(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection,
        "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("Download/AYDIN/%"),
        "${MediaStore.MediaColumns.DATE_ADDED} DESC"
    )?.use { cursor ->
        val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
        val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
        while (cursor.moveToNext()) {
            val id = cursor.getLong(idCol)
            val name = cursor.getString(nameCol) ?: "فایل بدون نام"
            val size = cursor.getLong(sizeCol)
            val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
            result.add(StoredDownloadFile(id, name, size, uri.toString()))
        }
    }
    return result
}

private fun readDownloads(context: Context): List<DownloadItem> {
    val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    val filter = DownloadManager.STATUS_PENDING or DownloadManager.STATUS_RUNNING or
        DownloadManager.STATUS_PAUSED or DownloadManager.STATUS_SUCCESSFUL or DownloadManager.STATUS_FAILED
    val cursor = manager.query(DownloadManager.Query().setFilterByStatus(filter)) ?: return emptyList()
    val result = mutableListOf<DownloadItem>()
    cursor.use {
        val idCol = it.getColumnIndex(DownloadManager.COLUMN_ID)
        val titleCol = it.getColumnIndex(DownloadManager.COLUMN_TITLE)
        val statusCol = it.getColumnIndex(DownloadManager.COLUMN_STATUS)
        val bytesCol = it.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
        val totalCol = it.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
        val localCol = it.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
        val sourceCol = it.getColumnIndex(DownloadManager.COLUMN_URI)
        while (it.moveToNext()) {
            result.add(DownloadItem(
                it.getLong(idCol), it.getString(titleCol) ?: "فایل بدون نام",
                it.getInt(statusCol), it.getLong(bytesCol), it.getLong(totalCol),
                it.getString(sourceCol) ?: "", if (localCol >= 0) it.getString(localCol) else null
            ))
        }
    }
    return result.sortedByDescending { it.id }
}

@Composable
private fun AydinApp() {
    val context = LocalContext.current
    var selected by remember { mutableIntStateOf(0) }
    var url by remember { mutableStateOf("") }
    var browserAddress by remember { mutableStateOf("https://www.google.com") }
    var items by remember { mutableStateOf(readDownloads(context)) }
    var storedFiles by remember { mutableStateOf(readAydinFiles(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    val pendingShare by PendingShare.url.collectAsState()
    val engineItems by SegmentedDownloadEngine.items.collectAsState()
    val firefoxSignInLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) message = "حساب Firefox با موفقیت اضافه شد"
    }
    val openFirefoxSignIn = {
        firefoxSignInLauncher.launch(Intent(context, FirefoxSignInActivity::class.java))
    }
    val vpnEnabled by AydinVpnState.enabled.collectAsState()
    val vpnError by AydinVpnState.error.collectAsState()
    val vpnPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            AydinVpnService.start(context)
        } else {
            message = "مجوز اتصال VPN صادر نشد"
        }
    }
    val toggleVpn = {
        if (vpnEnabled) {
            AydinVpnService.stop(context)
        } else {
            val permissionIntent = VpnService.prepare(context)
            if (permissionIntent == null) AydinVpnService.start(context)
            else vpnPermissionLauncher.launch(permissionIntent)
        }
    }
    LaunchedEffect(vpnError) {
        if (!vpnError.isNullOrBlank()) message = "خطای VPN: $vpnError"
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    LaunchedEffect(selected) {
        while (true) {
            items = readDownloads(context)
            storedFiles = readAydinFiles(context)
            delay(1200)
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = Cyan, secondary = Purple, background = Bg, surface = Panel)) {
        if (pendingShare != null) {
            AlertDialog(
                onDismissRequest = { PendingShare.set(null) },
                containerColor = Panel,
                title = { Text("دانلود با AYDIN Downloader", color = Color.White) },
                text = {
                    Column {
                        Text("لینک دریافت‌شده آماده است. برای شروع دانلود دکمه زیر را بزنید.", color = Muted)
                        Spacer(Modifier.height(10.dp))
                        Text(pendingShare ?: "", color = Cyan, maxLines = 3)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val id = SegmentedDownloadEngine.enqueue(context, pendingShare ?: "")
                        message = if (id != null) "دانلود به صف اضافه شد" else "لینک مستقیم معتبر نیست"
                        PendingShare.set(null)
                        if (id != null) selected = 1
                    }) { Text("شروع دانلود", color = Cyan) }
                },
                dismissButton = {
                    TextButton(onClick = { PendingShare.set(null) }) { Text("انصراف", color = Muted) }
                }
            )
        }
        Scaffold(
            containerColor = Bg,
            bottomBar = {
                NavigationBar(containerColor = Color(0xFF0D1524)) {
                    val labels = listOf("خانه", "دانلودها", "مرورگر", "فایل‌ها", "تنظیمات")
                    val icons = listOf(Icons.Default.Home, Icons.Default.Download, Icons.Default.Language, Icons.Default.Folder, Icons.Default.Settings)
                    labels.forEachIndexed { index, label ->
                        NavigationBarItem(
                            selected = selected == index, onClick = { selected = index },
                            icon = { Icon(icons[index], contentDescription = label) },
                            label = { Text(label, fontSize = 10.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Cyan, selectedTextColor = Cyan,
                                indicatorColor = Color(0xFF173344),
                                unselectedIconColor = Muted, unselectedTextColor = Muted
                            )
                        )
                    }
                }
            },
            snackbarHost = {
                message?.let { msg ->
                    Snackbar(modifier = Modifier.padding(12.dp), action = {
                        TextButton(onClick = { message = null }) { Text("باشه") }
                    }) { Text(msg) }
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                Header()
                when (selected) {
                    0 -> HomeScreen(
                        url, { url = it },
                        {
                            val id = SegmentedDownloadEngine.enqueue(context, url)
                            message = if (id != null) "دانلود به صف اضافه شد" else "لینک معتبر HTTP یا HTTPS وارد کنید"
                            if (id != null) { url = ""; selected = 1 }
                        },
                        items.count { it.status == DownloadManager.STATUS_RUNNING || it.status == DownloadManager.STATUS_PENDING } + engineItems.count { it.state == "running" || it.state == "queued" },
                        items.count { it.status == DownloadManager.STATUS_SUCCESSFUL } + engineItems.count { it.state == "completed" },
                        { selected = 2 },
                        vpnEnabled,
                        toggleVpn,
                        openFirefoxSignIn
                    )
                    1 -> DownloadsScreen(
                        items, engineItems, { items = readDownloads(context) },
                        { item -> enqueueDownload(context, item.sourceUri); items = readDownloads(context) },
                        { item ->
                            (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(item.id)
                            items = readDownloads(context)
                        },
                        { item -> openDownloaded(context, item) },
                        { id -> SegmentedDownloadEngine.pause(id) },
                        { id -> SegmentedDownloadEngine.resume(id) },
                        { id -> SegmentedDownloadEngine.cancel(id) },
                        { id, limit -> SegmentedDownloadEngine.setSpeedLimit(id, limit) },
                        { rawUri ->
                            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(Uri.parse(rawUri), "*/*")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            runCatching { context.startActivity(viewIntent) }
                        }
                    )
                    2 -> TabbedBrowserScreen(
                        browserAddress, { browserAddress = it },
                        { link ->
                            val id = SegmentedDownloadEngine.enqueue(context, link)
                            message = if (id != null) "لینک به دانلودها اضافه شد" else "این لینک مستقیم و قابل دانلود نیست"
                            if (id != null) selected = 1
                        }
                    )
                    3 -> FilesScreen(
                        storedFiles,
                        items.filter { it.status == DownloadManager.STATUS_SUCCESSFUL },
                        { rawUri -> openDownloadedUri(context, rawUri) }
                    )
                    else -> SettingsScreen()
                }
            }
        }
    }
}

@Composable
private fun Header() {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).background(Brush.linearGradient(listOf(Cyan, Purple)), CircleShape), contentAlignment = Alignment.Center) {
            Box(contentAlignment = Alignment.Center) {
                Text("A", color = Bg, fontSize = 29.sp, fontWeight = FontWeight.Black)
                Icon(Icons.Default.Download, null, tint = Color.White, modifier = Modifier.align(Alignment.BottomEnd).size(15.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("AYDIN", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Black, letterSpacing = 3.sp)
            Text("DOWNLOAD MANAGER", color = Cyan, fontSize = 9.sp, letterSpacing = 2.sp)
        }
        Icon(Icons.Default.Wifi, null, tint = Cyan)
    }
}

@Composable
private fun HomeScreen(
    url: String, onUrl: (String) -> Unit, onDownload: () -> Unit,
    count: Int, completed: Int, onBrowser: () -> Unit,
    vpnEnabled: Boolean, onVpnToggle: () -> Unit,
    onFirefoxSignIn: () -> Unit
) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Box(
                Modifier.fillMaxWidth().height(172.dp)
                    .background(Brush.linearGradient(listOf(Color(0xFF12364B), Color(0xFF21183F), Bg)), RoundedCornerShape(26.dp))
                    .padding(20.dp)
            ) {
                Column(Modifier.align(Alignment.CenterStart)) {
                    Text("سرعت، کنترل، آزادی", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    Text("مدیریت هوشمند دانلودهای شما", color = Muted, fontSize = 13.sp)
                    Spacer(Modifier.height(16.dp))
                    Text("MAXIMUM EDITION  •  v1.0", color = Cyan, fontSize = 10.sp)
                }
                Icon(Icons.Default.Downloading, null, tint = Cyan.copy(alpha = .22f), modifier = Modifier.align(Alignment.CenterEnd).size(105.dp))
            }
        }
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Panel),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("حساب Firefox", color = Color.White, fontWeight = FontWeight.Bold)
                        Text("ورود مستقیم به حساب Mozilla درون AYDIN", color = Muted, fontSize = 11.sp)
                    }
                    OutlinedButton(onClick = onFirefoxSignIn, shape = RoundedCornerShape(13.dp)) {
                        Text("ورود / افزودن حساب", color = Cyan)
                    }
                }
            }
        }
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Panel),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Firefox Spider VPN", color = Color.White, fontWeight = FontWeight.Bold)
                        Text(
                            if (vpnEnabled) "تونل VPN فعال است؛ مرورگر و دانلودها از آن عبور می‌کنند"
                            else "محافظت از ترافیک مرورگر و دانلودهای AYDIN",
                            color = Muted, fontSize = 11.sp
                        )
                    }
                    Button(
                        onClick = onVpnToggle,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (vpnEnabled) Color(0xFF9B3548) else Cyan,
                            contentColor = if (vpnEnabled) Color.White else Bg
                        ),
                        shape = RoundedCornerShape(13.dp)
                    ) {
                        Text(if (vpnEnabled) "قطع VPN" else "اتصال VPN", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        item {
            Text("دانلود سریع", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = url, onValueChange = onUrl, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("لینک مستقیم فایل را وارد کنید", color = Muted) },
                leadingIcon = { Icon(Icons.Default.Link, null, tint = Cyan) },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Cyan, unfocusedBorderColor = Color(0xFF2A3A50),
                    focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Cyan
                )
            )
            Spacer(Modifier.height(10.dp))
            Button(onClick = onDownload, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(15.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Bg)) {
                Icon(Icons.Default.Download, null)
                Spacer(Modifier.width(8.dp))
                Text("شروع دانلود", fontWeight = FontWeight.Bold)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatCard("در حال دانلود", count.toString(), Icons.Default.Downloading, Modifier.weight(1f))
                StatCard("تکمیل‌شده", completed.toString(), Icons.Default.CheckCircle, Modifier.weight(1f))
            }
        }
        item {
            Card(onClick = onBrowser, colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(17.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Language, null, tint = Cyan, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("مرورگر داخلی", color = Color.White, fontWeight = FontWeight.Bold)
                        Text("باز کردن صفحه و دریافت لینک‌های مستقیم", color = Muted, fontSize = 11.sp)
                    }
                    Icon(Icons.Default.ChevronRight, null, tint = Cyan)
                }
            }
        }
        item {
            Text("قابلیت‌های اصلی", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Spacer(Modifier.height(8.dp))
            FeatureRow(Icons.Default.Sync, "دانلود پس‌زمینه", "انتقال فایل هنگام خروج از برنامه")
            FeatureRow(Icons.Default.NotificationsActive, "اعلان تکمیل دانلود", "اطلاع‌رسانی از نوار اعلان")
            FeatureRow(Icons.Default.FolderOpen, "ذخیره‌سازی مرتب", "پوشه Downloads/AYDIN")
        }
    }
}

@Composable
private fun StatCard(title: String, value: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(16.dp)) {
            Icon(icon, null, tint = Cyan)
            Spacer(Modifier.height(8.dp))
            Text(value, color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
            Text(title, color = Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun FeatureRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).background(Color(0xFF142B3A), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Cyan)
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun DownloadsScreen(
    items: List<DownloadItem>, engineItems: List<EngineDownload>, onRefresh: () -> Unit,
    onRetry: (DownloadItem) -> Unit, onRemove: (DownloadItem) -> Unit,
    onOpen: (DownloadItem) -> Unit,
    onPause: (String) -> Unit, onResume: (String) -> Unit,
    onCancel: (String) -> Unit, onSpeed: (String, Long) -> Unit,
    onOpenEngine: (String) -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("مدیریت دانلودها", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, null, tint = Cyan) }
        }
        if (items.isEmpty() && engineItems.isEmpty()) EmptyState("هنوز دانلودی ثبت نشده است", "یک لینک مستقیم وارد کنید یا از مرورگر استفاده کنید")
        else LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
            items(engineItems, key = { "engine-" + it.id }) { task ->
                var limited by remember(task.id) { mutableStateOf(false) }
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (task.state == "completed") Icons.Default.CheckCircle else Icons.Default.Downloading, null, tint = Cyan)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(task.fileName, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(when(task.state) {
                                    "queued" -> "در صف دانلود"
                                    "checking" -> "بررسی پشتیبانی چندبخشی"
                                    "running" -> "در حال دانلود"
                                    "paused" -> "متوقف‌شده"
                                    "completed" -> "تکمیل شد"
                                    "failed" -> "خطا: " + (task.error ?: "نامشخص")
                                    "cancelled" -> "لغو شد"
                                    else -> task.state
                                }, color = Muted, fontSize = 11.sp)
                            }
                            if (task.state == "completed" && task.outputUri != null) {
                                IconButton(onClick = { onOpenEngine(task.outputUri) }) { Icon(Icons.Default.OpenInNew, "باز کردن فایل", tint = Cyan) }
                            }
                            if (task.state == "running" || task.state == "checking") {
                                IconButton(onClick = { onPause(task.id) }) { Icon(Icons.Default.Pause, "توقف", tint = Cyan) }
                            } else if (task.state == "paused") {
                                IconButton(onClick = { onResume(task.id) }) { Icon(Icons.Default.PlayArrow, "ادامه", tint = Cyan) }
                            }
                            if (task.state != "completed" && task.state != "cancelled") {
                                IconButton(onClick = { onCancel(task.id) }) { Icon(Icons.Default.Close, "لغو", tint = Muted) }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { task.progress }, modifier = Modifier.fillMaxWidth().height(5.dp), color = Cyan, trackColor = Color(0xFF26364A))
                        Spacer(Modifier.height(5.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(formatBytes(task.downloaded) + " / " + if (task.total > 0) formatBytes(task.total) else "نامشخص", color = Muted, fontSize = 10.sp, modifier = Modifier.weight(1f))
                            Text(formatBytes(task.speedBytesPerSecond) + "/s", color = Cyan, fontSize = 10.sp)
                        }
                        TextButton(onClick = {
                            limited = !limited
                            onSpeed(task.id, if (limited) 512L * 1024L else 0L)
                        }) { Text(if (limited) "محدودیت سرعت: 512 KB/s" else "سرعت: بدون محدودیت", color = Purple, fontSize = 11.sp) }
                    }
                }
            }
            items(items, key = { "native-" + it.id }) { item ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (item.status == DownloadManager.STATUS_SUCCESSFUL) Icons.Default.CheckCircle else Icons.Default.InsertDriveFile, null, tint = Cyan)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(item.statusText, color = Muted, fontSize = 11.sp)
                            }
                            if (item.status == DownloadManager.STATUS_SUCCESSFUL) {
                                IconButton(onClick = { onOpen(item) }) { Icon(Icons.Default.OpenInNew, null, tint = Cyan) }
                            }
                            IconButton(onClick = { onRemove(item) }) { Icon(Icons.Default.DeleteOutline, null, tint = Muted) }
                        }
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { item.progress }, modifier = Modifier.fillMaxWidth().height(5.dp), color = Cyan, trackColor = Color(0xFF26364A))
                        Spacer(Modifier.height(5.dp))
                        Text(formatBytes(item.downloaded) + " / " + if (item.total > 0) formatBytes(item.total) else "نامشخص", color = Muted, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

private fun browserTarget(raw: String): String {
    val value = raw.trim()
    if (value.isBlank()) return "https://www.google.com"
    if (value.any { it.isWhitespace() }) {
        return "https://www.google.com/search?q=" + Uri.encode(value)
    }
    val target = if (value.startsWith("http://", true) || value.startsWith("https://", true)) {
        value
    } else {
        "https://$value"
    }
    val uri = runCatching { Uri.parse(target) }.getOrNull()
    return if (uri?.scheme in listOf("http", "https") && !uri.host.isNullOrBlank()) {
        target
    } else {
        "https://www.google.com/search?q=" + Uri.encode(value)
    }
}

@Composable
private fun BrowserScreen(address: String, onAddress: (String) -> Unit, onDownload: (String) -> Unit) {
    var field by remember { mutableStateOf(address) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var canGoBack by remember { mutableStateOf(false) }

    val loadAddress: (String) -> Unit = { raw ->
        val target = browserTarget(raw)
        field = target
        pageError = null
        onAddress(target)
        webView?.loadUrl(target)
    }

    BackHandler(enabled = canGoBack) {
        webView?.goBack()
    }

    DisposableEffect(Unit) {
        onDispose {
            webView?.stopLoading()
            webView?.destroy()
            webView = null
        }
    }

    Column(Modifier.fillMaxSize().background(Bg)) {
        Column(
            Modifier.fillMaxWidth()
                .background(Panel)
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Text(
                "مرورگر آیدین",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )
            Spacer(Modifier.height(9.dp))
            OutlinedTextField(
                value = field,
                onValueChange = { field = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("آدرس سایت یا عبارت جست‌وجو") },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go
                ),
                keyboardActions = KeyboardActions(
                    onGo = { loadAddress(field) },
                    onDone = { loadAddress(field) }
                ),
                shape = RoundedCornerShape(15.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Cyan,
                    unfocusedBorderColor = Color(0xFF2A3A50),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    cursorColor = Cyan
                )
            )
            if (progress in 1..99) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = Cyan,
                    trackColor = Color(0xFF26364A)
                )
            }
            if (!pageError.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(pageError ?: "", color = Color(0xFFFF9A9A), fontSize = 11.sp)
            }
        }

        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    webView = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadsImagesAutomatically = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    settings.setSupportMultipleWindows(false)
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        settings.safeBrowsingEnabled = true
                    }
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            progress = newProgress
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            progress = 0
                            pageError = null
                            if (!url.isNullOrBlank()) {
                                field = url
                                onAddress(url)
                            }
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            progress = 100
                            canGoBack = view?.canGoBack() == true
                            if (!url.isNullOrBlank()) {
                                field = url
                                onAddress(url)
                            }
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: android.webkit.WebResourceRequest?,
                            error: android.webkit.WebResourceError?
                        ) {
                            if (request?.isForMainFrame == true) {
                                pageError = "بارگذاری صفحه ناموفق بود. اتصال اینترنت، VPN یا نشانی سایت را بررسی کنید."
                                progress = 100
                            }
                        }
                    }
                    setDownloadListener { downloadUrl, _, _, _, _ -> onDownload(downloadUrl) }
                    loadUrl(browserTarget(address))
                }
            },
            update = { view ->
                if (webView !== view) webView = view
            }
        )
    }
}

@Composable
private fun FilesScreen(
    storedFiles: List<StoredDownloadFile>,
    fallbackItems: List<DownloadItem>,
    onOpenUri: (String) -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("فایل‌های دریافت‌شده", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("فایل‌های پوشه Downloads/AYDIN", color = Muted, fontSize = 12.sp)
            }
            Text(storedFiles.size.toString(), color = Cyan, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(12.dp))
        if (storedFiles.isEmpty() && fallbackItems.isEmpty()) EmptyState("پوشه دانلود خالی است", "پس از تکمیل دانلود، فایل‌ها اینجا نمایش داده می‌شوند")
        else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
            items(storedFiles, key = { "stored-" + it.id }) { file ->
                Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).clickable { onOpenUri(file.uri) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.InsertDriveFile, null, tint = Cyan)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(file.name, color = Color.White, maxLines = 1)
                        Text(formatBytes(file.size), color = Muted, fontSize = 11.sp)
                    }
                    Icon(Icons.Default.OpenInNew, null, tint = Muted)
                }
            }
            items(fallbackItems.filter { f -> storedFiles.none { it.name == f.title } }, key = { "fallback-" + it.id }) { file ->
                Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).clickable { file.localUri?.let(onOpenUri) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.InsertDriveFile, null, tint = Cyan)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(file.title, color = Color.White, maxLines = 1)
                        Text(formatBytes(file.total), color = Muted, fontSize = 11.sp)
                    }
                    Icon(Icons.Default.OpenInNew, null, tint = Muted)
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen() {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text("تنظیمات", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Security, null, tint = Cyan, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("اتصال به Arman VPN", color = Color.White, fontWeight = FontWeight.Bold)
                        Text("اجرای برنامه VPN جداگانه برای محافظت از مرورگر و دانلودها", color = Muted, fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        val launch = context.packageManager.getLaunchIntentForPackage("com.arman.firefoxvpn")
                        if (launch != null) {
                            runCatching { context.startActivity(launch) }
                        } else {
                            val download = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/armanlife/arman-vpn-client/releases/latest"))
                            runCatching { context.startActivity(download) }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Bg),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    Icon(Icons.Default.Shield, null)
                    Spacer(Modifier.width(8.dp))
                    Text("باز کردن Arman VPN / دریافت برنامه", fontWeight = FontWeight.Bold)
                }
                Text(
                    "اگر Arman VPN نصب باشد باز می‌شود؛ در غیر این صورت صفحه دریافت نسخه اندروید باز خواهد شد. پس از اتصال VPN، ترافیک AYDIN نیز از آن عبور می‌کند، مگر اینکه در Split Tunneling مستثنا شده باشد.",
                    color = Muted, fontSize = 11.sp
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        FeatureRow(Icons.Default.Security, "حریم خصوصی", "دانلودها مستقیماً روی دستگاه ذخیره می‌شوند")
        FeatureRow(Icons.Default.Folder, "مسیر ذخیره", "حافظه داخلی / Download / AYDIN")
        FeatureRow(Icons.Default.Speed, "موتور دانلود چندبخشی", "تا ۴ بخش هم‌زمان، در صورت پشتیبانی سرور")
        FeatureRow(Icons.Default.PauseCircle, "کنترل دانلود", "توقف، ادامه، لغو و محدودیت سرعت")
        FeatureRow(Icons.Default.Info, "درباره برنامه", "AYDIN Downloader • نسخه 2.0")
        Spacer(Modifier.height(16.dp))
        Text("دانلودهای چندبخشی فقط برای سرورهای دارای پشتیبانی Range فعال می‌شوند؛ سایر لینک‌ها با روش تک‌اتصالی دریافت می‌شوند.", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun EmptyState(title: String, subtitle: String) {
    Column(Modifier.fillMaxWidth().padding(top = 70.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.CloudDownload, null, tint = Cyan.copy(alpha = .7f), modifier = Modifier.size(62.dp))
        Spacer(Modifier.height(14.dp))
        Text(title, color = Color.White, fontWeight = FontWeight.Bold)
        Text(subtitle, color = Muted, fontSize = 12.sp)
    }
}

private fun openDownloaded(context: Context, item: DownloadItem) {
    val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    val uri = manager.getUriForDownloadedFile(item.id)
        ?: item.localUri?.let { Uri.parse(it) } ?: return
    openDownloadedUri(context, uri.toString())
}

private fun openDownloadedUri(context: Context, rawUri: String) {
    val uri = runCatching { Uri.parse(rawUri) }.getOrNull() ?: return
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, context.contentResolver.getType(uri) ?: "*/*")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "نامشخص"
    if (bytes < 1024) return bytes.toString() + " B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}
