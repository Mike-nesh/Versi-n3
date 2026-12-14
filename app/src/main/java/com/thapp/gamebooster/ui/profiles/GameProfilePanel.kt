@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.profiles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.thapp.gamebooster.R
import com.thapp.gamebooster.session.profile.GameProfile
import com.thapp.gamebooster.ui.design.components.GbDialog
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbChip
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterPurple
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.TextSecondary

private const val MAX_HZ_PRESET = 120f

@Composable
@Suppress("FunctionNaming", "LongMethod")
fun GameProfilePanel(
    state: ProfilesContract.State,
    onIntent: (ProfilesContract.Intent) -> Unit,
    actions: ProfilesActions,
    modifier: Modifier = Modifier,
    onPlaySelected: (() -> Unit)? = null,
) {
    val profile = state.selectedProfile
    val capabilities = state.capabilities
    val isDefault = profile.packageName == DEFAULT_PROFILE_PACKAGE_NAME

    if (state.showRecoveryConfirmation) {
        GbDialog(
            title = stringResource(R.string.ui_recover_profiles),
            message = stringResource(R.string.ui_recover_profiles_explanation),
            confirmLabel = stringResource(R.string.ui_backup_and_reset),
            dismissLabel = stringResource(R.string.common_cancel),
            onConfirm = { onIntent(ProfilesContract.Intent.ConfirmStorageRecovery) },
            onDismiss = { onIntent(ProfilesContract.Intent.CancelStorageRecovery) },
        )
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.CardSpacing)) {
        ProfileHeaderCard(
            profile = profile,
            isDefault = isDefault,
            statusMessage = state.statusMessage,
            storageError = state.storageError,
            actions = actions,
            onIntent = onIntent,
            onPlaySelected = onPlaySelected,
        )
        ProfilePresetsCard(onIntent)
        ProfileGraphicsSection(profile, capabilities, actions, onIntent)
        ProfileFocusNetworkCard(profile, capabilities, actions, onIntent)
        SavedProfilesSection(profile, state.savedProfiles, onIntent)
    }
}

@Composable
@Suppress("FunctionNaming", "LongParameterList")
private fun ProfileHeaderCard(
    profile: GameProfile,
    isDefault: Boolean,
    statusMessage: String?,
    storageError: String?,
    actions: ProfilesActions,
    onIntent: (ProfilesContract.Intent) -> Unit,
    onPlaySelected: (() -> Unit)?,
) {
    GbPanel(accent = BoosterCyan) {
        GbBadge(stringResource(R.string.ui_action_01_game_c7324b), BoosterCyan)
        GbSectionHeader(
            stringResource(R.string.ui_action_game_profiles_e022d8),
            stringResource(R.string.ui_action_save_your_preferences_they_apply_when_star_fa5a18),
        )
        Text(
            if (isDefault) stringResource(R.string.profiles_default_title) else profile.displayName,
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            if (isDefault) stringResource(R.string.profiles_default_notice) else profile.packageName,
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            stringResource(R.string.ui_profile_autosave),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        if (!isDefault && onPlaySelected != null) {
            GbButton(stringResource(R.string.ui_action_play_06d92a), onPlaySelected)
        } else {
            GbButton(
                stringResource(if (isDefault) R.string.ui_choose_game else R.string.profiles_change_game),
                actions.onOpenGames,
                kind = GbButtonKind.secondaryIf(!isDefault),
            )
        }
        statusMessage?.let { GbNotice(it) }
        storageError?.let { err ->
            GbNotice(err, kind = GbNoticeKind.Warning)
            GbButton(
                stringResource(R.string.ui_action_recover_profile_file_c3a152),
                { onIntent(ProfilesContract.Intent.RequestStorageRecovery) },
                kind = GbButtonKind.Secondary,
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun ProfilePresetsCard(onIntent: (ProfilesContract.Intent) -> Unit) {
    GbPanel {
        GbBadge(stringResource(R.string.ui_action_02_starting_point_b68488), BoosterPurple)
        GbSectionHeader(
            stringResource(R.string.ui_action_a_starting_point_for_your_profile_b55bf2),
            stringResource(R.string.ui_action_you_can_adjust_each_option_afterward_a0a64d),
        )
        GbButton(
            stringResource(R.string.ui_action_competitive_120_fps_85_dns_e18fe1),
            { onIntent(ProfilesContract.Intent.ApplyCompetitivePreset(MAX_HZ_PRESET)) },
            kind = GbButtonKind.Secondary,
        )
        Text(
            stringResource(R.string.ui_competitive_profile_request),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        GbButton(
            stringResource(R.string.ui_action_battery_saver_60_fps_75_507511),
            { onIntent(ProfilesContract.Intent.ApplyBatterySaverPreset) },
            kind = GbButtonKind.Secondary,
        )
        Text(
            stringResource(R.string.ui_low_load_profile_request),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun ProfileFocusNetworkCard(
    profile: GameProfile,
    capabilities: ProfileCapabilities?,
    actions: ProfilesActions,
    onIntent: (ProfilesContract.Intent) -> Unit,
) {
    GbPanel {
        Text(stringResource(R.string.ui_network_focus), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.ui_profile_private_dns), style = MaterialTheme.typography.titleSmall)
        val dnsAllowed = capabilities?.dns.isSelectable()
        val dnsOptions = listOf(
            stringResource(R.string.screen_no_changes) to null,
            stringResource(R.string.profiles_dns_cloudflare) to "one.one.one.one",
            stringResource(R.string.profiles_dns_google) to "dns.google",
            stringResource(R.string.profiles_dns_quad9) to "dns.quad9.net",
        )
        GbChoiceRow {
            dnsOptions.forEach { (label, value) ->
                GbChip(
                    selected = profile.preferredDns == value,
                    onClick = { onIntent(ProfilesContract.Intent.SetPreferredDns(value)) },
                    label = { Text(label) },
                    enabled = value == null || dnsAllowed,
                )
            }
        }
        SupportNote(capabilities?.dns, actions.onOpenAdb)
        val dndAllowed = capabilities?.dnd.isSelectable()
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(
                    value = profile.doNotDisturbEnabled,
                    enabled = dndAllowed,
                    role = Role.Checkbox,
                    onValueChange = { onIntent(ProfilesContract.Intent.ToggleDnd(it)) },
                )
                .padding(vertical = Dimens.SpacingSmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpacingMedium),
        ) {
            Checkbox(profile.doNotDisturbEnabled, onCheckedChange = null, enabled = dndAllowed)
            Text(stringResource(R.string.ui_dnd_session), Modifier.weight(1f))
        }
        Text(stringResource(R.string.ui_dnd_permission_explanation), color = TextSecondary)
        SupportNote(capabilities?.dnd, actions.onOpenAdb)
        Text(stringResource(R.string.profiles_network_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.profiles_network_hint),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
        GbButton(stringResource(R.string.home_quick_firewall), actions.onOpenVpn, kind = GbButtonKind.Secondary)
        GbButton(
            stringResource(R.string.ui_action_reset_default_profile_262504),
            { onIntent(ProfilesContract.Intent.ResetToDefault) },
            kind = GbButtonKind.Secondary,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun SavedProfilesSection(
    activeProfile: GameProfile,
    savedProfiles: List<GameProfile>,
    onIntent: (ProfilesContract.Intent) -> Unit,
) {
    if (savedProfiles.isEmpty()) return
    GbSectionHeader(
        stringResource(R.string.ui_action_your_profiles_ef700f),
        pluralStringResource(
            R.plurals.ui_action_1_s_saved_a8e3f1,
            savedProfiles.size,
            savedProfiles.size,
        ),
    )
    savedProfiles.forEach { saved ->
        GbPanel {
            Text(saved.displayName, style = MaterialTheme.typography.titleMedium)
            Text(saved.packageName, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
            GbChoiceRow {
                GbBadge(
                    saved.targetFps?.let { stringResource(R.string.screen_fps_value, it) }
                        ?: stringResource(R.string.screen_game_fps),
                )
                saved.preferredRefreshRateHz?.let {
                    GbBadge(stringResource(R.string.ui_action_1_s_hz_648ee5, it.toInt()), BoosterCyan)
                }
                GbBadge(
                    saved.preferredResolution ?: stringResource(R.string.screen_original_resolution),
                    BoosterPurple,
                )
            }
            GbButton(
                stringResource(
                    if (activeProfile.packageName == saved.packageName) R.string.screen_selected
                    else R.string.screen_use_profile,
                ),
                { onIntent(ProfilesContract.Intent.SelectSavedProfile(saved)) },
                kind = GbButtonKind.Secondary,
            )
        }
    }
}
