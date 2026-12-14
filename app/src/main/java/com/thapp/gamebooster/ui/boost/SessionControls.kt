@file:Suppress("MatchingDeclarationName")

package com.thapp.gamebooster.ui.boost

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import com.thapp.gamebooster.ui.design.components.GbChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.compat.report.CompatibilityFormatter
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.layout.AdaptivePair
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbSwitchRow
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.profiles.DEFAULT_PROFILE_PACKAGE_NAME
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.TextSecondary
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal class SessionNavigation(
    val onGames: () -> Unit,
    val onProfiles: () -> Unit,
    val onPermissions: () -> Unit,
    val onVip: () -> Unit = {},
    val onOpenAdbWireless: () -> Unit,
)

@Composable
@Suppress("FunctionNaming")
internal fun SessionControls(
    state: BoostContract.State,
    onIntent: (BoostContract.Intent) -> Unit,
    navigation: SessionNavigation,
) {
    val hasGame = state.packageName != DEFAULT_PROFILE_PACKAGE_NAME
    var showAdvanced by rememberSaveable { mutableStateOf(false) }

    GbPanel(accent = if (hasGame) BoosterGreen else BoosterCyan) {
        LaunchDeckHeader(
            title = if (hasGame) state.gameLabel else stringResource(R.string.deck_title),
            subtitle = stringResource(if (hasGame) R.string.deck_ready else R.string.deck_pick),
        )
        GbButton(
            label = stringResource(if (hasGame) R.string.ui_action_change_game_51381b else R.string.ui_choose_game),
            onClick = navigation.onGames,
            enabled = !state.isWorking,
            kind = GbButtonKind.secondaryIf(hasGame),
        )
        if (hasGame) SessionActiveToggles(state, onIntent)

        HorizontalDivider(color = CyberCardBorder)
        TextButton(onClick = { showAdvanced = !showAdvanced }) {
            val advRes = if (showAdvanced) R.string.gb2_hide_advanced else R.string.gb2_show_advanced
            Text(stringResource(advRes))
        }
        if (showAdvanced) SessionAdvancedPanel(state, onIntent, navigation)

        if (state.isWorking) LinearProgressIndicator(Modifier.fillMaxWidth(), color = BoosterCyan)
        if (state.statusMessage.isNotBlank()) GbNotice(state.statusMessage)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun SessionActiveToggles(
    state: BoostContract.State,
    onIntent: (BoostContract.Intent) -> Unit,
) {
    HorizontalDivider(color = CyberCardBorder)
    GbSwitchRow(
        title = stringResource(R.string.gb3_focus_title),
        subtitle = stringResource(R.string.gb3_focus_subtitle),
        checked = state.focusEnabled,
        onCheckedChange = { onIntent(BoostContract.Intent.SetFocus(it)) },
        enabled = !state.isWorking,
    )
    GbSwitchRow(
        title = stringResource(R.string.gb3_shield_title),
        subtitle = stringResource(R.string.gb3_shield_subtitle),
        checked = state.autoShieldEnabled,
        onCheckedChange = { onIntent(BoostContract.Intent.SetAutoShield(it)) },
        enabled = !state.isWorking,
    )
    Text(
        stringResource(R.string.gb3_session_auto_note),
        style = MaterialTheme.typography.bodySmall,
        color = TextSecondary,
    )
    GbButton(
        label = stringResource(R.string.ui_apply_and_play),
        onClick = { onIntent(BoostContract.Intent.OptimizeGameNow) },
        enabled = !state.isWorking,
    )
}

@Composable
@Suppress("FunctionNaming")
private fun SessionAdvancedPanel(
    state: BoostContract.State,
    onIntent: (BoostContract.Intent) -> Unit,
    navigation: SessionNavigation,
) {
    val formatter = CompatibilityFormatter(LocalContext.current)
    val vipLabel = stringResource(
        if (state.vipUnlocked) R.string.screen_watch_ad_hour
        else R.string.controls_unlock_vip_ad,
    )
    if (state.vipUnlocked) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                stringResource(R.string.settings_vip_remaining),
                color = TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                state.vipRemainingFormatted,
                color = BoosterGreen,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    GbButton(
        label = vipLabel,
        onClick = navigation.onVip,
        enabled = !state.isWorking,
        kind = GbButtonKind.Secondary,
    )
    Text(
        stringResource(R.string.gb2_mode_explanation),
        color = TextSecondary,
        style = MaterialTheme.typography.bodySmall,
    )
    GbChoiceRow {
        val shellMode = if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
            AuthorizationMode.SHELL_LEGACY
        } else {
            AuthorizationMode.SHELL_TLS
        }
        listOf(AuthorizationMode.NORMAL, shellMode, AuthorizationMode.ROOT_DIRECT).forEach { mode ->
            val selected = state.activeAuthorizationMode == mode
            GbChip(
                selected = selected,
                onClick = { onIntent(BoostContract.Intent.SelectAuthorizationMode(mode)) },
                enabled = !state.isWorking,
                modifier = Modifier.heightIn(min = 44.dp),
                label = { Text(formatter.authorizationMode(mode)) },
            )
        }
    }
    GbButton(stringResource(R.string.common_open_adb_assistant), navigation.onOpenAdbWireless, kind = GbButtonKind.Secondary)
    AdaptivePair(
        first = { GbButton(stringResource(R.string.ui_game_profile), navigation.onProfiles, kind = GbButtonKind.Secondary) },
        second = { GbButton(stringResource(R.string.gb2_permissions), navigation.onPermissions, kind = GbButtonKind.Secondary) },
    )
}

@Composable
@Suppress("FunctionNaming")
internal fun RestoreAllDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.phase3_restore_all_button)) },
        text = { Text(stringResource(R.string.workspace_restore_scope)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string
            .phase3_restore_all_button)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
