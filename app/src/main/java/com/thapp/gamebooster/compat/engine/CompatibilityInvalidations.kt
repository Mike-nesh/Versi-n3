package com.thapp.gamebooster.compat.engine

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import com.thapp.gamebooster.infrastructure.adb_wireless.RemoteInputPairingService
import com.thapp.gamebooster.session.GameSessionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

class CompatibilityInvalidations @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessions: GameSessionManager,
    private val pairing: RemoteInputPairingService,
) {
    fun events(): Flow<Unit> = merge(
        systemEvents(),
        sessions.sessionState.map { Unit },
        pairing.pairingState.map { Unit },
    ).conflate()

    private fun systemEvents(): Flow<Unit> = callbackFlow {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(Unit) }
            override fun onLost(network: Network) { trySend(Unit) }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(Unit)
            }
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                trySend(Unit)
            }
        }
        val networkRegistered = runCatching {
            val request = NetworkRequest.Builder().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) clearCapabilities()
            }.build()
            manager?.registerNetworkCallback(request, callback)
            manager != null
        }.getOrDefault(false)
        val prefs = context.getSharedPreferences(
            "authorization_channel", Context.MODE_PRIVATE)
        val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            trySend(Unit)
        }
        prefs.registerOnSharedPreferenceChangeListener(changed)
        trySend(Unit)
        awaitClose {
            if (networkRegistered) {
                runCatching { manager?.unregisterNetworkCallback(callback) }
            }
            prefs.unregisterOnSharedPreferenceChangeListener(changed)
        }
    }
}
