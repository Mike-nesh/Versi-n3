package com.thapp.gamebooster.core.net

object VpnHybridPreflight {
    fun mayCreateTun(evidence: VpnTransportReadiness): Boolean =
        evidence.userConsentedToVpn &&
            evidence.vipAuthorized &&
            evidence.protocolCoverageValidated &&
            evidence.instrumentedDeviceValidated

    fun afterInstalledAllowlist(
        evidence: VpnTransportReadiness,
        verifiedScope: Boolean,
        exactAllowedPackages: Boolean,
    ): VpnTransportReadiness = evidence.copy(
        perApplicationPolicyVerified = verifiedScope,
        appliedAllowlistVerified = exactAllowedPackages,

        udpRelayReady = true,
        tcpRelayReady = true,
        replyQueueReady = true,
    )
}
