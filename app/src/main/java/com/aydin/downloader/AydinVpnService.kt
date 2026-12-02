package com.aydin.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
            Mobile.start(File(filesDir, "firefox-spider").absolutePath, true)
            coreStartedHere = true
        } else {
            Mobile.setOn(true)
        }
        Mobile.connect()

        val mtu = Mobile.tunMTU().takeIf { it > 0 } ?: DEFAULT_MTU
        val config = Mobile.tunConfig(mtu)

        // Protect core-owned sockets before creating the VPN interface.
        Mobile.setSocketProtector(protector)
        Mobile.setSocketProtectionRequired(true)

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
        updateNotification("تونل فعال است")
    }

    @Synchronized
    private fun stopVpn() {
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
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("AYDIN VPN")
            .setContentText(text)
            .setOngoing(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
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
