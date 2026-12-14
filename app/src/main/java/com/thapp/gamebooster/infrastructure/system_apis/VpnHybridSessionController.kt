package com.thapp.gamebooster.infrastructure.system_apis

import android.app.Service
import android.net.VpnService
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.net.VpnTransportReadiness
import com.thapp.gamebooster.engines.vpn.relay.HybridVpnServiceAssembler
import com.thapp.gamebooster.session.SessionState
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val LBVPN_NETWORK_RETRY_DELAY_MS = 1_000L

@Suppress("ReturnCount")
internal fun LoopbackVpnFirewallService.startHybridTunnel(): Int {
    if (vpnInterface != null || hybridSession != null || hybridLaunch?.isActive == true) {
        updateVpnStatus { it.copy(error = getString(R.string.vpn_service_error_stop_previous)) }
        return Service.START_NOT_STICKY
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
                LoopbackVpnFirewallService.status.value.running) {
                updateVpnStatus { it.copy(error = getString(R.string.vpn_service_error_block_game_conflict)) }
                stopTunnel()
            }
        }
    }
}

private fun LoopbackVpnFirewallService.evaluateHybridReadiness(
    activeUnderlayConfirmed: Boolean = false,
): VpnTransportReadiness {
    val cert = runtimeCertification.evaluateHybridCertification()
    val underlayReady = activeUnderlayConfirmed || cert.underlayReady
    val certified = cert.verifierReady && underlayReady
    return VpnTransportReadiness(
        userConsentedToVpn = VpnService.prepare(this) == null,
        vipAuthorized = true,
        protocolCoverageValidated = certified,
        instrumentedDeviceValidated = certified,
    )
}

private suspend fun LoopbackVpnFirewallService.launchHybridSession(ticket: Int) {
    val assembler = HybridVpnServiceAssembler(forwardingVerifier, dnsPrivacyPolicies)
    try {
        val cachedReadiness = AtomicReference(
            withContext(Dispatchers.IO) { evaluateHybridReadiness() },
        )
        val result = withContext(NonCancellable) {
            assembler.establishAndStart(
                service = this@launchHybridSession,
                createBuilder = ::createVpnBuilder,
                sessionLabel = getString(R.string.vpn_title),
                configuredMtu = selectTunnelMtu(),
                expectedIpv4Address = LoopbackVpnFirewallService.V4_ADDRESS,
                expectedIpv6Address = LoopbackVpnFirewallService.V6_ADDRESS,
                readiness = {
                    if (ticket != generation) {
                        VpnTransportReadiness()
                    } else {
                        cachedReadiness.get()
                    }
                },
                onFatal = { error -> handleHybridFatal(ticket, error) },
            )
        }
        if (ticket != generation) {
            if (result is HybridVpnServiceAssembler.Result.Started) {
                withContext(NonCancellable + Dispatchers.IO) { result.session.close() }
            }
            return
        }
        hybridStarting = false
        when (result) {
            is HybridVpnServiceAssembler.Result.Rejected -> handleHybridRejected(result.reason)
            is HybridVpnServiceAssembler.Result.Started ->
                applyHybridSessionStarted(ticket, result.session, cachedReadiness)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: IOException) {
        onHybridLaunchFailure(ticket, error.message)
    } catch (error: SecurityException) {
        onHybridLaunchFailure(ticket, error.message)
    } catch (error: IllegalStateException) {
        onHybridLaunchFailure(ticket, error.message)
    }
}

private fun LoopbackVpnFirewallService.onHybridLaunchFailure(ticket: Int, message: String?) {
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

private fun LoopbackVpnFirewallService.handleHybridFatal(ticket: Int, error: IOException) {
    lifetime.launch {
        if (ticket == generation) {
            updateVpnStatus {
                it.copy(error = error.message ?: getString(R.string.vpn_service_error_hybrid_fault))
            }
            cleanupAndStop()
        }
    }
}

private fun LoopbackVpnFirewallService.applyHybridSessionStarted(
    ticket: Int,
    session: HybridVpnServiceAssembler.Session,
    cachedReadiness: AtomicReference<VpnTransportReadiness>,
) {
    hybridSession = session
    updateVpnStatus {
        it.copy(
            running = true,
            blockedCount = session.blockedPackages.size,
            capturedCount = session.capturedPackages.size,
            limitedUidCount = session.throttledUidCount,
            error = null,
            forwardingSupported = true,
            bandwidthThrottlingSupported = true,
            vipGraceActive = false,
        )
    }
    notifyVpnStatus(session.capturedPackages.size)
    beginHybridGameWatcher(session)
    hybridStatistics = lifetime.launch { pollHybridStatistics(ticket, session, cachedReadiness) }
}

private fun LoopbackVpnFirewallService.beginHybridGameWatcher(
    session: HybridVpnServiceAssembler.Session,
) {
    sessionEndMonitor?.cancel()
    sessionEndMonitor = lifetime.launch {
        sessions.sessionState.collectLatest { state ->
            val game = when (state) {
                is SessionState.Active -> state.packageName
                is SessionState.Ending -> state.packageName
                SessionState.Idle -> null
            }
            if (game != null && game in session.blockedPackages && hybridSession === session) {
                updateVpnStatus { it.copy(error = getString(R.string.vpn_service_error_hybrid_game_conflict)) }
                stopTunnel()
            }
        }
    }
}

private suspend fun LoopbackVpnFirewallService.pollHybridStatistics(
    ticket: Int,
    session: HybridVpnServiceAssembler.Session,
    cachedReadiness: AtomicReference<VpnTransportReadiness>,
) {
    var polling = true
    while (polling && lifetime.isActive && ticket == generation) {
        delay(LBVPN_NETWORK_RETRY_DELAY_MS)
        val snapshot = session.runtime.readHybridSessionState()
        if (!snapshot.running) {
            updateVpnStatus { it.copy(error = getString(R.string.vpn_service_error_hybrid_stopped)) }
            cleanupAndStop()
            polling = false
        } else {
            val refreshed = withContext(Dispatchers.IO) {
                evaluateHybridReadiness(activeUnderlayConfirmed = snapshot.underlayNetworkHandle != null)
            }
            cachedReadiness.set(refreshed)
            val t = snapshot.transport
            if (t != null) {
                val totalDropped = t.repliesDropped +
                    t.malformedPacketsRejected +
                    t.fragmentsRejected +
                    t.ipv6ExtensionsRejected
                updateVpnStatus {
                    it.copy(
                        refusedConnections = t.explicitlyRefusedReplies,
                        droppedPackets = totalDropped,
                        inspectedBytes = snapshot.input?.receivedBytes ?: 0L,
                        activeTcpConnections = t.tcpConnections,
                        activeUdpFlows = t.udpFlows,
                        dnsCacheHits = t.dnsCacheHits,
                        dnsBlockedDomains = t.dnsBlockedDomains,
                        shapedUploadBytes = t.qosUploadBytes,
                        shapedDownloadBytes = t.qosDownloadBytes,
                        limitedUidCount = t.qosLimitedUids,
                    )
                }
            }
        }
    }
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
