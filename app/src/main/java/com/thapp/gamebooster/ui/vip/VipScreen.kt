package com.thapp.gamebooster.ui.vip

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ads.PrivacyConsentStatus
import com.thapp.gamebooster.ads.vip.VipState
import com.thapp.gamebooster.ads.vip.VipStatus
import com.thapp.gamebooster.ui.design.layout.AdaptivePair
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.layout.GbFeed
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.visual.GbStat
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.design.components.GbHero
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.design.layout.ScreenHeading
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.design.layout.fullItem
import com.thapp.gamebooster.ui.theme.AccentVip
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGold
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.BoosterPurple
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.TextSecondary
import com.thapp.gamebooster.ui.vpn.openNetworkSettings

@Composable
@Suppress("FunctionNaming")
fun VipRoute(viewModel: VipViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    VipScreen(state, viewModel::onIntent)
}

@Composable
@Suppress("FunctionNaming")
fun VipScreen(
    state: VipContract.State,
    onIntent: (VipContract.Intent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    GbFeed(modifier = modifier, minCardWidth = 340.dp) {
        fullItem("heading") {
            ScreenHeading(
                stringResource(R.string.ui_action_more_controls_4646cc),
                stringResource(R.string.ui_action_vip_pass_074ece),
                stringResource(R.string.ui_action_access_advanced_settings_supported_by_your_8a4173),
            )
        }
        if (state.isAdLoadingOrShowing) {
            fullItem("vip_loading") { LinearProgressIndicator(Modifier.fillMaxWidth(), color = BoosterGold) }
        }
        state.dnsBlockDetectedHost?.let { dnsHost ->
            fullItem("dns_block_recovery") {
                VipDnsBlockedCard(
                    dnsHost = dnsHost,
                    busy = state.isAdLoadingOrShowing,
                    onPauseAndWatch = { onIntent(VipContract.Intent.WatchRewardedAdPausingPrivateDns) },
                    onOpenNetworkSettings = { openNetworkSettings(context) },
                )
            }
        }
        item(key = "balance") { VipBalanceHero(state, onIntent) }
        item(key = "benefits") { VipBenefitsCard(state.vipState.maxAdsPerDay) }
        fullItem("privacy") { VipPrivacyCard(state, onIntent) }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun VipBalanceHero(
    state: VipContract.State,
    onIntent: (VipContract.Intent) -> Unit,
) {
    val vip = state.vipState
    GbHero(accent = AccentVip) {
        VipHeroHeader(vip)
        Text(
            vip.remainingFormatted,
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
        )
        LinearProgressIndicator(
            progress = { vip.progressFraction },
            modifier = Modifier.fillMaxWidth(),
            color = if (vip.isUnlocked) BoosterGreen else BoosterGold,
        )
        VipQuotaStats(vip)
        Text(
            stringResource(R.string.gb3_vip_max_24h),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            stringResource(R.string.ui_reward_history_explanation),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        VipWatchActionSection(state, onIntent)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun VipHeroHeader(vip: VipState) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlyphIcon(BoosterGlyph.VIP, Modifier.size(36.dp), BoosterGold)
            Text(stringResource(R.string.ui_available_time), style = MaterialTheme.typography.titleMedium)
        }
        val statusLabel = when {
            vip.isUnlocked -> stringResource(R.string.screen_vip_active)
            vip.status == VipStatus.EXPIRED -> stringResource(R.string.gb3_vip_expired_label)
            else -> stringResource(R.string.screen_no_active_time)
        }
        GbBadge(statusLabel, if (vip.isUnlocked) BoosterGreen else BoosterGold)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun VipQuotaStats(vip: VipState) {
    AdaptivePair(
        first = {
            GbStat(
                label = stringResource(R.string.p6_vip_quota_label),
                value = stringResource(
                    R.string.ui_action_today_s_quota_1_s_2_s_2dd7ab,
                    vip.adsWatchedToday,
                    vip.maxAdsPerDay,
                ),
                modifier = Modifier.fillMaxWidth(),
                accent = BoosterGold,
            )
        },
        second = {
            GbStat(
                label = stringResource(R.string.p6_vip_cap_label),
                value = stringResource(R.string.p6_vip_cap_value),
                modifier = Modifier.fillMaxWidth(),
                accent = BoosterCyan,
            )
        },
    )
}

@Composable
@Suppress("FunctionNaming")
private fun VipWatchActionSection(
    state: VipContract.State,
    onIntent: (VipContract.Intent) -> Unit,
) {
    val vip = state.vipState
    when {
        state.isGameSessionActive ->
            GbNotice(stringResource(R.string.ui_action_end_the_game_session_to_watch_an_ad_e9b81a), kind = GbNoticeKind.Warning)
        vip.cooldownRemainingSeconds > 0 ->
            GbNotice(
                stringResource(
                    R.string.ui_action_you_can_watch_another_ad_in_1_s_s_68fb36,
                    vip.cooldownRemainingSeconds,
                ),
            )
        else -> GbButton(
            label = stringResource(
                if (state.isAdLoadingOrShowing) R.string.screen_preparing_ad else R.string.gb3_vip_watch_2h,
            ),
            onClick = { onIntent(VipContract.Intent.WatchRewardedAdForTwoHours) },
            enabled = !state.isAdLoadingOrShowing && state.canShowWatchAdButton,
        )
    }
    if (!state.canShowWatchAdButton && !state.isGameSessionActive && vip.cooldownRemainingSeconds <= 0) {
        GbNotice(vip.statusMessage, accent = BoosterGold)
    }
    state.feedbackMessage?.let { GbNotice(it, kind = if (vip.isUnlocked) GbNoticeKind.Success else GbNoticeKind.Info) }
    GbButton(
        label = stringResource(R.string.ui_action_refresh_balance_2b9851),
        onClick = { onIntent(VipContract.Intent.Refresh) },
        kind = GbButtonKind.Secondary,
        enabled = !state.isAdLoadingOrShowing,
    )
}

@Composable
@Suppress("FunctionNaming")
private fun VipDnsBlockedCard(
    dnsHost: String,
    busy: Boolean,
    onPauseAndWatch: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
) {
    GbPanel(accent = BoosterAmber) {
        GbSectionHeader(
            stringResource(R.string.p6_vip_dns_blocked_title),
            stringResource(R.string.p6_vip_dns_blocked_body, dnsHost),
        )
        GbChoiceRow {
            GbBadge(dnsHost, BoosterAmber)
        }
        AdaptivePair(
            first = {
                GbButton(
                    label = stringResource(R.string.p6_vip_dns_pause_and_watch),
                    onClick = onPauseAndWatch,
                    enabled = !busy,
                )
            },
            second = {
                GbButton(
                    label = stringResource(R.string.p6_dns_open_system_settings),
                    onClick = onOpenNetworkSettings,
                    enabled = !busy,
                    kind = GbButtonKind.Secondary,
                )
            },
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun VipBenefitsCard(maxAdsPerDay: Int) {
    GbPanel {
        GbSectionHeader(stringResource(R.string.ui_more_game_options))
        GbChoiceRow {
            GbBadge(stringResource(R.string.ui_action_shell_root_9de0d4), BoosterPurple)
        }
        Text(stringResource(R.string.ui_device_options_explanation), style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(R.string.ui_vip_not_permission),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        HorizontalDivider(color = CyberCardBorder)
        Text(stringResource(R.string.ui_reward_confirmation), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.gb3_vip_description, maxAdsPerDay),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            stringResource(R.string.ui_reward_pending_explanation),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun VipPrivacyCard(
    state: VipContract.State,
    onIntent: (VipContract.Intent) -> Unit,
) {
    val (consentRes, consentColor) = when (state.consentStatus) {
        PrivacyConsentStatus.OBTAINED,
        PrivacyConsentStatus.NOT_REQUIRED,
        -> R.string.settings_consent_allowed to BoosterGreen
        PrivacyConsentStatus.DECLINED -> R.string.settings_consent_declined to BoosterAmber
        PrivacyConsentStatus.UNKNOWN -> R.string.settings_consent_pending to BoosterCyan
    }
    GbPanel {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.weight(1f)) { GbSectionHeader(stringResource(R.string.ui_ads_privacy)) }
            GbBadge(stringResource(consentRes), consentColor)
        }
        Text(
            stringResource(R.string.ui_reward_ads_opt_in),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
        GbButton(
            label = stringResource(
                if (state.showPrivacyOptionsSheet) R.string.screen_hide_options
                else R.string.screen_manage_preferences,
            ),
            onClick = { onIntent(VipContract.Intent.TogglePrivacyOptions) },
            kind = GbButtonKind.Secondary,
        )
        if (state.showPrivacyOptionsSheet) {
            VipPrivacyExpandedControls(state, onIntent)
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun VipPrivacyExpandedControls(
    state: VipContract.State,
    onIntent: (VipContract.Intent) -> Unit,
) {
    if (state.consentStatus == PrivacyConsentStatus.DECLINED) {
        GbButton(
            label = stringResource(R.string.ui_action_enable_optional_ads_d2d596),
            onClick = { onIntent(VipContract.Intent.EnableRewardedAds) },
            enabled = !state.isAdLoadingOrShowing,
        )
        Text(
            stringResource(R.string.ui_consent_not_automatic),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    AdaptivePair(
        first = {
            GbButton(
                label = stringResource(R.string.ui_action_review_privacy_773346),
                onClick = { onIntent(VipContract.Intent.ReviewPrivacyOptions) },
                enabled = !state.isAdLoadingOrShowing,
            )
        },
        second = {
            GbButton(
                label = stringResource(R.string.ui_action_disable_ads_9acc64),
                onClick = { onIntent(VipContract.Intent.RevokePrivacyConsent) },
                enabled = !state.isAdLoadingOrShowing && state.consentStatus != PrivacyConsentStatus.DECLINED,
                kind = GbButtonKind.Secondary,
            )
        },
    )
}
