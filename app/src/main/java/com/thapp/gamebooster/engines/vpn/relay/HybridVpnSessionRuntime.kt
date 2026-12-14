package com.thapp.gamebooster.engines.vpn.relay

import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.net.DnsDomainRules
import com.thapp.gamebooster.core.net.UnderlayMtuEpoch
import com.thapp.gamebooster.core.net.VpnTransportReadiness
import com.thapp.gamebooster.core.net.VpnTunSourceGuard
import com.thapp.gamebooster.engines.vpn.dns.DnsPacketGateway
import com.thapp.gamebooster.engines.vpn.policy.VpnForwardingPolicyVerifier
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class HybridVpnSessionRuntime(
    private val service: VpnService,
    private val tun: ParcelFileDescriptor,
    config: SessionConfig,
    private val verifier: VpnForwardingPolicyVerifier,
    private val readiness: () -> VpnTransportReadiness,
    private val onFatal: (IOException) -> Unit,
) : Closeable {
    @Suppress("ArrayInDataClass")
    data class SessionConfig(
        val configuredMtu: Int,
        val expectedIpv4Address: ByteArray,
        val expectedIpv6Address: ByteArray,
        val appliedPackages: Set<String>,
        val scope: VpnForwardingPolicyVerifier.Scope,
        val dnsRules: DnsDomainRules,
        val dnsPolicyUpdates: Flow<DnsDomainRules>,
        val preferredNetworkHandle: Long? = null,
    )

    private val configuredMtu: Int = config.configuredMtu
    private val appliedPackages: Set<String> = config.appliedPackages
    private val scope: VpnForwardingPolicyVerifier.Scope = config.scope
    private val dnsRules: DnsDomainRules = config.dnsRules
    private val dnsPolicyUpdates: Flow<DnsDomainRules> = config.dnsPolicyUpdates
    private val preferredNetworkHandle: Long? = config.preferredNetworkHandle

    init {
        require(configuredMtu in 1280..1500)
        require(appliedPackages.isNotEmpty())
        require(appliedPackages == scope.capturedPackages)
    }

    data class Snapshot(
        val running: Boolean,
        val underlayGeneration: Long?,
        val underlayNetworkHandle: Long?,
        val input: HybridTunPacketReader.Snapshot?,
        val transport: HybridVpnTransportCoordinator.Counters?,
    )

    private val sourceGuard = VpnTunSourceGuard(
        config.expectedIpv4Address,
        config.expectedIpv6Address,
    )
    private val ownershipLock = Any()
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val faultSent = AtomicBoolean(false)
    private val watchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var watchdog: Job? = null
    @Volatile private var dnsWatcher: Job? = null
    private val epoch = UnderlayMtuEpoch(configuredMtu)
    @Volatile private var boundGeneration: Long? = null
    @Volatile private var transport: HybridVpnTransportCoordinator? = null
    @Volatile private var input: HybridTunPacketReader? = null

    private val monitor = UnderlayConnectivityMonitor(
        context = service,
        epoch = epoch,
        onEpochChanged = { state ->
            val bound = boundGeneration
            if (bound != null && bound != state.generation && !closed.get()) {
                notifyFatal(IOException(service.getString(R.string.vpn_hybrid_err_link_changed)))
            }
        },
        preferredNetworkHandle = preferredNetworkHandle,
    )

    @Suppress("LongMethod", "ReturnCount")
    suspend fun start(): Boolean = try {
        withContext(Dispatchers.IO) {
            if (!started.compareAndSet(false, true) || closed.get()) {
                return@withContext false
            }
            if (!isReady() || !monitor.start()) {
                close()
                return@withContext false
            }
            val discoveryStartedAt = SystemClock.elapsedRealtime()
            val selected = withTimeoutOrNull(UNDERLAY_DISCOVERY_MILLIS) {
                var result: Pair<UnderlayMtuEpoch.State, android.net.Network>? = null
                while (coroutineContext.isActive && !closed.get() && isReady()) {
                    val state = epoch.readUnderlayMtuState()
                    val network = monitor.verifiedNetworkForEpoch(state.generation)
                    if (network != null && state.validated &&
                        state.effectiveTunMtu != null &&
                        state.effectiveTunMtu in 1280..configuredMtu) {
                        val matchesPreferred = preferredNetworkHandle == null ||
                            state.networkHandle == preferredNetworkHandle
                        val waitedEnough =
                            SystemClock.elapsedRealtime() - discoveryStartedAt >= PREFERRED_WAIT_MILLIS
                        if (matchesPreferred || waitedEnough) {
                            result = state to network
                            break
                        }
                    }
                    delay(DISCOVERY_POLL_MILLIS)
                }
                result
            }
            if (selected == null || closed.get()) {
                close()
                return@withContext false
            }

            monitor.lockSelection()
            val (networkEpoch, network) = selected
            val confirmedEpoch = epoch.readUnderlayMtuState()
            if (!confirmedEpoch.validated ||
                confirmedEpoch.generation != networkEpoch.generation ||
                confirmedEpoch.networkHandle != network.networkHandle) {
                close()
                return@withContext false
            }
            if (confirmedEpoch.effectiveTunMtu == null) {
                close()
                return@withContext false
            }

            if (!runCatching { service.setUnderlyingNetworks(arrayOf(network)) }.getOrDefault(false)) {
                close()
                return@withContext false
            }

            val binder = VerifiedUnderlaySocketBinder(
                service, network, epoch, networkEpoch.generation,
            )
            val instance = HybridVpnTransportCoordinator(
                tun = tun,
                policySpec = HybridVpnTransportCoordinator.TunnelPolicySpec(
                    mtu = configuredMtu,
                    configuredAllowedPackages = appliedPackages,
                    scope = scope,
                ),
                verifier = verifier,
                dnsGateway = DnsPacketGateway(dnsRules),
                underlayMtu = epoch,
                guards = HybridVpnTransportCoordinator.TransportGuards(
                    socketBinder = binder,
                    sourceGuard = sourceGuard,
                    readiness = readiness,
                    fatalError = ::notifyFatal,
                ),
            )
            val acceptedTransport = synchronized(ownershipLock) {
                if (closed.get()) false else {
                    transport = instance
                    boundGeneration = networkEpoch.generation
                    true
                }
            }
            if (!acceptedTransport) {
                instance.close()
                return@withContext false
            }
            if (closed.get() || !isReady() || !instance.start() ||
                epoch.readUnderlayMtuState().generation != networkEpoch.generation) {
                close()
                return@withContext false
            }
            val reader = try {
                HybridTunPacketReader(
                    tun,
                    configuredMtu,
                    transportReady = {
                        !closed.get() && isReady() &&
                            epoch.readUnderlayMtuState().generation == networkEpoch.generation &&
                            verifier.isScopeStillCurrent(scope.revision) &&
                            instance.counters().running
                    },
                    acceptPacket = instance::offerTunPacket,
                    onStoppedUnexpectedly = ::notifyFatal,
                )
            } catch (_: IOException) {
                close()
                return@withContext false
            }
            val acceptedReader = synchronized(ownershipLock) {
                if (closed.get()) false else {
                    input = reader
                    true
                }
            }
            if (!acceptedReader) {
                reader.close()
                return@withContext false
            }
            if (closed.get() || !reader.start() ||
                epoch.readUnderlayMtuState().generation != networkEpoch.generation) {
                close()
                return@withContext false
            }
            dnsWatcher = watchdogScope.launch {
                try {
                    dnsPolicyUpdates.collectLatest { rules ->
                        if (!closed.get()) instance.updateDnsRules(rules)
                    }
                } catch (_: CancellationException) {

                } catch (_: Exception) {
                    notifyFatal(IOException(service.getString(R.string.vpn_hybrid_err_dns_update_failed)))
                }
            }
            watchdog = watchdogScope.launch {
                while (isActive && !closed.get()) {
                    delay(WATCHDOG_INTERVAL_MILLIS)
                    if (closed.get()) break
                    if (!isReady() ||
                        !verifier.isScopeStillCurrent(scope.revision) ||
                        epoch.readUnderlayMtuState().generation != networkEpoch.generation ||
                        !instance.counters().running ||
                        !reader.readTunReaderStats().running) {
                        notifyFatal(
                            IOException(service.getString(R.string.vpn_hybrid_err_link_or_auth_lost)),
                        )
                        break
                    }
                }
            }
            true
        }
    } catch (error: CancellationException) {
        close()
        throw error
    } catch (_: RuntimeException) {
        close()
        false
    }

    fun readHybridSessionState(): Snapshot = Snapshot(
        running = !closed.get() &&
            input?.readTunReaderStats()?.running == true &&
            transport?.counters()?.running == true,
        underlayGeneration = boundGeneration,
        underlayNetworkHandle = epoch.readUnderlayMtuState().networkHandle,
        input = input?.readTunReaderStats(),
        transport = transport?.counters(),
    )

    private fun isReady(): Boolean = runCatching {
        readiness().canForwardNetworkTraffic
    }.getOrDefault(false)

    private fun notifyFatal(reason: IOException) {
        if (!closed.get() && faultSent.compareAndSet(false, true)) {
            Thread({
                close()
                runCatching { onFatal(reason) }
            }, "gb-vpn-hybrid-failsafe").apply {
                isDaemon = true
                start()
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        boundGeneration = null
        watchdog?.cancel()
        watchdog = null
        dnsWatcher?.cancel()
        dnsWatcher = null
        watchdogScope.cancel()
        verifier.revokeIfRevision(scope.revision)
        val (reader, coordinator) = synchronized(ownershipLock) {
            val owned = input to transport
            input = null
            transport = null
            owned
        }
        runCatching { reader?.close() }
        runCatching { coordinator?.close() }
        runCatching { monitor.close() }
    }

    private companion object {
        const val UNDERLAY_DISCOVERY_MILLIS = 4_000L
        const val PREFERRED_WAIT_MILLIS = 800L
        const val DISCOVERY_POLL_MILLIS = 50L
        const val WATCHDOG_INTERVAL_MILLIS = 250L
    }
}
