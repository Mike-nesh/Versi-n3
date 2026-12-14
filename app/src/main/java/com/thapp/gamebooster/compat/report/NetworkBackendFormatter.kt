package com.thapp.gamebooster.compat.report

import android.content.Context
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.NetworkBackendStatus
import com.thapp.gamebooster.domain.models.compat.ProbeState

class NetworkBackendFormatter(private val context: Context) {
    private fun boolean(value: Boolean?): String = context.getString(when (value) {
        true -> R.string.common_yes
        false -> R.string.common_no
        null -> R.string.topology_unknown
    })
    private fun state(value: ProbeState): String = context.getString(when (value) {
        ProbeState.OBSERVED -> R.string.probe_observed
        ProbeState.UNAVAILABLE -> R.string.common_unavailable
        ProbeState.UNVERIFIED -> R.string.topology_unknown
    })

    fun authorization(auth: AuthorizationState): String = context.getString(R.string.probe_authorization,
        orUnknown(context, auth.shellUid), boolean(auth.rootProbePerformed), orUnknown(context, auth.rootUid),
            orUnknown(context, auth
            .suBinaryPath)) + "\n" +
        context.getString(R.string.platform_root, orUnknown(context, auth.rootImplementation), orUnknown(context,
            auth.rootVersionEvidence))

    fun network(network: NetworkBackendStatus): String = buildString {
        appendLine(context.getString(R.string.probe_network_scope))
        appendLine(context.getString(R.string.probe_vpn, boolean(network.vpnVisible), orUnknown(context,
            network.vpnOwnerUid)))
        val always = if (network.alwaysOnVpnKnown) network.alwaysOnVpnPackage ?: context.getString(R.string.probe_none)
            else orUnknown(context, null)
        appendLine(context.getString(R.string.probe_lockdown, always, boolean(network.lockdown)))
        appendLine(context.getString(R.string.probe_dns, boolean(network.privateDnsActive), orUnknown(context, network
            .privateDnsHostname)))
        appendLine(context.getString(R.string.probe_transport, boolean(network.wifi), boolean(network.cellular)))
        appendLine(context.getString(R.string.probe_packages, state(network.allPackagesReadable), orUnknown(context,
            network
            .packageCount), orUnknown(context, network.systemPackageCount)))
        network.commands.forEach { (name, capability) ->
            appendLine(context.getString(R.string.topology_node, name, state(capability.state)))
            capability.advertisedFirewallOptions.forEach { appendLine(it) }
        }
    }.trim()
}
