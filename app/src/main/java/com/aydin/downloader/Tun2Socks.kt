package com.aydin.downloader

import android.os.ParcelFileDescriptor

/**
 * JNI wrapper for the pinned Firefox Spider hev-socks5-tunnel library.
 * The native build binds these methods to this package/class in app/build.gradle.kts.
 */
internal object Tun2Socks {
    private external fun TProxyStartService(configPath: String, fd: Int): Boolean
    private external fun TProxyStopService(): Boolean
    private external fun TProxyIsRunning(): Boolean

    @Suppress("unused")
    private external fun TProxyGetStats(): LongArray

    private var device: ParcelFileDescriptor? = null

    @Synchronized
    fun start(configPath: String, tun: ParcelFileDescriptor): Boolean {
        try {
            stop()
            System.loadLibrary("hev-socks5-tunnel")
            device = tun
            if (TProxyStartService(configPath, tun.fd)) return true
        } catch (error: Throwable) {
            device = null
            tun.close()
            throw error
        }
        stop()
        return false
    }

    @Synchronized
    fun stop() {
        val tun = device ?: return
        device = null
        TProxyStopService()
        tun.close()
    }

    @Synchronized
    fun ended(): Boolean = device != null && !TProxyIsRunning()
}
