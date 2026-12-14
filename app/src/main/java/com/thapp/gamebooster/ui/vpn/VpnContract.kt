package com.thapp.gamebooster.ui.vpn

import com.thapp.gamebooster.core.mvi.UiEffect
import com.thapp.gamebooster.core.mvi.UiIntent
import com.thapp.gamebooster.core.mvi.UiState
import com.thapp.gamebooster.core.net.AppNetPolicy
import com.thapp.gamebooster.core.net.ThrottlePreset

enum class VpnAppTab { USER, SYSTEM }

data class VpnAppItem(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val blockEligible: Boolean = false,
    val sharedUidPackageCount: Int = 1,
    val policy: AppNetPolicy = AppNetPolicy.BYPASS,
    val preset: ThrottlePreset = ThrottlePreset.KB64,
    val customBytesPerSecond: Int? = null,
) {
    val isBlocked: Boolean get() = policy == AppNetPolicy.BLOCK
}

object VpnContract {
    data class LiveTraffic(
        val activeTcpConnections: Int = 0,
        val activeUdpFlows: Int = 0,
        val dnsCacheHits: Long = 0L,
        val dnsBlockedDomains: Long = 0L,
        val shapedUploadBytes: Long = 0L,
        val shapedDownloadBytes: Long = 0L,
        val limitedUidCount: Int = 0,
        val refusedConnections: Long = 0L,
        val droppedPackets: Long = 0L,
        val inspectedBytes: Long = 0L,
        val ipv4Packets: Long = 0L,
        val ipv6Packets: Long = 0L,
    )

    data class State(
        val isLoading: Boolean = true,
        val savingRules: Boolean = false,
        val savingDns: Boolean = false,
        val vpnActive: Boolean = false,
        val liveBlockedCount: Int = 0,
        val liveCapturedCount: Int = 0,
        val forwardingAvailable: Boolean = false,
        val bandwidthShapingAvailable: Boolean = false,
        val hybridCertified: Boolean = false,
        val isGameSessionActive: Boolean = false,
        val selectedTab: VpnAppTab = VpnAppTab.USER,
        val searchQuery: String = "",
        val allApps: List<VpnAppItem> = emptyList(),
        val blockedPackages: Set<String> = emptySet(),
        val customRateDrafts: Map<String, String> = emptyMap(),
        val dnsEnabled: Boolean = false,
        val dnsDomainsDraft: String = "",
        val dnsSavedCount: Int = 0,
        val dnsDirty: Boolean = false,
        val statusMessage: String? = null,
        val thirdPartyVpnWarning: String? = null,
        val dnsStatusMessage: String? = null,
        val activeTcpConnections: Int = 0,
        val activeUdpFlows: Int = 0,
        val dnsCacheHits: Long = 0L,
        val dnsBlockedDomains: Long = 0L,
        val shapedUploadBytes: Long = 0L,
        val shapedDownloadBytes: Long = 0L,
        val limitedUidCount: Int = 0,
        val refusedConnections: Long = 0L,
        val droppedPackets: Long = 0L,
    ) : UiState {
        val displayedApps: List<VpnAppItem>
            get() {
                val query = searchQuery.trim().lowercase()
                return allApps.filter { app ->
                    val tabMatches = (selectedTab == VpnAppTab.SYSTEM) == app.isSystem
                    val queryMatches = query.isEmpty() ||
                        app.label.lowercase().contains(query) ||
                        app.packageName.lowercase().contains(query)
                    tabMatches && queryMatches
                }
            }

        val requestedAllowCount: Int
            get() = allApps.count { it.policy == AppNetPolicy.ALLOW }
        val requestedThrottleCount: Int
            get() = allApps.count { it.policy == AppNetPolicy.THROTTLE }
        val requestedBlockCount: Int
            get() = allApps.count { it.policy == AppNetPolicy.BLOCK }
        val configuredCapturedCount: Int
            get() = allApps.count { it.policy != AppNetPolicy.BYPASS }
        val hasAnyHybridRule: Boolean
            get() = configuredCapturedCount > 0
        val requiresHybridTransport: Boolean
            get() = requestedAllowCount > 0 || requestedThrottleCount > 0
    }

    sealed interface Intent : UiIntent {
        data object RefreshApps : Intent
        data object RefreshClashStatus : Intent
        data class SelectTab(val tab: VpnAppTab) : Intent
        data class UpdateSearch(val query: String) : Intent

        data class ToggleAppBlock(val packageName: String, val blocked: Boolean) : Intent
        data class SetAppPolicy(val packageName: String, val policy: AppNetPolicy) : Intent
        data class SetThrottlePreset(val packageName: String, val preset: ThrottlePreset) : Intent
        data class UpdateCustomRateDraft(val packageName: String, val draft: String) : Intent
        data class SaveCustomRate(val packageName: String) : Intent

        data class ToggleMasterVpn(val enable: Boolean) : Intent
        data object StartHybridVpn : Intent
        data object OnVpnPermissionGranted : Intent
        data object OnVpnPermissionDenied : Intent
        data object BlockAllDisplayed : Intent
        data object AllowAllDisplayed : Intent
        data object ClearAllBlocks : Intent

        data class SetDnsEnabled(val enabled: Boolean) : Intent
        data class UpdateDnsDomainsDraft(val draft: String) : Intent
        data object SaveDnsSettings : Intent
    }

    sealed interface Effect : UiEffect {
        data object RequestVpnPermission : Effect
    }
}
