package com.thapp.gamebooster.infrastructure.compat.detector

import com.thapp.gamebooster.domain.policies.topology.NetworkProbeParser
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.CommandCapability
import com.thapp.gamebooster.domain.models.compat.NetworkBackendStatus
import com.thapp.gamebooster.domain.models.compat.ProbeState
import com.thapp.gamebooster.privileged.command.CapabilityQuery
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.privileged.ipc.PrivilegedServiceClient
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class NetworkBackendProbe @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: PrivilegedServiceClient,
) {
    suspend fun detect(authorization: AuthorizationState): NetworkBackendStatus = withContext(Dispatchers.IO) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val active = runCatching { manager?.activeNetwork }.getOrNull()
        val caps = active?.let { runCatching { manager?.getNetworkCapabilities(it) }.getOrNull() }
        val links = active?.let { runCatching { manager?.getLinkProperties(it) }.getOrNull() }
        @Suppress("DEPRECATION")
        val visible = runCatching { manager?.allNetworks?.map { manager.getNetworkCapabilities(it) } }.getOrNull()
        val vpn = visible?.firstOrNull { it?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }

        val vpnVisible = if (vpn != null) true else null
        val commands = linkedMapOf<String, CommandCapability>()
        var packages: Set<String>? = null
        var systemPackages: Set<String>? = null
        var alwaysOn: Pair<Boolean, String?> = false to null
        var lockdown: Boolean? = null

        val channelReady = authorization.mode == AuthorizationMode.ROOT_DIRECT &&
            authorization.isRootAvailable
        for (query in CapabilityQuery.entries) {
            if (!channelReady) { commands[query.name] = CommandCapability(); continue }
            val result = try {
                client.execute(SystemCommand.InspectCapability(query),
                    authorization.mode == AuthorizationMode.ROOT_DIRECT, 1500L)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) { null }
            val success = result?.isSuccess == true
            val output = result?.stdout.orEmpty()
            commands[query.name] = when (query) {
                CapabilityQuery.NETPOLICY_HELP, CapabilityQuery.CONNECTIVITY_HELP ->
                    NetworkProbeParser.help(success, output)
                CapabilityQuery.IPTABLES_VERSION -> NetworkProbeParser.binary(success, output, "iptables")
                CapabilityQuery.IP6TABLES_VERSION -> NetworkProbeParser.binary(success, output, "ip6tables")
                CapabilityQuery.NFT_VERSION -> NetworkProbeParser.binary(success, output, "nftables")
                else -> CommandCapability(if (success) ProbeState.OBSERVED else ProbeState.UNVERIFIED)
            }
            when (query) {
                CapabilityQuery.PACKAGES -> packages = NetworkProbeParser.packages(success, output)
                CapabilityQuery.SYSTEM_PACKAGES -> systemPackages = NetworkProbeParser.packages(success, output)
                CapabilityQuery.ALWAYS_ON_VPN -> alwaysOn = NetworkProbeParser.alwaysOn(success, output)
                CapabilityQuery.VPN_LOCKDOWN -> lockdown = NetworkProbeParser.lockdown(success, output)
                else -> Unit
            }
        }
        val allReadable = packages?.let { all -> systemPackages?.let { system ->
            context.packageName in all && all.containsAll(system)
        } } == true
        NetworkBackendStatus(
            collectedAtMillis = System.currentTimeMillis(), channel = authorization.mode,
            vpnVisible = vpnVisible, vpnOwnerUid =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) vpn?.ownerUid?.takeIf { it >= 0 } else null,
            alwaysOnVpnPackage = alwaysOn.second, alwaysOnVpnKnown = alwaysOn.first, lockdown = lockdown,
            privateDnsActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) links?.isPrivateDnsActive else null, privateDnsHostname = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) links?.privateDnsServerName else null,
            wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            cellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            commands = commands, allPackagesReadable = if (allReadable) ProbeState.OBSERVED else ProbeState.UNVERIFIED,
            packageCount = packages?.size, systemPackageCount = systemPackages?.size,
        )
    }
}
