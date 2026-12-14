package com.thapp.gamebooster.infrastructure.system_apis

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.net.AppNetRule
import com.thapp.gamebooster.core.net.VpnBlockScopePolicy
import com.thapp.gamebooster.engines.vpn.relay.PhysicalUnderlayMtu

private const val LBVPN_IPV4_PREFIX_LENGTH = 30
private const val LBVPN_IPV6_PREFIX_LENGTH = 128
private const val LBVPN_MIN_LINK_MTU = 1_280
private const val LBVPN_MAX_LINK_MTU = 9_000

internal fun LoopbackVpnFirewallService.startBlockTunnel(blockedPackages: Set<String>) {
    if (!canStartBlockTunnel()) return

    var established: ParcelFileDescriptor? = null
    try {
        require(blockedPackages.all { AppNetRule.isValidPackage(it) }) {
            getString(R.string.vpn_service_error_invalid_list)
        }
        val routed = resolveRoutedPackages(blockedPackages)
        val builder = createBlockTunnelBuilder()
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
        applyEstablishedBlockTunnel(fd, addedPackages)
    } catch (error: IllegalArgumentException) {
        handleBlockStartError(error.message, established)
    } catch (error: IllegalStateException) {
        handleBlockStartError(error.message, established)
    } catch (error: SecurityException) {
        handleBlockStartError(error.message, established)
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
    val links = runCatching {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return@runCatching null
        val network = cm.activeNetwork ?: return@runCatching null
        val props = cm.getLinkProperties(network) ?: return@runCatching null
        PhysicalUnderlayMtu.read(props)
    }.getOrNull()
    return links?.takeIf { it in LBVPN_MIN_LINK_MTU..LBVPN_MAX_LINK_MTU }
        ?.coerceAtMost(LoopbackVpnFirewallService.TUNNEL_MTU)
        ?: LoopbackVpnFirewallService.TUNNEL_MTU
}

internal fun LoopbackVpnFirewallService.anotherVpnIsActive(): Boolean {
    if (vpnInterface != null || hybridSession != null) return false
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

private fun LoopbackVpnFirewallService.createBlockTunnelBuilder(): VpnService.Builder {
    val builder = createVpnBuilder()
        .setSession(getString(R.string.vpn_title))
        .setMtu(selectTunnelMtu())
        .addAddress(LoopbackVpnFirewallService.V4_ADDRESS, LBVPN_IPV4_PREFIX_LENGTH)
        .addRoute("0.0.0.0", 0)
        .addAddress(LoopbackVpnFirewallService.V6_ADDRESS, LBVPN_IPV6_PREFIX_LENGTH)
        .addRoute("::", 0)
        .setBlocking(true)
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
