package com.thapp.gamebooster.infrastructure.system_apis

data class VpnFirewallStatus(
    val running: Boolean = false,
    val blockedCount: Int = 0,
    val error: String? = null,
    val refusedConnections: Long = 0L,
    val droppedPackets: Long = 0L,
    val inspectedBytes: Long = 0L,
    val ipv4Packets: Long = 0L,
    val ipv6Packets: Long = 0L,
    val vipGraceActive: Boolean = false,
    val activeTcpConnections: Int = 0,
    val activeUdpFlows: Int = 0,
    val dnsCacheHits: Long = 0L,
    val dnsBlockedDomains: Long = 0L,
    val shapedUploadBytes: Long = 0L,
    val shapedDownloadBytes: Long = 0L,
    val limitedUidCount: Int = 0,
    val forwardingSupported: Boolean = false,
    val bandwidthThrottlingSupported: Boolean = false,
    val capturedCount: Int = 0,
)
