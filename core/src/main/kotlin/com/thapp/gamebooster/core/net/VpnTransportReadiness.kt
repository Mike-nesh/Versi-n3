package com.thapp.gamebooster.core.net

data class VpnTransportReadiness(
    val userConsentedToVpn: Boolean = false,
    val vipAuthorized: Boolean = true,
    val perApplicationPolicyVerified: Boolean = false,
    val udpRelayReady: Boolean = false,
    val tcpRelayReady: Boolean = false,
    val replyQueueReady: Boolean = false,
    val appliedAllowlistVerified: Boolean = false,
    val protocolCoverageValidated: Boolean = false,
    val instrumentedDeviceValidated: Boolean = false,
) {
    val canForwardNetworkTraffic: Boolean
        get() = userConsentedToVpn &&
            vipAuthorized &&
            perApplicationPolicyVerified &&
            udpRelayReady &&
            tcpRelayReady &&
            replyQueueReady &&
            appliedAllowlistVerified &&
            protocolCoverageValidated &&
            instrumentedDeviceValidated
}
