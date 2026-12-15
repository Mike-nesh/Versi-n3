package com.thapp.gamebooster.infrastructure.system_apis

import android.app.Service
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.net.AppNetPolicy
import com.thapp.gamebooster.core.net.AppNetRule
import com.thapp.gamebooster.core.net.DnsDomainRules
import com.thapp.gamebooster.core.net.VpnFlowAdmission
import com.thapp.gamebooster.engines.vpn.relay.ConnectionOwnerResolver
import com.thapp.gamebooster.engines.vpn.relay.NativeVpnCore
import com.thapp.gamebooster.engines.vpn.relay.NativeVpnHostBridge
import com.thapp.gamebooster.engines.vpn.relay.UnderlayConnectivityMonitor
import com.thapp.gamebooster.engines.vpn.relay.VerifiedUnderlaySocketBinder
import com.thapp.gamebooster.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val LBVPN_HYBRID_METRICS_POLL_MS = 1_000L

private data class CompiledUidPolicies(
    val uids: IntArray,
    val policies: ByteArray,
    val ratesBps: IntArray,
    val blockedPackages: Set<String>,
    val capturedPackages: Set<String>,
    val bypassPackages: Set<String>,
    val throttledUidCount: Int,
)

@Suppress("ReturnCount")
internal fun LoopbackVpnFirewallService.startHybridTunnel(): Int {
    if (vpnInterface != null || hybridModeActive || hybridLaunch?.isActive == true) {
        updateVpnStatus { it.copy(error = getString(R.string.vpn_service_error_stop_previous)) }
        return Service.START_NOT_STICKY
    }
    if (!NativeVpnCore.isAvailable) {
        return degradeToBlockTunnelOrStop(getString(R.string.vpn_service_error_hybrid_validation))
    }
    val cert = runtimeCertification.evaluateHybridCertification()
    if (!cert.certified) {
        return degradeToBlockTunnelOrStop(getString(R.string.vpn_service_error_hybrid_validation))
    }
    val preconditionBlocked = LoopbackVpnFirewallService.isTemporary(this) ||
        !sessions.isSessionIdle() ||
        VpnService.prepare(this) != null ||
        anotherVpnIsActive()
    if (preconditionBlocked) {
        updateVpnStatus { it.copy(error = getString(R.string.vpn_service_error_hybrid_preconditions)) }
        cleanupAndStop()
        return Service.START_NOT_STICKY
    }
    hybridStarting = true
    if (!promoteToForeground(0)) {
        hybridStarting = false
        updateVpnStatus { it.copy(error = getString(R.string.vpn_error_generic)) }
        cleanupAndStop()
        return Service.START_NOT_STICKY
    }
    val ticket = ++generation
    hybridLaunch = lifetime.launch { launchHybridSession(ticket) }
    return Service.START_NOT_STICKY
}

internal fun LoopbackVpnFirewallService.beginProtectedGameWatcher() {
    sessionEndMonitor?.cancel()
    sessionEndMonitor = lifetime.launch {
        sessions.sessionState.collectLatest { state ->
            val activeGame = when (state) {
                is SessionState.Active -> state.packageName
                is SessionState.Ending -> state.packageName
                SessionState.Idle -> null
            }
            if (activeGame != null &&
                activeGame in activeBlockedPackages &&
                LoopbackVpnFirewallService.status.value.running
            ) {
                val msg = if (hybridModeActive) {
                    getString(R.string.vpn_service_error_hybrid_game_conflict)
                } else {
                    getString(R.string.vpn_service_error_block_game_conflict)
                }
                updateVpnStatus { it.copy(error = msg) }
                stopTunnel()
            }
        }
    }
}

internal fun LoopbackVpnFirewallService.reloadHybridPoliciesAsync() {
    val activeHandle = nativeEngineHandle
    val myGeneration = generation
    if (!hybridModeActive || activeHandle == 0L) return
    lifetime.launch {
        val compiled = withContext(Dispatchers.IO) {
            runCatching { compileUidPolicies(networkPolicies.readAppNetRules()) }.getOrNull()
        } ?: return@launch
        if (myGeneration != generation || nativeEngineHandle != activeHandle || !hybridModeActive) {
            return@launch
        }
        val limitedCount = NativeVpnCore.updatePolicies(
            handle = activeHandle,
            uids = compiled.uids,
            policies = compiled.policies,
            ratesBps = compiled.ratesBps,
        )
        if (limitedCount >= 0) {
            activeBlockedPackages = compiled.blockedPackages
            activeCapturedPackages = compiled.capturedPackages
            updateVpnStatus {
                it.copy(
                    blockedCount = compiled.blockedPackages.size,
                    capturedCount = compiled.capturedPackages.size,
                    limitedUidCount = limitedCount,
                )
            }
            notifyVpnStatus(compiled.capturedPackages.size)
        }
    }
}

internal fun LoopbackVpnFirewallService.reloadHybridDnsAsync() {
    val activeHandle = nativeEngineHandle
    val myGeneration = generation
    if (!hybridModeActive || activeHandle == 0L) return
    lifetime.launch {
        val dnsRules = withContext(Dispatchers.IO) {
            runCatching { dnsPrivacyPolicies.policies.first() }.getOrNull()
        } ?: return@launch
        if (myGeneration != generation || nativeEngineHandle != activeHandle || !hybridModeActive) {
            return@launch
        }
        pushDnsRulesToNative(activeHandle, dnsRules)
    }
}

private suspend fun LoopbackVpnFirewallService.launchHybridSession(ticket: Int) {
    var established: ParcelFileDescriptor? = null
    var monitor: UnderlayConnectivityMonitor? = null
    var handle = 0L
    try {
        val (compiled, dnsRules) = withContext(Dispatchers.IO) {
            val rules = networkPolicies.readAppNetRules()
            val dns = runCatching { dnsPrivacyPolicies.policies.first() }
                .getOrDefault(DnsDomainRules())
            compileUidPolicies(rules) to dns
        }
        if (ticket != generation) return

        if (compiled.capturedPackages.isEmpty()) {
            hybridStarting = false
            handleHybridRejected(getString(R.string.vpn_status_hybrid_no_rules))
            return
        }

        val mtu = selectTunnelMtu()
        val builder = createHybridBypassTunnelBuilder(compiled.bypassPackages, mtu)
        val fd = builder.establish()
        if (fd == null) {
            hybridStarting = false
            handleHybridRejected(getString(R.string.vpn_error_establish_failed))
            return
        }
        established = fd

        val socketBinder = VerifiedUnderlaySocketBinder(this)
        val ownerResolver = ConnectionOwnerResolver(this)
        val hostBridge = object : NativeVpnHostBridge {
            override fun onNativeProtectSocket(fd: Int): Boolean =
                socketBinder.protectAndBind(fd)

            override fun onNativeResolveOwnerUid(
                protocol: Int,
                srcIp: ByteArray,
                srcPort: Int,
                dstIp: ByteArray,
                dstPort: Int,
            ): Int = ownerResolver.resolveOwnerUid(protocol, srcIp, srcPort, dstIp, dstPort)

            override fun onNativeEngineFailure(errorCode: Int) {
                handleHybridFatal(ticket, errorCode)
            }
        }

        handle = NativeVpnCore.startEngine(
            sourceFd = fd.fd,
            mode = NativeVpnCore.MODE_HYBRID,
            mtu = mtu,
            ipv4Address = LoopbackVpnFirewallService.V4_ADDRESS,
            ipv6Address = LoopbackVpnFirewallService.V6_ADDRESS,
            hostBridge = hostBridge,
        )
        if (handle == 0L) {
            runCatching { fd.close() }
            established = null
            hybridStarting = false
            handleHybridRejected(getString(R.string.vpn_service_error_hybrid_start_failed))
            return
        }

        NativeVpnCore.updatePolicies(
            handle = handle,
            uids = compiled.uids,
            policies = compiled.policies,
            ratesBps = compiled.ratesBps,
        )
        pushDnsRulesToNative(handle, dnsRules)

        monitor = UnderlayConnectivityMonitor(
            context = this,
            binder = socketBinder,
            onUnderlayChanged = { network, observedMtu, validated ->
                if (ticket == generation && nativeEngineHandle == handle) {
                    NativeVpnCore.updateUnderlay(
                        handle = handle,
                        networkHandle = network?.networkHandle,
                        observedMtu = observedMtu,
                        validated = validated,
                        dscpOptIn = true,
                    )
                }
            },
        )

        if (ticket != generation) {
            runCatching { monitor.close() }
            runCatching { NativeVpnCore.stopEngine(handle) }
            runCatching { fd.close() }
            return
        }

        vpnInterface = fd
        nativeEngineHandle = handle
        underlayMonitor = monitor
        activeBlockedPackages = compiled.blockedPackages
        activeCapturedPackages = compiled.capturedPackages
        hybridStarting = false
        hybridModeActive = true
        monitor.start()

        updateVpnStatus {
            it.copy(
                running = true,
                blockedCount = compiled.blockedPackages.size,
                capturedCount = compiled.capturedPackages.size,
                limitedUidCount = compiled.throttledUidCount,
                refusedConnections = 0L,
                droppedPackets = 0L,
                inspectedBytes = 0L,
                ipv4Packets = 0L,
                ipv6Packets = 0L,
                activeTcpConnections = 0,
                activeUdpFlows = 0,
                dnsCacheHits = 0L,
                dnsBlockedDomains = 0L,
                shapedUploadBytes = 0L,
                shapedDownloadBytes = 0L,
                error = null,
                forwardingSupported = true,
                bandwidthThrottlingSupported = true,
                vipGraceActive = false,
            )
        }
        notifyVpnStatus(compiled.capturedPackages.size)
        beginProtectedGameWatcher()
        metricsJob = lifetime.launch { pollHybridMetrics(ticket, handle) }
    } catch (cancelled: CancellationException) {
        if (nativeEngineHandle == 0L) {
            runCatching { monitor?.close() }
            if (handle != 0L) runCatching { NativeVpnCore.stopEngine(handle) }
            runCatching { established?.close() }
        }
        throw cancelled
    } catch (error: SecurityException) {
        cleanupFailedHybridStart(ticket, monitor, handle, established, error.message)
    } catch (error: IllegalStateException) {
        cleanupFailedHybridStart(ticket, monitor, handle, established, error.message)
    } catch (error: IllegalArgumentException) {
        cleanupFailedHybridStart(ticket, monitor, handle, established, error.message)
    }
}

private fun LoopbackVpnFirewallService.cleanupFailedHybridStart(
    ticket: Int,
    monitor: UnderlayConnectivityMonitor?,
    handle: Long,
    established: ParcelFileDescriptor?,
    message: String?,
) {
    runCatching { monitor?.close() }
    if (handle != 0L && nativeEngineHandle != handle) {
        runCatching { NativeVpnCore.stopEngine(handle) }
    }
    if (established != null && vpnInterface !== established) {
        runCatching { established.close() }
    }
    if (ticket == generation) {
        hybridStarting = false
        updateVpnStatus {
            it.copy(error = message ?: getString(R.string.vpn_service_error_hybrid_start_failed))
        }
        cleanupAndStop()
    }
}

private suspend fun LoopbackVpnFirewallService.handleHybridRejected(reason: String) {
    val blocked = withContext(Dispatchers.IO) {
        runCatching { networkPolicies.blockedPackages() }.getOrDefault(emptySet())
    }
    if (blocked.isNotEmpty() && canStartBlockTunnel()) {
        updateVpnStatus {
            it.copy(
                error = getString(R.string.vpn_status_hybrid_degraded_block_only),
                forwardingSupported = false,
                bandwidthThrottlingSupported = false,
            )
        }
        startBlockTunnel(blocked)
    } else {
        updateVpnStatus { it.copy(error = reason) }
        cleanupAndStop()
    }
}

private fun LoopbackVpnFirewallService.handleHybridFatal(ticket: Int, errorCode: Int) {
    lifetime.launch {
        if (ticket == generation && hybridModeActive) {
            updateVpnStatus {
                it.copy(
                    error = getString(R.string.vpn_service_error_hybrid_fault) +
                        " ($errorCode)",
                )
            }
            cleanupAndStop()
        }
    }
}

private suspend fun LoopbackVpnFirewallService.pollHybridMetrics(
    ticket: Int,
    handle: Long,
) {
    while (lifetime.isActive && ticket == generation && nativeEngineHandle == handle) {
        delay(LBVPN_HYBRID_METRICS_POLL_MS)
        if (ticket != generation || nativeEngineHandle != handle) break
        val snapshot = NativeVpnCore.readEngineMetrics(handle)
        if (snapshot != null) {
            publishEngineMetrics(ticket, snapshot)
        }
        if (!NativeVpnCore.isEngineRunning(handle)) {
            updateVpnStatus { it.copy(error = getString(R.string.vpn_service_error_hybrid_stopped)) }
            cleanupAndStop()
            break
        }
    }
}

private fun pushDnsRulesToNative(handle: Long, rules: DnsDomainRules) {
    val joined = rules.blocked.sorted().joinToString("\n")
    NativeVpnCore.updateDnsRules(handle, rules.active, joined)
}

private fun LoopbackVpnFirewallService.compileUidPolicies(
    rules: Map<String, AppNetRule>,
): CompiledUidPolicies {
    val pm = packageManager
    val blockedPackages = linkedSetOf<String>()
    val capturedPackages = linkedSetOf<String>()
    val bypassPackages = linkedSetOf<String>()

    // Strictest policy wins if multiple packages share an Android UID: BLOCK > THROTTLE > ALLOW.
    val uidPolicy = LinkedHashMap<Int, AppNetPolicy>()
    val uidRate = LinkedHashMap<Int, Int>()

    for ((pkg, rule) in rules) {
        if (pkg == packageName || !AppNetRule.isValidPackage(pkg)) continue
        val uid = try {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(pkg, 0).uid
        } catch (_: PackageManager.NameNotFoundException) {
            continue
        }
        if (uid < VpnFlowAdmission.FIRST_APPLICATION_UID) continue

        when (rule.policy) {
            AppNetPolicy.BYPASS -> bypassPackages.add(pkg)
            AppNetPolicy.BLOCK -> {
                blockedPackages.add(pkg)
                capturedPackages.add(pkg)
                uidPolicy[uid] = AppNetPolicy.BLOCK
                uidRate.remove(uid)
            }
            AppNetPolicy.THROTTLE -> {
                capturedPackages.add(pkg)
                val existing = uidPolicy[uid]
                if (existing != AppNetPolicy.BLOCK) {
                    uidPolicy[uid] = AppNetPolicy.THROTTLE
                    val candidateRate = rule.limitBytesPerSecond ?: AppNetRule.MIN_CUSTOM_RATE
                    val prevRate = uidRate[uid]
                    uidRate[uid] = if (prevRate == null) candidateRate else minOf(prevRate, candidateRate)
                }
            }
            AppNetPolicy.ALLOW -> {
                capturedPackages.add(pkg)
                if (uid !in uidPolicy) {
                    uidPolicy[uid] = AppNetPolicy.ALLOW
                }
            }
        }
    }

    // Exclude every installed package whose policy is implicitly BYPASS (not in capturedPackages)
    // so games and uncaptured apps exit directly through the Linux kernel without TUN latency.
    @Suppress("DEPRECATION")
    val installed = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
    for (app in installed) {
        val pkg = app.packageName
        if (pkg != packageName && pkg !in capturedPackages && AppNetRule.isValidPackage(pkg)) {
            bypassPackages.add(pkg)
        }
    }

    val count = uidPolicy.size
    val uids = IntArray(count)
    val policies = ByteArray(count)
    val rates = IntArray(count)
    var throttledCount = 0
    var idx = 0
    for ((uid, policy) in uidPolicy) {
        uids[idx] = uid
        when (policy) {
            AppNetPolicy.BYPASS -> {
                policies[idx] = NativeVpnCore.POLICY_BYPASS
                rates[idx] = 0
            }
            AppNetPolicy.ALLOW -> {
                policies[idx] = NativeVpnCore.POLICY_ALLOW
                rates[idx] = 0
            }
            AppNetPolicy.THROTTLE -> {
                policies[idx] = NativeVpnCore.POLICY_THROTTLE
                rates[idx] = uidRate[uid] ?: AppNetRule.MIN_CUSTOM_RATE
                throttledCount++
            }
            AppNetPolicy.BLOCK -> {
                policies[idx] = NativeVpnCore.POLICY_BLOCK
                rates[idx] = 0
            }
        }
        idx++
    }

    return CompiledUidPolicies(
        uids = uids,
        policies = policies,
        ratesBps = rates,
        blockedPackages = blockedPackages,
        capturedPackages = capturedPackages,
        bypassPackages = bypassPackages,
        throttledUidCount = throttledCount,
    )
}

private fun LoopbackVpnFirewallService.degradeToBlockTunnelOrStop(fallbackError: String): Int {
    if (!promoteToForeground(0)) {
        updateVpnStatus { it.copy(error = fallbackError) }
        cleanupAndStop()
        return Service.START_NOT_STICKY
    }
    val ticket = ++commandRevision
    lifetime.launch {
        val blocked = withContext(Dispatchers.IO) {
            runCatching { networkPolicies.blockedPackages() }.getOrDefault(emptySet())
        }
        if (ticket != commandRevision) return@launch
        if (blocked.isNotEmpty() && canStartBlockTunnel()) {
            updateVpnStatus {
                it.copy(
                    error = getString(R.string.vpn_status_hybrid_degraded_block_only),
                    forwardingSupported = false,
                    bandwidthThrottlingSupported = false,
                )
            }
            startBlockTunnel(blocked)
        } else {
            updateVpnStatus { it.copy(error = fallbackError) }
            cleanupAndStop()
        }
    }
    return Service.START_NOT_STICKY
}
