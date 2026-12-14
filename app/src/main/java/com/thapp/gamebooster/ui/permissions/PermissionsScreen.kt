package com.thapp.gamebooster.ui.permissions

import com.thapp.gamebooster.ui.navigation.Destination
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.layout.GbFeed
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.layout.ScreenHeading
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.design.layout.fullItem
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterBlue
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.ModeNormalGreen
import com.thapp.gamebooster.ui.theme.ModeRootRed
import com.thapp.gamebooster.ui.theme.TextSecondary

@Composable
@Suppress("FunctionNaming")
fun PermissionsRoute(
    onNavigate: (Destination) -> Unit,
    onOpenSystemSettings: (PermissionId) -> Unit,
    viewModel: PermissionsViewModel = hiltViewModel(),
) {
    val onOpenAdbWireless: () -> Unit = { onNavigate(Destination.ADB) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.onIntent(PermissionsIntent.Refresh)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(viewModel) {
        viewModel.uiEffect.collect { effect ->
            when (effect) {
                is PermissionsEffect.LaunchSystemSettings -> onOpenSystemSettings(effect.permissionId)
            }
        }
    }

    PermissionsScreen(
        uiState = uiState,
        onOpenSystemSettings = { viewModel.onIntent(PermissionsIntent.OpenSystemSettings(it)) },
        onOpenAdbWireless = onOpenAdbWireless,
    )
}

@Composable
@Suppress("FunctionNaming")
fun PermissionsScreen(
    uiState: PermissionsUiState,
    onOpenSystemSettings: (PermissionId) -> Unit,
    onOpenAdbWireless: () -> Unit = {},
) {
    GbFeed {
        fullItem("heading") {
            ScreenHeading(
                stringResource(R.string.ui_action_you_are_in_control_3021ec),
                stringResource(R.string.ui_action_permissions_73214b),
                stringResource(R.string.ui_action_enable_the_access_required_by_the_features_8e7602),
            )
        }
        fullItem("summary") { PermissionsSummary(uiState) }
        fullItem("android_heading") { GbSectionHeader(stringResource(R.string.perm_ui_section_android)) }
        items(uiState.items, key = { it.id }) { PermissionItem(it, onOpenSystemSettings) }
        item("assist") { AssistiveControlsCard(onOpenSystemSettings) }
        fullItem("advanced_heading") {
            GbSectionHeader(
                stringResource(R.string.perm_ui_section_advanced),
                stringResource(R.string.perm_ui_section_advanced_subtitle),
            )
        }
        item("adb_connection") { AdbAccessCard(uiState.adbAvailable, onOpenAdbWireless) }
        item("root_connection") { RootAuthorizationCard() }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun PermissionsSummary(uiState: PermissionsUiState) {
    val granted = uiState.items.count { it.status == PermissionStatus.GRANTED }
    val total = uiState.items.size.coerceAtLeast(1)
    val complete = granted == uiState.items.size && uiState.items.isNotEmpty()
    val (modeLabel, modeColor) = when (uiState.authMode) {
        AuthorizationMode.ROOT_DIRECT -> R.string.diagnostic_root to ModeRootRed
        AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS -> R.string.shell_mode_adb to BoosterBlue
        AuthorizationMode.NORMAL, AuthorizationMode.UNAVAILABLE -> R.string.diagnostic_normal to ModeNormalGreen
    }
    GbPanel(accent = if (complete) BoosterGreen else BoosterCyan) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.settings_exec_active_mode),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            GbBadge(stringResource(modeLabel), modeColor)
        }
        GbBadge(
            stringResource(R.string.ui_action_permissions_granted_1_s_of_2_s_fdda5a, granted, uiState.items.size),
            if (complete) BoosterGreen else BoosterAmber,
        )
        LinearProgressIndicator(
            progress = { granted.toFloat() / total },
            modifier = Modifier.fillMaxWidth(),
            color = if (complete) BoosterGreen else BoosterCyan,
        )
        Text(
            stringResource(R.string.ui_permissions_revocable),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun AdbAccessCard(adbAvailable: Boolean, onOpenAdbWireless: () -> Unit) {
    GbPanel(accent = if (adbAvailable) BoosterGreen else BoosterCyan) {
        GbSectionHeader(stringResource(R.string.adb_ui_title), stringResource(R.string.adb_ui_home_subtitle))
        GbChoiceRow {
            GbBadge(
                stringResource(if (adbAvailable) R.string.settings_adb_ready else R.string.settings_adb_not_ready),
                if (adbAvailable) BoosterGreen else BoosterAmber,
            )
        }
        GbButton(stringResource(R.string.common_open_adb_assistant), onOpenAdbWireless, kind = GbButtonKind.secondaryIf(adbAvailable))
    }
}
