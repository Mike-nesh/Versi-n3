package com.thapp.gamebooster.ui.vpn

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.layout.AdaptivePair
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.visual.GbStat
import com.thapp.gamebooster.ui.design.components.GbSwitch
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.TextSecondary
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow

private const val BYTES_PER_KIB = 1_024.0
private const val BYTES_PER_MIB = 1_048_576.0

@Composable
@Suppress("FunctionNaming")
internal fun VpnHybridActivation(
    state: VpnContract.State,
    liveTraffic: StateFlow<VpnContract.LiveTraffic>,
    onIntent: (VpnContract.Intent) -> Unit,
    onRequestHybridStart: () -> Unit,
) {
    val isHybridRunning = state.vpnActive && state.forwardingAvailable
    val prereqMessageRes = hybridPrerequisiteMessage(state)
    GbSectionHeader(
        stringResource(R.string.vpn_hybrid_launch_title),
        stringResource(R.string.vpn_hybrid_launch_ready),
    )
    HybridStatusBadge(isHybridRunning, state.hybridCertified)
    Text(
        stringResource(R.string.vpn_hybrid_launch_local_scope),
        style = MaterialTheme.typography.bodySmall,
        color = TextSecondary,
    )
    VpnPolicyOverview(state)
    if (isHybridRunning) {
        VpnHybridLiveMetrics(liveTraffic)
        GbButton(
            label = stringResource(R.string.vpn_hybrid_stop_action),
            onClick = { onIntent(VpnContract.Intent.ToggleMasterVpn(false)) },
            kind = GbButtonKind.Secondary,
        )
    } else {
        if (prereqMessageRes != null) {
            GbNotice(stringResource(prereqMessageRes), kind = GbNoticeKind.Warning)
        }
        val canLaunch = state.hybridCertified &&
            prereqMessageRes == null &&
            state.thirdPartyVpnWarning == null &&
            !state.savingRules
        GbButton(
            label = stringResource(R.string.vpn_hybrid_launch_action),
            enabled = canLaunch,
            onClick = onRequestHybridStart,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun HybridStatusBadge(isHybridRunning: Boolean, hybridCertified: Boolean) {
    val (res, color) = when {
        isHybridRunning -> R.string.vpn_hybrid_active_badge to BoosterGreen
        hybridCertified -> R.string.vpn_hybrid_certified_badge to BoosterCyan
        else -> R.string.common_unavailable to BoosterAmber
    }
    GbChoiceRow { GbBadge(stringResource(res), color) }
}

@Composable
@Suppress("FunctionNaming")
private fun VpnHybridLiveMetrics(liveTraffic: StateFlow<VpnContract.LiveTraffic>) {
    val traffic by liveTraffic.collectAsStateWithLifecycle()
    AdaptivePair(
        first = {
            GbStat(
                label = stringResource(R.string.p6_vpn_hybrid_flows_short),
                value = stringResource(
                    R.string.vpn_hybrid_stats_flows,
                    traffic.activeTcpConnections,
                    traffic.activeUdpFlows,
                    traffic.limitedUidCount,
                ),
                modifier = Modifier.fillMaxWidth(),
                accent = BoosterGreen,
            )
        },
        second = {
            GbStat(
                label = stringResource(R.string.p6_vpn_hybrid_dns_short),
                value = stringResource(
                    R.string.vpn_hybrid_stats_dns,
                    traffic.dnsCacheHits,
                    traffic.dnsBlockedDomains,
                ),
                modifier = Modifier.fillMaxWidth(),
                accent = BoosterCyan,
            )
        },
    )
    Text(
        stringResource(
            R.string.vpn_hybrid_stats_shaping,
            formatTrafficBytes(traffic.shapedUploadBytes),
            formatTrafficBytes(traffic.shapedDownloadBytes),
        ),
        style = MaterialTheme.typography.bodySmall,
        color = TextSecondary,
    )
}

private fun hybridPrerequisiteMessage(state: VpnContract.State): Int? = when {
    state.vpnActive || state.isGameSessionActive ->
        R.string.vpn_hybrid_prereq_stop_other
    !state.hasAnyHybridRule ->
        R.string.vpn_hybrid_prereq_rules
    else -> null
}

@Composable
@Suppress("FunctionNaming")
internal fun VpnPolicyOverview(state: VpnContract.State) {
    androidx.compose.foundation.layout.Column(
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.vpn_hybrid_policy_header),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            stringResource(
                when {
                    state.vpnActive && state.forwardingAvailable -> R.string.vpn_hybrid_hybrid_active
                    state.hybridCertified -> R.string.vpn_hybrid_policy_explanation_certified
                    else -> R.string.vpn_hybrid_policy_explanation
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
        Text(
            stringResource(
                R.string.vpn_policy_summary_counts,
                state.requestedBlockCount,
                state.requestedThrottleCount,
                state.requestedAllowCount,
            ),
            style = MaterialTheme.typography.labelMedium,
            color = BoosterCyan,
        )
        if (!state.hybridCertified) {
            GbNotice(
                stringResource(R.string.vpn_hybrid_not_certified_notice),
                kind = GbNoticeKind.Warning,
            )
        }
        if (state.requestedThrottleCount > 0 && !state.bandwidthShapingAvailable) {
            GbNotice(
                stringResource(R.string.vpn_hybrid_mode_throttle_pending_notice),
                kind = GbNoticeKind.Warning,
            )
        }
        val mixedLegacy = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            state.requestedBlockCount > 0 &&
            (state.requestedAllowCount > 0 || state.requestedThrottleCount > 0)
        if (mixedLegacy) {
            GbNotice(stringResource(R.string.vpn_legacy_mixed_rules_note), kind = GbNoticeKind.Warning)
        }
    }
}

@Composable
@Suppress("FunctionNaming")
internal fun VpnDnsSettings(
    state: VpnContract.State,
    onIntent: (VpnContract.Intent) -> Unit,
) {
    val localDnsFilteringActive =
        state.vpnActive && state.forwardingAvailable && state.dnsEnabled && !state.dnsDirty
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            GbSectionHeader(stringResource(R.string.vpn_hybrid_dns_header))
            GbBadge(
                stringResource(
                    when {
                        localDnsFilteringActive -> R.string.vpn_hybrid_dns_saved_count_active
                        else -> R.string.vpn_hybrid_dns_saved_count_certified
                    },
                    state.dnsSavedCount,
                ),
                if (localDnsFilteringActive) BoosterGreen else BoosterCyan,
            )
        }
        GbSwitch(
            checked = state.dnsEnabled,
            enabled = !state.savingDns,
            onCheckedChange = { onIntent(VpnContract.Intent.SetDnsEnabled(it)) },
        )
    }
    Text(
        stringResource(
            if (localDnsFilteringActive) R.string.vpn_hybrid_dns_active
            else R.string.vpn_hybrid_dns_explanation_certified,
        ),
        style = MaterialTheme.typography.bodySmall,
        color = TextSecondary,
    )
    Text(
        stringResource(R.string.vpn_hybrid_dns_toggle),
        style = MaterialTheme.typography.labelMedium,
        color = TextSecondary,
    )
    OutlinedTextField(
        modifier = Modifier.fillMaxWidth(),
        value = state.dnsDomainsDraft,
        onValueChange = { onIntent(VpnContract.Intent.UpdateDnsDomainsDraft(it)) },
        enabled = !state.savingDns,
        label = { Text(stringResource(R.string.vpn_hybrid_dns_domains)) },
        maxLines = 6,
        minLines = 3,
    )
    GbButton(
        label = stringResource(
            if (state.savingDns) R.string.vpn_hybrid_saving else R.string.vpn_hybrid_dns_save,
        ),
        enabled = !state.savingDns,
        onClick = { onIntent(VpnContract.Intent.SaveDnsSettings) },
        kind = GbButtonKind.secondaryIf(!state.dnsDirty),
    )
    state.dnsStatusMessage?.let { GbNotice(it) }
}

private fun formatTrafficBytes(bytes: Long): String = when {
    bytes >= BYTES_PER_MIB -> String.format(Locale.US, "%.2f MB", bytes / BYTES_PER_MIB)
    bytes >= BYTES_PER_KIB -> String.format(Locale.US, "%.1f KB", bytes / BYTES_PER_KIB)
    else -> "$bytes B"
}
