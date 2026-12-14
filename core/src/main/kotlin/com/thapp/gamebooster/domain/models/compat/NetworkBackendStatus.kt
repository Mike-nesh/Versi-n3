package com.thapp.gamebooster.domain.models.compat

data class NetworkBackendStatus(
    val collectedAtMillis: Long,
    val channel: AuthorizationMode,
    val vpnVisible: Boolean?,
    val vpnOwnerUid: Int?,
    val alwaysOnVpnPackage: String?,
    val alwaysOnVpnKnown: Boolean,
    val lockdown: Boolean?,
    val privateDnsActive: Boolean?,
    val privateDnsHostname: String?,
    val wifi: Boolean?,
    val cellular: Boolean?,
    val commands: Map<String, CommandCapability>,
    val allPackagesReadable: ProbeState,
    val packageCount: Int?,
    val systemPackageCount: Int?,
)
