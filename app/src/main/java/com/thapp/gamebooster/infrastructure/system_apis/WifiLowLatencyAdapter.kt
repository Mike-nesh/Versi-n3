package com.thapp.gamebooster.infrastructure.system_apis

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WifiLowLatencyAdapter @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private var lock: WifiManager.WifiLock? = null

    val held: Boolean
        get() = synchronized(this) { lock?.isHeld == true }

    @Synchronized
    fun acquireForForegroundSession(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        if (lock?.isHeld == true) return true
        return runCatching {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return false
            if (!wifi.isWifiEnabled) return false
            val next = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "gb_wifi_low_latency")
            next.setReferenceCounted(false)
            next.acquire()
            lock = next
            next.isHeld
        }.getOrDefault(false)
    }

    @Synchronized
    fun releaseWifiLowLatency() {
        val current = lock
        lock = null
        if (current?.isHeld == true) runCatching { current.release() }
    }
}
