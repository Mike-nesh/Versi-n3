package com.thapp.gamebooster.infrastructure.system_apis

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MultipathNetworkAdapter @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun readNetworkRoute(): NetworkRouteSnapshot {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = runCatching { manager?.activeNetwork }.getOrNull()
        val capabilities = runCatching { network?.let { manager?.getNetworkCapabilities(it) } }.getOrNull()
        val preference = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && network != null) {
            runCatching { manager?.getMultipathPreference(network) }.getOrNull()
        } else null
        return NetworkRouteSnapshot(
            connected = capabilities != null,
            wifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true,
            cellular = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true,
            validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
            vpnActive = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true,
            multipathPreference = preference,
            capturedAtMillis = System.currentTimeMillis(),
        )
    }
}
