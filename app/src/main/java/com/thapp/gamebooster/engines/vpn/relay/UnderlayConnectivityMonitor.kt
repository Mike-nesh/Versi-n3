package com.thapp.gamebooster.engines.vpn.relay

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.thapp.gamebooster.core.net.PathMtuPolicy
import com.thapp.gamebooster.core.net.UnderlayMtuEpoch
import java.io.Closeable

class UnderlayConnectivityMonitor(
    context: Context,
    private val epoch: UnderlayMtuEpoch,
    private val onEpochChanged: (UnderlayMtuEpoch.State) -> Unit,
    private val preferredNetworkHandle: Long? = null,
) : Closeable {
    private val connectivity = context.getSystemService(
        Context.CONNECTIVITY_SERVICE,
    ) as ConnectivityManager

    private class Candidate {
        var caps: NetworkCapabilities? = null
        var links: LinkProperties? = null
    }

    private val lock = Any()
    private val candidates = LinkedHashMap<Network, Candidate>(MAX_NETWORKS)
    private var selected: Network? = null
    private var selectionLocked = false
    private var registered = false
    private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var shutDown = false

    fun start(): Boolean {
        synchronized(lock) {
            if (shutDown) return false
            if (registered) return true
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val observer = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val changed = synchronized(lock) {
                        if (shutDown || !registered) null
                        else {
                            addCandidate(network)?.also { candidate ->
                                candidate.caps = runCatching {
                                    connectivity.getNetworkCapabilities(network)
                                }.getOrNull()
                                candidate.links = runCatching {
                                    connectivity.getLinkProperties(network)
                                }.getOrNull()
                            }
                            evaluate()
                        }
                    }
                    changed?.let(::notifyChange)
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    caps: NetworkCapabilities,
                ) {
                    val changed = synchronized(lock) {
                        if (shutDown || !registered) null
                        else {
                            val candidate = addCandidate(network)
                            candidate?.caps = caps
                            evaluate()
                        }
                    }
                    changed?.let(::notifyChange)
                }

                override fun onLinkPropertiesChanged(
                    network: Network,
                    properties: LinkProperties,
                ) {
                    val changed = synchronized(lock) {
                        if (shutDown || !registered) null
                        else {
                            val candidate = addCandidate(network)
                            candidate?.links = properties
                            evaluate()
                        }
                    }
                    changed?.let(::notifyChange)
                }

                override fun onLost(network: Network) {
                    val changed = synchronized(lock) {
                        if (shutDown || !registered) null
                        else {
                            candidates.remove(network)
                            if (selected == network) selected = null
                            evaluate()
                        }
                    }
                    changed?.let(::notifyChange)
                }

                override fun onUnavailable() {
                    val changed = synchronized(lock) {
                        if (shutDown || !registered) null
                        else {
                            candidates.clear()
                            selected = null
                            evaluate()
                        }
                    }
                    changed?.let(::notifyChange)
                }
            }
            callback = observer
            registered = true
            try {
                connectivity.registerNetworkCallback(request, observer)
            } catch (_: RuntimeException) {
                callback = null
                registered = false
                candidates.clear()
                selected = null
                epoch.changed(null, null, false)
                return false
            }
            return true
        }
    }

    fun lockSelection() {
        synchronized(lock) {
            selectionLocked = true
        }
    }

    private fun addCandidate(network: Network): Candidate? {
        candidates[network]?.let { return it }
        if (candidates.size >= MAX_NETWORKS) return null
        return Candidate().also { candidates[network] = it }
    }

    private fun usable(value: Candidate?, requireValidated: Boolean = true): Boolean {
        val cap = value?.caps ?: return false
        val props = value.links ?: return false
        return cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!requireValidated || cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) &&
            cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            !cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            PathMtuPolicy.safeTunMtu(readEffectivePhysicalMtu(props), ipv6Required = true) != null
    }

    private fun readEffectivePhysicalMtu(properties: LinkProperties): Int =
        PhysicalUnderlayMtu.read(properties) ?: PathMtuPolicy.IPV6_MIN_MTU

    private fun preference(cap: NetworkCapabilities?): Int = when {
        cap?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> 3
        cap?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> 2
        cap?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> 1
        else -> 0
    }

    private fun evaluate(): UnderlayMtuEpoch.State? {
        val hasValidatedCandidate = candidates.values.any { usable(it, requireValidated = true) }
        val requireValidated = hasValidatedCandidate
        val preferredCandidate = if (!selectionLocked && preferredNetworkHandle != null) {
            candidates.entries.firstOrNull { (net, cand) ->
                net.networkHandle == preferredNetworkHandle && usable(cand, requireValidated)
            }?.key
        } else {
            null
        }
        val retained = selected?.takeIf { usable(candidates[it], requireValidated) }
        val winner = when {
            preferredCandidate != null -> preferredCandidate
            selectionLocked && retained != null -> retained
            retained != null -> {

                val best = bestUsableCandidate(requireValidated)
                if (best != null &&
                    preference(candidates[best]?.caps) > preference(candidates[retained]?.caps)) {
                    best
                } else {
                    retained
                }
            }
            else -> bestUsableCandidate(requireValidated)
        }
        selected = winner
        val mtu = winner?.let { candidates[it]?.links?.let(::readEffectivePhysicalMtu) }
        val before = epoch.readUnderlayMtuState()
        val after = epoch.changed(
            networkHandle = winner?.networkHandle,
            physicalMtu = mtu,
            internetValidated = winner != null,
        )
        return after.takeIf { it.generation != before.generation }
    }

    private fun bestUsableCandidate(requireValidated: Boolean): Network? =
        candidates.entries
            .asSequence()
            .filter { usable(it.value, requireValidated) }
            .maxWithOrNull(
                compareBy<Map.Entry<Network, Candidate>> {
                    if (preferredNetworkHandle != null &&
                        it.key.networkHandle == preferredNetworkHandle) 1 else 0
                }.thenBy {
                    preference(it.value.caps)
                }.thenBy {
                    it.key.networkHandle
                },
            )?.key

    private fun notifyChange(state: UnderlayMtuEpoch.State) {
        runCatching { onEpochChanged(state) }
    }

    fun readUnderlayMtuState(): UnderlayMtuEpoch.State = epoch.readUnderlayMtuState()

    fun verifiedNetworkForEpoch(generation: Long): Network? =
        synchronized(lock) {
            if (shutDown || !registered) return@synchronized null
            val network = selected ?: return@synchronized null
            if (!usable(candidates[network], requireValidated = false)) return@synchronized null
            val current = epoch.readUnderlayMtuState()
            if (!current.validated || current.generation != generation ||
                current.networkHandle != network.networkHandle) null
            else network
        }

    override fun close() {
        val oldCallback: ConnectivityManager.NetworkCallback?
        val changed: UnderlayMtuEpoch.State?
        synchronized(lock) {
            if (shutDown) return
            shutDown = true
            oldCallback = callback
            callback = null
            registered = false
            selectionLocked = false
            candidates.clear()
            selected = null
            changed = evaluate()
        }
        oldCallback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        changed?.let(::notifyChange)
    }

    companion object {
        private const val MAX_NETWORKS = 16

        fun hasValidatedPhysicalUnderlay(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val networks = buildList {
                cm.activeNetwork?.let(::add)
                @Suppress("DEPRECATION")
                cm.allNetworks.forEach { if (it !in this) add(it) }
            }
            return networks.any { network ->
                val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: return@any false
                val props = runCatching { cm.getLinkProperties(network) }.getOrNull() ?: return@any false
                val mtu = PhysicalUnderlayMtu.read(props) ?: PathMtuPolicy.IPV6_MIN_MTU
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    PathMtuPolicy.safeTunMtu(mtu, ipv6Required = true) != null
            }
        }
    }
}
