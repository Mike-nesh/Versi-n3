package com.thapp.gamebooster.infrastructure.adb_wireless

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@Singleton
class AdbMdnsDiscoveryManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val manager: NsdManager? get() = context.getSystemService(NsdManager::class.java)
    private val wifi: WifiManager? get() = context.applicationContext.getSystemService(WifiManager::class.java)
    private val mutable = MutableStateFlow<List<AdbDiscoveredService>>(emptyList())
    val services = mutable.asStateFlow()

    private val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "gb-adb-mdns").apply { isDaemon = true }
    }

    private data class Candidate(val service: NsdServiceInfo, val pairing: Boolean, val epoch: Long)

    private val activeClients = LinkedHashSet<String>()
    private val pending = ArrayDeque<Candidate>()
    private val listeners = ArrayList<NsdManager.DiscoveryListener>(2)
    private val serviceInfoCallbacks = LinkedHashMap<String, Any>()
    private var resolving = false
    private var resolveSeq = 0L
    private var resolveTimeoutFuture: ScheduledFuture<*>? = null
    private var epoch = 0L
    private var multicastLock: WifiManager.MulticastLock? = null

    @Synchronized
    fun start(clientId: String = DEFAULT_CLIENT): Boolean {
        activeClients.add(clientId)
        if (listeners.isNotEmpty()) return true
        val nsd = manager ?: run {
            activeClients.remove(clientId)
            return false
        }
        epoch++
        val current = epoch
        return try {
            val lock = wifi?.createMulticastLock("gb-adb-mdns")
            lock?.setReferenceCounted(false)
            lock?.acquire()
            multicastLock = lock
            for (type in TYPES) {
                val pairing = type.contains("pairing")
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(serviceType: String) = Unit
                    override fun onDiscoveryStopped(serviceType: String) = Unit
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                        synchronized(this@AdbMdnsDiscoveryManager) {
                            if (current == epoch) stopAllLocked()
                        }
                    }

                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

                    override fun onServiceFound(info: NsdServiceInfo) {
                        if (!info.serviceType.trimEnd('.').equals(type.trimEnd('.'), ignoreCase = true)) {
                            return
                        }
                        synchronized(this@AdbMdnsDiscoveryManager) {
                            if (current != epoch || listeners.isEmpty()) return
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                registerServiceInfoCallbackApi34Locked(nsd, info, pairing, current)
                            } else {
                                enqueueLegacyCandidateLocked(info, pairing, current)
                            }
                        }
                    }

                    override fun onServiceLost(info: NsdServiceInfo) {
                        synchronized(this@AdbMdnsDiscoveryManager) {
                            if (current != epoch) return
                            removeServiceLocked(info.serviceName, pairing)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                unregisterServiceInfoCallbackApi34Locked(nsd, callbackKey(info.serviceName, pairing))
                            }
                        }
                    }
                }

                listeners.add(listener)
                nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
            }
            true
        } catch (_: Exception) {
            stopAllLocked()
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun registerServiceInfoCallbackApi34Locked(
        nsd: NsdManager,
        info: NsdServiceInfo,
        pairing: Boolean,
        expectedEpoch: Long,
    ) {
        val name = info.serviceName
        if (name.isBlank() || name.length > MAX_SERVICE_NAME_LEN) return
        val key = callbackKey(name, pairing)
        if (serviceInfoCallbacks.containsKey(key)) return

        if (serviceInfoCallbacks.size >= MAX_TRACKED_SERVICES) {
            val oldestKey = serviceInfoCallbacks.keys.firstOrNull()
            if (oldestKey != null) {
                unregisterServiceInfoCallbackApi34Locked(nsd, oldestKey)
            }
        }

        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                synchronized(this@AdbMdnsDiscoveryManager) {
                    if (serviceInfoCallbacks[key] === this) {
                        serviceInfoCallbacks.remove(key)
                    }
                }
            }

            override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                synchronized(this@AdbMdnsDiscoveryManager) {
                    if (expectedEpoch != epoch) return
                    val localHost = firstLocalHostAddress(serviceInfo.hostAddresses) ?: return
                    publishResolvedLocked(
                        serviceName = serviceInfo.serviceName,
                        port = serviceInfo.port,
                        pairing = pairing,
                        hostAddress = localHost.hostAddress,
                    )
                }
            }

            override fun onServiceLost() {
                synchronized(this@AdbMdnsDiscoveryManager) {
                    if (expectedEpoch != epoch) return
                    removeServiceLocked(name, pairing)
                }
            }

            override fun onServiceInfoCallbackUnregistered() {
                synchronized(this@AdbMdnsDiscoveryManager) {
                    if (serviceInfoCallbacks[key] === this) {
                        serviceInfoCallbacks.remove(key)
                    }
                }
            }
        }

        serviceInfoCallbacks[key] = callback
        try {
            nsd.registerServiceInfoCallback(info, executor, callback)
        } catch (_: Exception) {
            serviceInfoCallbacks.remove(key)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterServiceInfoCallbackApi34Locked(nsd: NsdManager?, key: String) {
        val callback = serviceInfoCallbacks.remove(key) as? NsdManager.ServiceInfoCallback ?: return
        runCatching { nsd?.unregisterServiceInfoCallback(callback) }
    }

    private fun enqueueLegacyCandidateLocked(
        info: NsdServiceInfo,
        pairing: Boolean,
        expectedEpoch: Long,
    ) {
        if (pending.size >= MAX_TRACKED_SERVICES) return
        val duplicate = pending.any {
            it.service.serviceName == info.serviceName && it.pairing == pairing
        }
        if (!duplicate) {
            pending.addLast(Candidate(info, pairing, expectedEpoch))
        }
        resolveNextLegacyLocked()
    }

    @Suppress("DEPRECATION")
    private fun resolveNextLegacyLocked() {
        if (resolving || pending.isEmpty()) return
        val nsd = manager ?: return
        val candidate = pending.removeFirst()
        if (candidate.epoch != epoch) {
            resolveNextLegacyLocked()
            return
        }
        resolving = true
        val mySeq = ++resolveSeq
        resolveTimeoutFuture?.cancel(false)
        resolveTimeoutFuture = executor.schedule(
            { onLegacyResolveTimeout(candidate.epoch, mySeq) },
            RESOLVE_TIMEOUT_MS,
            TimeUnit.MILLISECONDS,
        )

        val callback = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                complete(null)
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                complete(serviceInfo)
            }

            private fun complete(resolved: NsdServiceInfo?) {
                synchronized(this@AdbMdnsDiscoveryManager) {
                    if (candidate.epoch != epoch || mySeq != resolveSeq) return
                    resolveTimeoutFuture?.cancel(false)
                    resolveTimeoutFuture = null
                    resolving = false
                    if (resolved != null) {
                        val host = resolved.host
                        if (host != null && isLocalHost(host)) {
                            publishResolvedLocked(
                                serviceName = resolved.serviceName,
                                port = resolved.port,
                                pairing = candidate.pairing,
                                hostAddress = host.hostAddress,
                            )
                        }
                    }
                    resolveNextLegacyLocked()
                }
            }
        }
        try {
            nsd.resolveService(candidate.service, callback)
        } catch (_: Exception) {
            resolveTimeoutFuture?.cancel(false)
            resolveTimeoutFuture = null
            resolving = false
            resolveNextLegacyLocked()
        }
    }

    private fun onLegacyResolveTimeout(expectedEpoch: Long, expectedSeq: Long) {
        synchronized(this@AdbMdnsDiscoveryManager) {
            if (epoch != expectedEpoch || resolveSeq != expectedSeq || !resolving) return
            resolveTimeoutFuture = null
            resolving = false
            resolveNextLegacyLocked()
        }
    }

    private fun publishResolvedLocked(
        serviceName: String,
        port: Int,
        pairing: Boolean,
        hostAddress: String?,
    ) {
        if (port !in 1..65_535 || serviceName.isBlank() || serviceName.length > MAX_SERVICE_NAME_LEN) {
            return
        }
        val entry = AdbDiscoveredService(
            instance = serviceName,
            port = port,
            pairing = pairing,
            hostAddress = hostAddress,
        )
        mutable.value = (mutable.value.filterNot {
            it.instance == entry.instance && it.pairing == entry.pairing
        } + entry).takeLast(MAX_TRACKED_SERVICES)
    }

    private fun removeServiceLocked(serviceName: String, pairing: Boolean) {
        mutable.value = mutable.value.filterNot {
            it.instance == serviceName && it.pairing == pairing
        }
    }

    private fun firstLocalHostAddress(addresses: List<InetAddress>): InetAddress? {
        if (addresses.isEmpty()) return null
        val localBytes = collectLocalAddressBytes()
        return addresses.firstOrNull { addr ->
            addr.isLoopbackAddress || localBytes.any { it.contentEquals(addr.address) }
        }
    }

    private fun isLocalHost(host: InetAddress): Boolean {
        if (host.isLoopbackAddress) return true
        val target = host.address
        return collectLocalAddressBytes().any { it.contentEquals(target) }
    }

    private fun collectLocalAddressBytes(): List<ByteArray> = runCatching {
        val result = ArrayList<ByteArray>(8)
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching result
        while (interfaces.hasMoreElements()) {
            val addresses = interfaces.nextElement().inetAddresses
            while (addresses.hasMoreElements()) {
                result.add(addresses.nextElement().address)
            }
        }
        result
    }.getOrDefault(emptyList())

    private fun callbackKey(serviceName: String, pairing: Boolean): String =
        "${if (pairing) "pair" else "conn"}:$serviceName"

    @Synchronized
    fun stop(clientId: String = DEFAULT_CLIENT) {
        activeClients.remove(clientId)
        if (activeClients.isNotEmpty()) return
        stopAllLocked()
    }

    private fun stopAllLocked() {
        epoch++
        resolveSeq++
        resolveTimeoutFuture?.cancel(false)
        resolveTimeoutFuture = null
        activeClients.clear()
        val nsd = manager
        for (listener in listeners) runCatching { nsd?.stopServiceDiscovery(listener) }
        listeners.clear()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val keys = serviceInfoCallbacks.keys.toList()
            for (key in keys) {
                unregisterServiceInfoCallbackApi34Locked(nsd, key)
            }
        } else {
            serviceInfoCallbacks.clear()
        }
        pending.clear()
        resolving = false
        mutable.value = emptyList()
        runCatching { multicastLock?.let { if (it.isHeld) it.release() } }
        multicastLock = null
    }

    companion object {
        const val PAIRING_SERVICE = "_adb-tls-pairing._tcp."
        const val CONNECT_SERVICE = "_adb-tls-connect._tcp."
        private const val DEFAULT_CLIENT = "default"
        private const val MAX_TRACKED_SERVICES = 32
        private const val MAX_SERVICE_NAME_LEN = 200
        private const val RESOLVE_TIMEOUT_MS = 4_000L
        private val TYPES = listOf(PAIRING_SERVICE, CONNECT_SERVICE)
    }
}
