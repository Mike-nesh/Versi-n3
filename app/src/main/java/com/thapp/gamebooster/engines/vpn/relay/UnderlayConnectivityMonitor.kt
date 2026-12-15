package com.thapp.gamebooster.engines.vpn.relay

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Mandatory Android SDK bridge tracking the active validated non-VPN underlay network
 * and pushing network handle + MTU transitions into the Rust VPN engine.
 */
class UnderlayConnectivityMonitor(
    context: Context,
    private val binder: VerifiedUnderlaySocketBinder,
    private val onUnderlayChanged: (network: Network?, observedMtu: Int?, validated: Boolean) -> Unit,
) : Closeable {
    private val connectivityManager: ConnectivityManager? =
        context.getSystemService(ConnectivityManager::class.java)
    private val registered = AtomicBoolean(false)
    private val trackedNetworks = ConcurrentHashMap<Network, TrackedLink>()

    private data class TrackedLink(
        val validated: Boolean = false,
        val mtu: Int? = null,
        val priority: Int = 0,
    )

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
            val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val priority = transportPriority(caps)
            trackedNetworks.compute(network) { _, prev ->
                TrackedLink(
                    validated = validated,
                    mtu = prev?.mtu ?: readMtu(network),
                    priority = priority,
                )
            }
            publishBestUnderlay()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            val mtu = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                linkProperties.mtu.takeIf { it > 0 }
            } else {
                null
            }
            trackedNetworks.computeIfPresent(network) { _, prev ->
                prev.copy(mtu = mtu)
            }
            publishBestUnderlay()
        }

        override fun onLost(network: Network) {
            trackedNetworks.remove(network)
            publishBestUnderlay()
        }
    }

    fun start() {
        val cm = connectivityManager ?: return
        if (!registered.compareAndSet(false, true)) return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, callback)
        }.onFailure {
            registered.set(false)
        }
        seedFromActiveNetwork(cm)
    }

    override fun close() {
        if (!registered.compareAndSet(true, false)) return
        runCatching { connectivityManager?.unregisterNetworkCallback(callback) }
        trackedNetworks.clear()
        binder.updateUnderlayNetwork(null)
    }

    private fun seedFromActiveNetwork(cm: ConnectivityManager) {
        val active = runCatching { cm.activeNetwork }.getOrNull() ?: return
        val caps = runCatching { cm.getNetworkCapabilities(active) }.getOrNull() ?: return
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        trackedNetworks[active] = TrackedLink(
            validated = validated,
            mtu = readMtu(active),
            priority = transportPriority(caps),
        )
        publishBestUnderlay()
    }

    private fun readMtu(network: Network): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching {
            connectivityManager?.getLinkProperties(network)?.mtu?.takeIf { it > 0 }
        }.getOrNull()
    }

    private fun publishBestUnderlay() {
        val best = trackedNetworks.entries
            .sortedWith(
                compareByDescending<Map.Entry<Network, TrackedLink>> { it.value.validated }
                    .thenByDescending { it.value.priority },
            )
            .firstOrNull()
        val network = best?.key
        val link = best?.value
        binder.updateUnderlayNetwork(if (link?.validated == true) network else null)
        onUnderlayChanged(network, link?.mtu, link?.validated == true)
    }

    private fun transportPriority(caps: NetworkCapabilities): Int = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 3
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 2
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 1
        else -> 0
    }
}
