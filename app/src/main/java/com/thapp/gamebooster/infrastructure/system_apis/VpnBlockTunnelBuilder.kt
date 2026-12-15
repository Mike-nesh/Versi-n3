package com.thapp.gamebooster.infrastructure.system_apis

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.net.AppNetRule
import com.thapp.gamebooster.core.net.VpnBlockScopePolicy
import com.thapp.gamebooster.engines.vpn.relay.NativeVpnCore
import com.thapp.gamebooster.engines.vpn.relay.NativeVpnHostBridge
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val LBVPN_IPV4_PREFIX_LENGTH = 30
private const val LBVPN_IPV6_PREFIX_LENGTH = 128
private const val LBVPN_MIN_LINK_MTU = 1_280
private const val LBVPN_MAX_LINK_MTU = 9_000
private const val LBVPN_METRICS_POLL_MS = 500L

internal fun LoopbackVpnFirewallService.startBlockTunnel(blockedPackages: Set<String>) {
    if (!canStartBlockTunnel()) return

    var established: ParcelFileDescriptor? = null
    try {
        require(blockedPackages.all { AppNetRule.isValidPackage(it) }) {
            getString(R.string.vpn_service_error_invalid_list)
        }
        val routed = resolveRoutedPackages(blockedPackages)
        val mtu = selectTunnelMtu()
        val builder = createNonBlockingTunnelBuilder(mtu)
        val addedPackages = addAllowedPackages(builder, routed)
        if (addedPackages.isEmpty()) {
            cleanupAndStop()
            return
        }
        val fd = builder.establish() ?: run {
            updateVpnStatus { it.copy(error = getString(R.string.vpn_error_establish_failed)) }
            if (vpnInterface == null) cleanupAndStop()
            return
        }
        established = fd
        startNativeBlockEngine(fd, mtu, addedPackages)
    } catch (error: IllegalArgumentException) {
        handleBlockStartError(error.message, established)
    } catch (error: IllegalStateException) {
        handleBlockStartError(error.message, established)
    } catch (error: SecurityException) {
        handleBlockStartError(error.message, established)
    }
}

private fun LoopbackVpnFirewallService.startNativeBlockEngine(
    fd: ParcelFileDescriptor,
    mtu: Int,
    addedPackages: Set<String>,
) {
    closeInterface()
    vpnInterface = fd
    activeBlockedPackages = addedPackages
    activeCapturedPackages = addedPackages
    val myGeneration = ++generation
    val handle = NativeVpnCore.startEngine(
        sourceFd = fd.fd,
        mode = NativeVpnCore.MODE_BLOCK_ONLY,
        mtu = mtu,
        ipv4Address = LoopbackVpnFirewallService.V4_ADDRESS,
        ipv6Address = LoopbackVpnFirewallService.V6_ADDRESS,
        hostBridge = object : NativeVpnHostBridge {
            override fun onNativeProtectSocket(fd: Int): Boolean = false

            override fun onNativeResolveOwnerUid(
                protocol: Int,
                srcIp: ByteArray,
                srcPort: Int,
                dstIp: ByteArray,
                dstPort: Int,
            ): Int = Process.INVALID_UID

            override fun onNativeEngineFailure(errorCode: Int) {
                lifetime.launch {
                    if (myGeneration == generation && nativeEngineHandle != 0L) {
                        updateVpnStatus {
                            it.copy(error = getString(R.string.vpn_service_error_tun_reader_stopped))
                        }
                        cleanupAndStop()
                    }
                }
            }
        },
    )
    if (handle == 0L) {
        updateVpnStatus { it.copy(error = getString(R.string.vpn_service_error_tun_reader_stopped)) }
        cleanupAndStop()
        return
    }
    nativeEngineHandle = handle
    val added = addedPackages.size
    updateVpnStatus {
        it.copy(
            running = true,
            blockedCount = added,
            capturedCount = added,
            refusedConnections = 0L,
            droppedPackets = 0L,
            inspectedBytes = 0L,
            ipv4Packets = 0L,
            ipv6Packets = 0L,
            error = null,
            vipGraceActive = false,
        )
    }
    notifyVpnStatus(added)
    beginProtectedGameWatcher()
    metricsJob = lifetime.launch {
        while (isActive && myGeneration == generation && nativeEngineHandle == handle) {
            delay(LBVPN_METRICS_POLL_MS)
            val snapshot = NativeVpnCore.readEngineMetrics(handle) ?: break
            publishEngineMetrics(myGeneration, snapshot)
            if (!NativeVpnCore.isEngineRunning(handle)) {
                updateVpnStatus {
                    it.copy(error = getString(R.string.vpn_service_error_tun_reader_stopped))
                }
                cleanupAndStop()
                break
            }
        }
    }
}

private fun LoopbackVpnFirewallService.handleBlockStartError(
    message: String?,
    established: ParcelFileDescriptor?,
) {
    updateVpnStatus { it.copy(error = message ?: getString(R.string.vpn_error_generic)) }
    if (established != null) {
        runCatching { established.close() }
        cleanupAndStop()
    } else if (vpnInterface == null) {
        cleanupAndStop()
    }
}

internal fun LoopbackVpnFirewallService.canStartBlockTunnel(): Boolean {
    if (VpnService.prepare(this) != null) {
        updateVpnStatus { it.copy(error = getString(R.string.vpn_error_permission_required)) }
        cleanupAndStop()
        return false
    }
    if (vpnInterface == null && anotherVpnIsActive()) {
        updateVpnStatus { it.copy(error = getString(R.string.vpn_error_other_vpn)) }
        cleanupAndStop()
        return false
    }
    return true
}

internal fun LoopbackVpnFirewallService.selectTunnelMtu(): Int {
    val observedMtu = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@runCatching null
        val cm = getSystemService(ConnectivityManager::class.java) ?: return@runCatching null
        val network = cm.activeNetwork ?: return@runCatching null
        val props = cm.getLinkProperties(network) ?: return@runCatching null
        props.mtu.takeIf { it > 0 }
    }.getOrNull()
    return observedMtu?.takeIf { it in LBVPN_MIN_LINK_MTU..LBVPN_MAX_LINK_MTU }
        ?.coerceAtMost(LoopbackVpnFirewallService.TUNNEL_MTU)
        ?: LoopbackVpnFirewallService.TUNNEL_MTU
}

internal fun LoopbackVpnFirewallService.anotherVpnIsActive(): Boolean {
    if (vpnInterface != null || hybridModeActive) return false
    val cm = getSystemService(ConnectivityManager::class.java) ?: return false
    val activeCaps = cm.activeNetwork?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
    val hasActiveVpn = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    @Suppress("DEPRECATION")
    val anyNetworkVpn = cm.allNetworks.any { network ->
        runCatching {
            cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }.getOrDefault(false)
    }
    return hasActiveVpn || anyNetworkVpn
}

internal fun LoopbackVpnFirewallService.createHybridBypassTunnelBuilder(
    bypassPackages: Set<String>,
    mtu: Int = selectTunnelMtu(),
): VpnService.Builder {
    val builder = createNonBlockingTunnelBuilder(mtu)
    // Always exclude our own process so protected underlay traffic never loops.
    runCatching { builder.addDisallowedApplication(packageName) }
    for (pkg in bypassPackages) {
        if (AppNetRule.isValidPackage(pkg) && pkg != packageName) {
            runCatching { builder.addDisallowedApplication(pkg) }
        }
    }
    return builder
}

private fun LoopbackVpnFirewallService.isEligibleBlockedPackage(target: String): Boolean {
    if (!AppNetRule.isValidPackage(target) || target == packageName) return false
    val pm = packageManager
    val info = try {
        @Suppress("DEPRECATION")
        pm.getApplicationInfo(target, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } ?: return false
    val owners = runCatching { pm.getPackagesForUid(info.uid)?.toSet() }.getOrNull()
    return VpnBlockScopePolicy.isEligible(
        packageName = target,
        uid = info.uid,
        systemOrUpdatedSystem = info.flags and
            (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
        internetGranted = pm.checkPermission(Manifest.permission.INTERNET, target) ==
            PackageManager.PERMISSION_GRANTED,
        packagesForUid = owners,
    )
}

private fun LoopbackVpnFirewallService.addAllowedPackages(
    builder: VpnService.Builder,
    routed: List<String>,
): Set<String> {
    val addedPackages = linkedSetOf<String>()
    for (pkg in routed) {
        if (runCatching { builder.addAllowedApplication(pkg) }.isSuccess) {
            addedPackages.add(pkg)
        }
    }
    return addedPackages
}

private fun LoopbackVpnFirewallService.createNonBlockingTunnelBuilder(mtu: Int): VpnService.Builder {
    val builder = createVpnBuilder()
        .setSession(getString(R.string.vpn_title))
        .setMtu(mtu)
        .addAddress(LoopbackVpnFirewallService.V4_ADDRESS, LBVPN_IPV4_PREFIX_LENGTH)
        .addRoute("0.0.0.0", 0)
        .addAddress(LoopbackVpnFirewallService.V6_ADDRESS, LBVPN_IPV6_PREFIX_LENGTH)
        .addRoute("::", 0)
        .setBlocking(false)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
    return builder
}

private fun LoopbackVpnFirewallService.resolveRoutedPackages(blockedPackages: Set<String>): List<String> {
    if (blockedPackages.isEmpty()) return emptyList()
    val pm = packageManager
    val installedRequested = blockedPackages.filter { pkg ->
        try {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(pkg, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }
    val routed = installedRequested.asSequence()
        .filter { AppNetRule.isValidPackage(it) && it != packageName }
        .distinct()
        .toList()
    require(routed.size == installedRequested.size && routed.all(::isEligibleBlockedPackage)) {
        getString(R.string.vpn_service_error_ineligible_block)
    }
    return routed
}
