package com.thapp.gamebooster.ui.vpn

import androidx.compose.ui.platform.LocalContext
import android.text.format.Formatter
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.layout.AdaptivePair
import com.thapp.gamebooster.ui.design.layout.DeviceProfile
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.visual.GbCounter
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.visual.GbStat
import com.thapp.gamebooster.ui.design.components.GbSwitch
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.design.layout.PerformanceTier
import com.thapp.gamebooster.ui.design.visual.ShieldHero
import com.thapp.gamebooster.ui.design.layout.isCompactWidth
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.TextSecondary
import java.text.NumberFormat
import kotlinx.coroutines.flow.StateFlow

private const val LARGE_FONT_THRESHOLD = 1.3f

@Composable
@Suppress("FunctionNaming")
internal fun VpnHeroCard(
    state: VpnContract.State,
    liveTraffic: StateFlow<VpnContract.LiveTraffic>,
    profile: DeviceProfile,
    heroColor: Color,
    onToggleVpn: (Boolean) -> Unit,
) {
    val traffic by liveTraffic.collectAsStateWithLifecycle()
    val shownBlockedCount = if (state.vpnActive) {
        state.liveBlockedCount
    } else {
        state.blockedPackages.size
    }
    val isHybridActive = state.vpnActive && state.forwardingAvailable
    val shownMonitoredCount = if (isHybridActive) {
        state.liveCapturedCount.takeIf { it > 0 } ?: state.configuredCapturedCount
    } else {
        shownBlockedCount
    }

    GbPanel(accent = heroColor) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            ShieldHero(active = state.vpnActive, accent = heroColor)
        }
        GbCounter(
            value = traffic.refusedConnections,
            label = stringResource(R.string.neo_vpn_refused_label),
            color = heroColor,
        )
        VpnHeroStatsRow(
            traffic.droppedPackets,
            profile.tier,
            isHybridActive,
            shownMonitoredCount,
            heroColor,
        )
        VpnInspectedTraffic(traffic)
        VpnHeroToggleRow(
            state,
            isHybridActive,
            shownMonitoredCount,
            shownBlockedCount,
            onToggleVpn,
        )
        if (!state.vpnActive) {
            state.thirdPartyVpnWarning?.let { GbNotice(it, kind = GbNoticeKind.Warning) }
        }
        state.statusMessage?.let {
            GbNotice(it, kind = if (state.vpnActive) GbNoticeKind.Success else GbNoticeKind.Info)
        }
        Text(
            text = stringResource(
                R.string.neo_vpn_device_line,
                profile.brand.label,
                Build.VERSION.RELEASE ?: profile.sdk.toString(),
                profile.sdk,
                profile.ramGbLabel,
                profile.cores,
            ),
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun VpnInspectedTraffic(traffic: VpnContract.LiveTraffic) {
    if (traffic.inspectedBytes > 0L) {
        Text(
            text = stringResource(
                R.string.neo_vpn_inspected_bytes,
                Formatter.formatShortFileSize(LocalContext.current, traffic.inspectedBytes),
            ),
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
        )
    }
    if (traffic.ipv4Packets > 0L || traffic.ipv6Packets > 0L) {
        val numbers = NumberFormat.getIntegerInstance()
        Text(
            text = stringResource(
                R.string.neo_vpn_inspected_packets,
                numbers.format(traffic.ipv4Packets),
                numbers.format(traffic.ipv6Packets),
            ),
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun VpnHeroStatsRow(
    droppedPackets: Long,
    tier: PerformanceTier,
    isHybridActive: Boolean,
    shownMonitoredCount: Int,
    heroColor: Color,
) {
    val tierLabel = stringResource(
        when (tier) {
            PerformanceTier.LITE -> R.string.neo_vpn_tier_lite
            PerformanceTier.BALANCED -> R.string.neo_vpn_tier_balanced
            PerformanceTier.ULTRA -> R.string.neo_vpn_tier_ultra
        },
    )
    val appsLabel = stringResource(
        if (isHybridActive) R.string.neo_vpn_stat_monitored else R.string.neo_vpn_stat_apps,
    )
    val droppedText = NumberFormat.getIntegerInstance().format(droppedPackets)
    val droppedLabel = stringResource(R.string.neo_vpn_stat_dropped)
    val modeLabel = stringResource(R.string.neo_vpn_stat_mode)
    if (isCompactWidth() || LocalDensity.current.fontScale >= LARGE_FONT_THRESHOLD) {
        AdaptivePair(
            first = {
                GbStat(appsLabel, shownMonitoredCount.toString(), Modifier.fillMaxWidth(), heroColor)
            },
            second = { GbStat(droppedLabel, droppedText, Modifier.fillMaxWidth(), heroColor) },
        )
        GbStat(modeLabel, tierLabel, Modifier.fillMaxWidth(), heroColor)
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GbStat(appsLabel, shownMonitoredCount.toString(), Modifier.weight(1f), heroColor)
            GbStat(droppedLabel, droppedText, Modifier.weight(1f), heroColor)
            GbStat(modeLabel, tierLabel, Modifier.weight(1f), heroColor)
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun VpnHeroToggleRow(
    state: VpnContract.State,
    isHybridActive: Boolean,
    shownMonitoredCount: Int,
    shownBlockedCount: Int,
    onToggleVpn: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val badgeRes = when {
                isHybridActive -> R.string.vpn_hybrid_active_badge
                state.vpnActive -> R.string.vpn_active_badge
                else -> R.string.vpn_inactive_badge
            }
            GbBadge(
                label = stringResource(badgeRes),
                color = if (state.vpnActive) BoosterGreen else BoosterAmber,
            )
            val subtitle = if (isHybridActive) {
                stringResource(R.string.vpn_hybrid_active_subtitle, shownMonitoredCount, shownBlockedCount)
            } else {
                stringResource(R.string.vpn_notification_body, shownBlockedCount)
            }
            Text(text = subtitle, style = MaterialTheme.typography.titleMedium)
        }
        GbSwitch(checked = state.vpnActive, onCheckedChange = onToggleVpn)
    }
}
