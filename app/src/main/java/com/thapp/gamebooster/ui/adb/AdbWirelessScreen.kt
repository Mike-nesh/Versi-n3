package com.thapp.gamebooster.ui.adb

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbNotificationPairingState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelState
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.layout.GbFeed
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.design.layout.ScreenHeading
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.design.layout.fullItem
import com.thapp.gamebooster.ui.permissions.PermissionId
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.TextSecondary
import com.thapp.gamebooster.ui.design.components.gbStepStatuses

private const val API_LOCAL_NETWORK = 37

internal data class AdbScreenState(
    val tls: Boolean,
    val wirelessEnabled: Boolean,
    val center: ConnectionCenterStatus,
    val pairing: AdbPairingState,
    val notification: AdbNotificationPairingState,
    val tunnel: AdbTunnelState,
    val message: String,
    val connectionMessage: String,
    val connecting: Boolean,
    val localNetworkDenied: Boolean,
) {
    val tunnelActive: Boolean
        get() = tunnel is AdbTunnelState.Ready || tunnel is AdbTunnelState.VipGrace

    val verified: Boolean
        get() = center == ConnectionCenterStatus.CONNECTED_VERIFIED ||
            center == ConnectionCenterStatus.ADB_VERIFIED_TUNNEL_INACTIVE

    fun stepsDone(): List<Boolean> {
        if (!tls) return listOf(verified, verified)
        val paired = verified || pairing == AdbPairingState.PairedAwaitingConnection ||
            pairing == AdbPairingState.Connecting || notification is AdbNotificationPairingState.Successful
        return listOf(paired || wirelessEnabled, paired, verified)
    }
}

@Suppress("LongParameterList")
internal class AdbScreenActions(
    val openDeveloperSettings: () -> Unit,
    val openNotificationSettings: () -> Unit,
    val pairFromNotification: () -> Unit,
    val cancelNotification: () -> Unit,
    val pairManually: (String, CharArray) -> Unit,
    val connect: (String) -> Unit,
    val stopTunnel: () -> Unit,
)

@Composable
@Suppress("FunctionNaming", "LongMethod")
fun AdbWirelessRoute(
    onOpenSystemSettings: (PermissionId) -> Unit,
    viewModel: AdbWirelessSetupViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var wirelessEnabled by remember { mutableStateOf(isWirelessDebuggingEnabled(context)) }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                wirelessEnabled = isWirelessDebuggingEnabled(context)
                viewModel.onScreenResumed()
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    var pendingLocalNetworkAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var localNetworkDenied by rememberSaveable { mutableStateOf(false) }
    val localNetworkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val action = pendingLocalNetworkAction
        pendingLocalNetworkAction = null
        localNetworkDenied = !it
        if (it) action?.invoke()
    }
    val withLocalNetwork: (() -> Unit) -> Unit = { action ->
        if (Build.VERSION.SDK_INT < API_LOCAL_NETWORK ||
            hasPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK)
        ) {
            action()
        } else {
            pendingLocalNetworkAction = action
            localNetworkLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
    }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) {
            viewModel.notificationPermissionDenied()
        } else if (viewModel.startNotificationPairing("")) {
            openDeveloperSettings(context)
        }
    }
    val state = AdbScreenState(
        tls = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
        wirelessEnabled = wirelessEnabled,
        center = viewModel.centerStatus.collectAsStateWithLifecycle().value,
        pairing = viewModel.pairingState.collectAsStateWithLifecycle().value,
        notification = viewModel.notificationPairingState.collectAsStateWithLifecycle().value,
        tunnel = viewModel.tunnelState.collectAsStateWithLifecycle().value,
        message = viewModel.message.collectAsStateWithLifecycle().value,
        connectionMessage = viewModel.connectionMessage.collectAsStateWithLifecycle().value,
        connecting = viewModel.connecting.collectAsStateWithLifecycle().value,
        localNetworkDenied = localNetworkDenied,
    )
    val actions = remember(viewModel, onOpenSystemSettings) {
        AdbScreenActions(
            openDeveloperSettings = { openDeveloperSettings(context) },
            openNotificationSettings = { onOpenSystemSettings(PermissionId.NOTIFICATIONS) },
            pairFromNotification = {
                withLocalNetwork {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        !hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    ) {
                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else if (viewModel.startNotificationPairing("")) {
                        openDeveloperSettings(context)
                    }
                }
            },
            cancelNotification = viewModel::stopNotificationPairing,
            pairManually = { port, code -> withLocalNetwork { viewModel.pair(port, code) } },
            connect = { port -> withLocalNetwork { viewModel.connectWirelessAdb(port) } },
            stopTunnel = viewModel::disconnectTunnel,
        )
    }
    AdbWirelessScreen(state, actions)
}

@Composable
@Suppress("FunctionNaming")
private fun AdbWirelessScreen(state: AdbScreenState, actions: AdbScreenActions) {
    val done = state.stepsDone()
    val statuses = gbStepStatuses(done)
    GbFeed(minCardWidth = 360.dp) {
        fullItem("adb_header") {
            ScreenHeading(
                stringResource(R.string.adb_ui_eyebrow),
                stringResource(R.string.adb_ui_title),
                stringResource(if (state.tls) R.string.adb_ui_subtitle_tls else R.string.adb_ui_subtitle_legacy),
            )
        }
        fullItem("adb_status") { AdbStatusHero(state, done, actions) }
        if (state.tls) {
            item("step_enable") { TlsEnableStep(statuses[0], actions) }
            item("step_pair") { TlsPairStep(state, statuses[1], actions) }
            item("step_connect") { TlsConnectStep(state, statuses[2], actions) }
        } else {
            item("step_legacy_enable") { LegacyEnableStep(statuses[0]) }
            item("step_legacy_connect") { LegacyConnectStep(state, statuses[1], actions) }
        }
        fullItem("adb_daemon") { MasterDaemonPanel() }
        fullItem("adb_daemon_tools") { DaemonToolsPanel() }
        item("adb_note") {
            GbPanel {
                GbSectionHeader(
                    stringResource(R.string.adb_ui_info_footer_title),
                    stringResource(R.string.adb_ui_info_footer_subtitle),
                )
                Text(
                    stringResource(R.string.adb_ui_info_footer_body),
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun AdbStatusHero(state: AdbScreenState, done: List<Boolean>, actions: AdbScreenActions) {
    val completed = done.count { it }
    GbPanel(accent = if (state.tunnelActive) BoosterGreen else BoosterCyan) {
        GbSectionHeader(stringResource(R.string.adb_ui_status_title))
        GbBadge(stringResource(centerLabel(state.center)), centerColor(state.center))
        LinearProgressIndicator(
            progress = { completed.toFloat() / done.size },
            modifier = Modifier.fillMaxWidth(),
            color = if (completed == done.size) BoosterGreen else BoosterCyan,
        )
        Text(
            if (completed == done.size) {
                stringResource(R.string.adb_ui_progress_done)
            } else {
                stringResource(R.string.adb_ui_progress, completed + 1, done.size)
            },
            color = TextSecondary,
            style = MaterialTheme.typography.labelLarge,
        )
        GbChoiceRow {
            WirelessBadge(state)
            GbBadge(pairingLabel(state.pairing), if (state.verified) BoosterGreen else BoosterAmber)
            GbBadge(tunnelLabel(state.tunnel), if (state.tunnelActive) BoosterGreen else BoosterAmber)
        }
        if (state.tunnelActive || state.tunnel is AdbTunnelState.RestorationPending) {
            GbButton(stringResource(R.string.adb_ui_btn_stop_tunnel), actions.stopTunnel, kind = GbButtonKind.Secondary)
        }
        GbNotice(state.message, kind = if (state.tunnelActive) GbNoticeKind.Success else GbNoticeKind.Info)
        if (state.localNetworkDenied) GbNotice(stringResource(R.string.adb_ui_local_network_denied), kind = GbNoticeKind.Warning)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun WirelessBadge(state: AdbScreenState) {
    val label = when {
        !state.tls -> R.string.adb_ui_wireless_legacy_required
        state.wirelessEnabled -> R.string.adb_ui_wireless_on
        else -> R.string.adb_ui_wireless_off
    }
    GbBadge(stringResource(label), if (state.tls && state.wirelessEnabled) BoosterGreen else BoosterAmber)
}

private fun centerLabel(status: ConnectionCenterStatus): Int = when (status) {
    ConnectionCenterStatus.DISCONNECTED -> R.string.adb_ui_center_disconnected
    ConnectionCenterStatus.NEEDS_ACTIVATION -> R.string.adb_ui_center_needs_activation
    ConnectionCenterStatus.PAIRING -> R.string.adb_ui_center_pairing
    ConnectionCenterStatus.CONNECTING -> R.string.adb_ui_center_connecting
    ConnectionCenterStatus.PAIRED_NEEDS_CONNECTION -> R.string.adb_ui_center_paired_needs_conn
    ConnectionCenterStatus.CONNECTED_VERIFIED -> R.string.adb_ui_center_connected_verified
    ConnectionCenterStatus.ADB_VERIFIED_TUNNEL_INACTIVE -> R.string.adb_ui_center_adb_verified_inactive
    ConnectionCenterStatus.PERMISSION_REVOKED -> R.string.adb_ui_center_permission_revoked
    ConnectionCenterStatus.ERROR -> R.string.adb_ui_center_error
    ConnectionCenterStatus.NOT_COMPATIBLE -> R.string.adb_ui_center_not_compatible
}

private fun centerColor(status: ConnectionCenterStatus) = when (status) {
    ConnectionCenterStatus.CONNECTED_VERIFIED -> BoosterGreen
    ConnectionCenterStatus.NEEDS_ACTIVATION,
    ConnectionCenterStatus.PERMISSION_REVOKED,
    ConnectionCenterStatus.ERROR,
    ConnectionCenterStatus.NOT_COMPATIBLE,
    -> BoosterAmber
    else -> BoosterCyan
}

private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun isWirelessDebuggingEnabled(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && runCatching {
        Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
    }.getOrDefault(false)

private fun openDeveloperSettings(context: Context) {
    val opened = runCatching {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
    }.isSuccess
    if (!opened) runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
}
