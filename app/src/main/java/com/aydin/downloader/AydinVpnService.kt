package com.aydin.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import mobile.Mobile
import mobile.SocketProtector
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object AydinVpnState {
    private val mutableEnabled = MutableStateFlow(false)
    private val mutableError = MutableStateFlow<String?>(null)
    val enabled = mutableEnabled.asStateFlow()
    val error = mutableError.asStateFlow()

    fun setEnabled(value: Boolean) { mutableEnabled.value = value }
    fun setError(value: String?) { mutableError.value = value }
}

class AydinVpnService : VpnService() {
    private val protector = object : SocketProtector {
        override fun protect(fd: Long): Boolean = this@AydinVpnService.protect(fd.toInt())
    }

    private var tun: ParcelFileDescriptor? = null
    private var coreStartedHere = false
    private val main = Handler(Looper.getMainLooper())
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val monitor = object : Runnable {
        override fun run() {
            if (!AydinVpnState.enabled.value) return
            val healthy = runCatching { Mobile.running() && Mobile.isOn() && !Tun2Socks.ended() }.getOrDefault(false)
            if (!healthy) {
                val detail = runCatching { Mobile.lastError() }.getOrNull().orEmpty()
                AydinVpnState.setError(detail.ifBlank { "اتصال هسته VPN متوقف شد" })
                stopVpn()
                return
            }
            main.postDelayed(this, 3000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            return START_NOT_STICKY
        }
        startForegroundCompat()
        Thread({
            try {
                startVpn()
            } catch (error: Throwable) {
                Log.e(TAG, "Firefox Spider VPN startup failed", error)
                AydinVpnState.setError(error.message ?: error.javaClass.simpleName)
                stopVpn()
            }
        }, "aydin-vpn-start").start()
        return START_NOT_STICKY
    }

    @Synchronized
    private fun startVpn() {
        if (AydinVpnState.enabled.value) return

        if (!Mobile.running()) {
            Mobile.start(File(filesDir, "firefox-spider").absolutePath, false)
            coreStartedHere = true
        }
        val hasUsableAccount = SpiderCoreApi.connect(this).hasUsableAccount()
        if (!hasUsableAccount) {
            if (coreStartedHere) {
                runCatching { Mobile.stop() }
                coreStartedHere = false
            }
            throw IllegalStateException("ابتدا از بخش حساب Firefox وارد شوید یا وضعیت حساب را بررسی کنید")
        }
        // Install Android's protect(fd) callback before the core starts opening
        // remote sockets; otherwise its initial Mozilla connection can loop
        // back into the VPN interface and prevent the tunnel from reaching the internet.
        Mobile.setSocketProtector(protector)
        Mobile.setSocketProtectionRequired(true)

        Mobile.connect()

        val mtu = Mobile.tunMTU().takeIf { it > 0 } ?: DEFAULT_MTU
        val config = Mobile.tunConfig(mtu)

        val device = Builder()
            .setSession("AYDIN Firefox Spider VPN")
            .setMtu(mtu)
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("172.19.0.2")
            .addAddress("fdfe:dcba:9876::1", 126)
            .addRoute("::", 0)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setMetered(false)
            }
            .establish() ?: throw IllegalStateException("Android اجازه ایجاد تونل VPN را نداد")

        tun = device
        if (!Tun2Socks.start(config, device)) {
            tun = null
            Mobile.setSocketProtectionRequired(false)
            Mobile.setSocketProtector(null)
            Mobile.stopTun()
            throw IllegalStateException("موتور تونل شبکه شروع نشد")
        }
        AydinVpnState.setError(null)
        AydinVpnState.setEnabled(true)
        watchNetwork()
        main.removeCallbacks(monitor)
        main.postDelayed(monitor, 3000L)
        updateNotification("تونل فعال است")
    }

    @Synchronized
    private fun stopVpn() {
        main.removeCallbacks(monitor)
        stopWatchingNetwork()
        runCatching { Tun2Socks.stop() }
        tun = null
        runCatching { Mobile.stopTun() }
        runCatching { Mobile.setSocketProtectionRequired(false) }
        runCatching { Mobile.setSocketProtector(null) }
        if (coreStartedHere && runCatching { Mobile.running() }.getOrDefault(false)) {
            runCatching { Mobile.stop() }
        } else if (runCatching { Mobile.running() }.getOrDefault(false)) {
            runCatching { Mobile.setOn(false) }
        }
        coreStartedHere = false
        AydinVpnState.setEnabled(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        if (AydinVpnState.enabled.value) stopVpn()
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "اتصال VPN آیدین", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, AydinVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("AYDIN VPN")
            .setContentText("در حال راه‌اندازی تونل امن…")
            .setContentIntent(openApp)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "قطع اتصال", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, AydinVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("AYDIN VPN")
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "قطع اتصال", stop).build())
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
    }

    private fun watchNetwork() {
        if (networkCallback != null) return
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null

            override fun onAvailable(network: Network) {
                val caps = connectivity.getNetworkCapabilities(network)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return
                val changed = current != network
                current = network
                setUnderlyingNetworks(arrayOf(network))
                if (changed) Mobile.networkChanged(true)
            }

            override fun onLost(network: Network) {
                if (network != current) return
                current = null
                setUnderlyingNetworks(null)
                Mobile.networkChanged(false)
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val request = android.net.NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                connectivity.registerBestMatchingNetworkCallback(request, callback, main)
            } else {
                connectivity.registerDefaultNetworkCallback(callback)
            }
            networkCallback = callback
            if (!hasUnderlyingNetwork(connectivity)) Mobile.networkChanged(false)
        }.onFailure { Log.w(TAG, "Network callback registration failed", it) }
    }

    @Suppress("DEPRECATION")
    private fun hasUnderlyingNetwork(connectivity: ConnectivityManager): Boolean =
        connectivity.allNetworks.any { network ->
            val caps = connectivity.getNetworkCapabilities(network)
            caps != null &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }

    private fun stopWatchingNetwork() {
        val callback = networkCallback ?: return
        networkCallback = null
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback) }
    }

    companion object {
        const val ACTION_STOP = "com.aydin.downloader.vpn.STOP"
        private const val TAG = "AydinVpnService"
        private const val CHANNEL = "aydin_vpn"
        private const val NOTIFICATION_ID = 712
        private const val DEFAULT_MTU = 1500

        fun start(context: Context) {
            val intent = Intent(context, AydinVpnService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, AydinVpnService::class.java).setAction(ACTION_STOP))
        }
    }
}
