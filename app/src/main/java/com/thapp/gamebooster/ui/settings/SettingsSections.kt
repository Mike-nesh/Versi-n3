@file:Suppress("MagicNumber", "MatchingDeclarationName")

package com.thapp.gamebooster.ui.settings

import com.thapp.gamebooster.engines.dnd.toStatusSummary
import com.thapp.gamebooster.engines.dnd.DndGamingProfile
import com.thapp.gamebooster.engines.dnd.DndStatusSummary
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.thapp.gamebooster.BuildConfig
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ads.PrivacyConsentStatus
import com.thapp.gamebooster.ads.vip.VipPolicy
import com.thapp.gamebooster.ads.vip.VipStatus
import com.thapp.gamebooster.compat.report.CompatibilityFormatter
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.engines.guard.PostOptimizeGuardState
import com.thapp.gamebooster.privileged.AuthorizationChannelPolicy.PreferredChannel
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbChip
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbSwitchRow
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.design.layout.fullItem
import com.thapp.gamebooster.ui.overlay.OverlayControlCard
import com.thapp.gamebooster.ui.permissions.PermissionId
import com.thapp.gamebooster.ui.permissions.PermissionItem
import com.thapp.gamebooster.ui.permissions.PermissionUiModel
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterBlue
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGold
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.ModeNormalGreen
import com.thapp.gamebooster.ui.theme.ModeRootRed
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary
import java.util.concurrent.TimeUnit

class SettingsActions(
    val onIntent: (SettingsIntent) -> Unit,
    val onOpenAdbWireless: () -> Unit,
    val onOpenSystemSettings: (PermissionId) -> Unit,
)

fun LazyGridScope.settingsSection(
    category: SettingsCategory,
    state: SettingsUiState,
    permissions: List<PermissionUiModel>,
    actions: SettingsActions,
) {
    fullItem(category.name) {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.CardSpacing)) {
            GbSectionHeader(stringResource(category.titleRes))
            when (category) {
                SettingsCategory.LANGUAGE -> LanguageSection(state, actions.onIntent)
                SettingsCategory.APPEARANCE -> AppearanceSection(state, actions.onIntent)
                SettingsCategory.OVERLAY -> OverlayMonitoringSection(state)
                SettingsCategory.BREAK_REMINDERS -> BreakRemindersSection(state, actions.onIntent)
                SettingsCategory.WHITELIST -> WhitelistSection(state, actions.onIntent)
                SettingsCategory.PERMISSIONS -> {
                    DndProfileSection(state, actions)
                    PermissionsSection(state, permissions, actions)
                }
                SettingsCategory.PRIVACY -> PrivacySection(state, actions.onIntent)
                SettingsCategory.ABOUT -> AboutSection(state, actions.onIntent)
            }
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun LanguageSection(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    GbPanel(accent = BoosterCyan) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpacingMedium),
        ) {
            GlyphIcon(BoosterGlyph.GLOBE)
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.settings_language_card_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    AppLanguages.displayName(state.activeLanguageTag),
                    color = BoosterCyan,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        Text(
            stringResource(R.string.settings_language_hint),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
        GbButton(
            stringResource(R.string.settings_language_change),
            { onIntent(SettingsIntent.OpenLanguagePicker) },
            enabled = !state.languageAdLoading,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun AppearanceSection(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    GbPanel(accent = BoosterCyan) {
        Text(stringResource(R.string.settings_appearance_text_size), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.settings_appearance_text_size_hint, state.fontScalePercent),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
        GbChoiceRow {
            AppearancePrefsState.FONT_SCALE_OPTIONS.forEach { percent ->
                GbChip(
                    selected = state.fontScalePercent == percent,
                    onClick = { onIntent(SettingsIntent.SelectFontScale(percent)) },
                    label = { Text(stringResource(R.string.settings_appearance_font_option, percent)) },
                )
            }
        }
    }
    GbPanel {
        GbSwitchRow(
            title = stringResource(R.string.settings_appearance_reduce_animations),
            subtitle = stringResource(R.string.settings_appearance_reduce_animations_hint),
            checked = state.reduceAnimations,
            onCheckedChange = { onIntent(SettingsIntent.ToggleReduceAnimations(it)) },
            titleStyle = MaterialTheme.typography.titleMedium,
            subtitleStyle = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun OverlayMonitoringSection(state: SettingsUiState) {
    OverlayControlCard()
    GbPanel {
        Text(stringResource(R.string.settings_thermal_title), style = MaterialTheme.typography.titleMedium)
        val thermal = state.thermal
        val temperature = thermal?.batteryTemperatureC
        InfoRow(
            stringResource(R.string.settings_thermal_battery),
            temperature?.let { stringResource(R.string.settings_thermal_celsius, it) }
                ?: stringResource(R.string.settings_unavailable),
        )
        InfoRow(
            stringResource(R.string.settings_thermal_status),
            thermal?.thermalStatus?.let { stringResource(it.labelRes) }
                ?: stringResource(R.string.settings_unavailable),
        )
        val recording = state.recording
        if (recording != null) {
            Text(
                stringResource(
                    if (recording.activeAudioRecordingDetected) R.string.settings_recording_active
                    else R.string.settings_recording_idle,
                ),
                color = TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun BreakRemindersSection(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    BreakReminderSettingsCard(
        intervalInput = state.breakReminderIntervalInput,
        configuredMinutes = state.breakReminderConfiguredMinutes,
        notificationsEnabled = state.notificationsEnabled,
        saving = state.breakReminderSaving,
        deliveryStatus = state.breakReminderDeliveryStatus,
        validInput = state.isBreakReminderInputValid,
        onInputChange = { onIntent(SettingsIntent.UpdateBreakReminderInterval(it)) },
        onApply = { onIntent(SettingsIntent.ApplyBreakReminder) },
        onDisable = { onIntent(SettingsIntent.DisableBreakReminder) },
        onOpenNotifications = { onIntent(SettingsIntent.OpenNotificationSettings) },
    )
}

@Composable
@Suppress("FunctionNaming")
private fun DndProfileSection(state: SettingsUiState, actions: SettingsActions) {
    val context = LocalContext.current
    val status: DndStatusSummary? = state.dndState?.toStatusSummary(context)
    GbPanel(accent = BoosterCyan) {
        Text(stringResource(R.string.settings_dnd_profile_title), style = MaterialTheme.typography.titleMedium)
        DndGamingProfile.entries.forEach { profile ->
            GbChip(
                selected = state.dndProfile == profile,
                onClick = { actions.onIntent(SettingsIntent.SelectDndProfile(profile)) },
                label = { Text(stringResource(profile.titleRes)) },
            )
            Text(
                stringResource(profile.subtitleRes),
                color = TextSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (status != null) {
            Text(status.userHint, style = MaterialTheme.typography.bodyMedium)
            if (!status.isPermissionGranted) {
                GbChip(
                    selected = false,
                    onClick = { actions.onOpenSystemSettings(PermissionId.DO_NOT_DISTURB) },
                    label = { Text(stringResource(R.string.settings_dnd_grant_access)) },
                )
            }
        }
    }
}

@Composable
@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
private fun PermissionsSection(
    state: SettingsUiState,
    permissions: List<PermissionUiModel>,
    actions: SettingsActions,
) {
    val adbChannel = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) PreferredChannel.SHELL_LEGACY
    else PreferredChannel.SHELL_TLS
    val (modeLabel, modeColor) = when (state.authMode) {
        AuthorizationMode.ROOT_DIRECT -> stringResource(R.string.diagnostic_root) to ModeRootRed
        AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS ->
            stringResource(R.string.shell_mode_adb) to BoosterBlue
        AuthorizationMode.NORMAL, AuthorizationMode.UNAVAILABLE ->
            stringResource(R.string.diagnostic_normal) to ModeNormalGreen
    }
    GbPanel {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpacingSmall),
        ) {
            Text(
                stringResource(R.string.settings_exec_active_mode),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            GbBadge(modeLabel, modeColor)
        }
        GbChoiceRow {
            GbBadge(
                stringResource(
                    if (state.rootAvailable) R.string.settings_root_available else R.string.settings_root_unavailable,
                ),
                if (state.rootAvailable) BoosterGreen else BoosterAmber,
            )
            GbBadge(
                stringResource(
                    if (state.adbAvailable) R.string.settings_adb_ready else R.string.settings_adb_not_ready,
                ),
                if (state.adbAvailable) BoosterGreen else BoosterAmber,
            )
        }
        Text(stringResource(R.string.settings_exec_channel), style = MaterialTheme.typography.titleSmall)
        GbChoiceRow {
            listOf(
                PreferredChannel.AUTO to R.string.settings_channel_auto,
                PreferredChannel.NORMAL to R.string.diagnostic_normal,
                adbChannel to R.string.shell_mode_adb,
                PreferredChannel.ROOT to R.string.diagnostic_root,
            ).forEach { (channel, label) ->
                GbChip(
                    selected = state.preferredChannel == channel,
                    onClick = { actions.onIntent(SettingsIntent.SelectChannel(channel)) },
                    label = { Text(stringResource(label)) },
                    enabled = !state.channelBusy,
                    modifier = Modifier.heightIn(min = Dimens.TouchTargetMin),
                )
            }
        }
        if (state.channelBusy) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpacingSmall),
            ) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.settings_channel_checking), color = TextSecondary)
            }
        }
        Text(
            stringResource(R.string.settings_channel_root_hint),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        GbButton(stringResource(R.string.common_open_adb_assistant), actions.onOpenAdbWireless, kind = GbButtonKind.Secondary)
    }
    permissions.forEach { PermissionItem(it, actions.onOpenSystemSettings) }
    GbPanel(accent = BoosterAmber) {
        Text(stringResource(R.string.settings_guard_title), style = MaterialTheme.typography.titleMedium)
        Text(
            when (val guard = state.postOptimizeGuard) {
                PostOptimizeGuardState.Idle -> stringResource(R.string.settings_guard_idle)
                is PostOptimizeGuardState.Active -> stringResource(R.string.settings_guard_active, guard.actionLabel)
                is PostOptimizeGuardState.RollbackExecuted -> stringResource(R.string.settings_guard_rolled_back)
                is PostOptimizeGuardState.Confirmed -> stringResource(R.string.settings_guard_confirmed)
            },
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (state.pendingGuardCount > 0) {
            InfoRow(stringResource(R.string.settings_guard_pending), state.pendingGuardCount.toString())
        }
    }
    GbPanel(accent = BoosterAmber) {
        Text(stringResource(R.string.settings_rollback_title), style = MaterialTheme.typography.titleMedium)
        val pending = state.hasPendingRecovery
        GbBadge(
            stringResource(if (pending) R.string.settings_rollback_pending else R.string.settings_rollback_clean),
            if (pending) BoosterAmber else BoosterGreen,
        )
        Text(
            stringResource(R.string.settings_rollback_hint),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (state.rollbackRunning) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpacingSmall),
            ) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.settings_rollback_running), color = TextSecondary)
            }
        }
        GbButton(
            stringResource(R.string.settings_rollback_action),
            { actions.onIntent(SettingsIntent.AskRollback) },
            enabled = !state.rollbackRunning,
        )
    }
}

@Composable
@Suppress("FunctionNaming", "LongMethod")
private fun PrivacySection(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val uriHandler = LocalUriHandler.current
    val policyUrl = stringResource(R.string.settings_privacy_policy_url)
    GbPanel {
        GbBadge(
            stringResource(
                when {
                    state.canRequestAds -> R.string.settings_consent_allowed
                    state.consentStatus == PrivacyConsentStatus.DECLINED -> R.string.settings_consent_declined
                    else -> R.string.settings_consent_pending
                },
            ),
            if (state.canRequestAds) BoosterGreen else BoosterAmber,
        )
        Text(
            stringResource(R.string.ui_consent_form_explanation),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
        GbButton(
            stringResource(R.string.settings_consent_manage),
            { onIntent(SettingsIntent.ManagePrivacy) },
            enabled = !state.privacyBusy,
        )
        if (state.canRequestAds) {
            GbButton(
                stringResource(R.string.settings_consent_withdraw),
                { onIntent(SettingsIntent.RevokeConsent) },
                enabled = !state.privacyBusy,
                kind = GbButtonKind.Secondary,
            )
        } else if (state.consentStatus == PrivacyConsentStatus.DECLINED) {
            GbButton(
                stringResource(R.string.settings_consent_allow),
                { onIntent(SettingsIntent.AllowAds) },
                enabled = !state.privacyBusy,
                kind = GbButtonKind.Secondary,
            )
        }
    }
    GbPanel {
        val currentVersion = state.legalState.currentVersion
        GbBadge(
            stringResource(
                if (state.legalState.isCurrentVersionAccepted) R.string.legal_status_accepted_for
                else R.string.legal_status_pending_for,
                currentVersion.versionName,
                currentVersion.versionCode,
            ),
            if (state.legalState.isCurrentVersionAccepted) BoosterGreen else BoosterAmber,
        )
        GbButton(
            stringResource(R.string.legal_open_privacy_terms),
            { onIntent(SettingsIntent.OpenLegalDialog) },
            kind = GbButtonKind.secondaryIf(state.legalState.isCurrentVersionAccepted),
        )
        if (policyUrl.isNotBlank()) {
            GbButton(
                stringResource(R.string.settings_privacy_policy),
                { runCatching { uriHandler.openUri(policyUrl) } },
                kind = GbButtonKind.Secondary,
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming", "LongMethod")
private fun AboutSection(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val vip = state.vip
    val (vipLabel, vipColor) = when (vip.status) {
        VipStatus.ACTIVE -> R.string.settings_vip_active to BoosterGold
        VipStatus.EXPIRED -> R.string.settings_vip_expired to BoosterAmber
        VipStatus.INACTIVE -> R.string.settings_vip_inactive to BoosterAmber
    }
    GbPanel(accent = BoosterGold) {
        InfoRow(
            stringResource(R.string.settings_version),
            stringResource(R.string.settings_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
        )
        state.installer?.let { installer ->
            GbBadge(
                stringResource(
                    if (installer.isTrustedForCurrentBuild) R.string.settings_integrity_ok
                    else R.string.settings_integrity_unverified,
                ),
                if (installer.isTrustedForCurrentBuild) BoosterGreen else BoosterAmber,
            )
            Text(installer.details, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        }
        GbBadge(stringResource(vipLabel), vipColor)
        if (vip.isUnlocked) {
            InfoRow(stringResource(R.string.settings_vip_remaining), vip.remainingFormatted)
        }
        InfoRow(
            stringResource(R.string.settings_vip_ads_today),
            stringResource(R.string.settings_vip_ads_today_value, vip.adsWatchedToday, vip.maxAdsPerDay),
        )
        Text(
            stringResource(
                R.string.settings_vip_policy,
                TimeUnit.MILLISECONDS.toHours(VipPolicy.REWARD_INCREMENT_MILLIS).toInt(),
                TimeUnit.MILLISECONDS.toHours(VipPolicy.MAX_STACKED_MILLIS).toInt(),
            ),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            stringResource(R.string.settings_vip_language_note),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    val context = LocalContext.current
    val formatter = remember(context) { CompatibilityFormatter(context) }
    GbPanel {
        val report = state.report
        when {
            report != null -> {
                val profile = report.deviceProfile
                InfoRow(stringResource(R.string.settings_diag_device), formatter.deviceName(profile))
                InfoRow(stringResource(R.string.settings_diag_android), formatter.androidVersion(profile))
                InfoRow(stringResource(R.string.settings_diag_rom), formatter.romName(profile))
                InfoRow(stringResource(R.string.settings_diag_soc), formatter.socName(profile))
                InfoRow(stringResource(R.string.settings_diag_ram), formatter.totalMemory(profile))
                InfoRow(
                    stringResource(R.string.settings_diag_mode),
                    formatter.authorizationMode(report.authorizationState.mode),
                )
                InfoRow(stringResource(R.string.settings_diag_adapter), report.oemCompatibility.displayName)
                InfoRow(
                    stringResource(R.string.settings_diag_features),
                    stringResource(
                        R.string.settings_diag_features_value,
                        report.supportedFeatureCount,
                        report.totalFeatureCount,
                    ),
                )
            }
            state.reportLoading -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpacingMedium),
            ) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.settings_diag_loading), color = TextSecondary)
            }
            state.reportFailed -> GbNotice(stringResource(R.string.settings_diag_failed), kind = GbNoticeKind.Warning)
        }
        GbButton(
            stringResource(R.string.settings_diag_export),
            { onIntent(SettingsIntent.ExportReport) },
            enabled = state.report != null,
        )
        GbButton(
            stringResource(R.string.settings_diag_refresh),
            { onIntent(SettingsIntent.ReloadReport) },
            enabled = !state.reportLoading,
            kind = GbButtonKind.Secondary,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun InfoRow(label: String, value: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, color = TextSecondary, style = MaterialTheme.typography.labelMedium)
        Text(value, color = TextPrimaryDark, style = MaterialTheme.typography.bodyLarge)
    }
}
