package com.thapp.gamebooster.ui.adb

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import com.thapp.gamebooster.R
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbConnectionTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbNotificationPairingState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelState
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.CyberCardElevated
import com.thapp.gamebooster.ui.theme.TextSecondary
import com.thapp.gamebooster.ui.design.components.GbStepCard
import com.thapp.gamebooster.ui.design.components.GbStepStatus

private const val PORT_DIGITS = 5
private const val CODE_DIGITS = 6
private const val STEP_ONE = 1
private const val STEP_TWO = 2
private const val STEP_THREE = 3

@Composable
@Suppress("FunctionNaming")
internal fun TlsEnableStep(status: GbStepStatus, actions: AdbScreenActions) {
    GbStepCard(
        STEP_ONE,
        stringResource(R.string.adb_ui_step1_tls_title),
        stringResource(R.string.adb_ui_step1_tls_subtitle),
        status,
    ) {
        GbButton(
            stringResource(R.string.adb_ui_btn_open_dev_settings),
            actions.openDeveloperSettings,
            kind = GbButtonKind.secondaryIf(status == GbStepStatus.DONE),
        )
        StepNote(stringResource(R.string.adb_ui_step1_tls_note))
    }
}

@Composable
@Suppress("FunctionNaming")
internal fun TlsPairStep(state: AdbScreenState, status: GbStepStatus, actions: AdbScreenActions) {
    val notification = state.notification
    val listening = notification is AdbNotificationPairingState.Searching ||
        notification is AdbNotificationPairingState.Ready ||
        notification is AdbNotificationPairingState.Pairing
    GbStepCard(
        STEP_TWO,
        stringResource(R.string.adb_ui_step2_title),
        stringResource(R.string.adb_ui_step2_subtitle),
        status,
    ) {
        GbButton(
            stringResource(R.string.adb_ui_btn_pair_notification),
            actions.pairFromNotification,
            enabled = !listening,
            kind = GbButtonKind.secondaryIf(status == GbStepStatus.DONE),
        )
        GbBadge(
            notificationLabel(notification),
            if (notification is AdbNotificationPairingState.Successful) BoosterGreen else BoosterCyan,
        )
        if (listening) {
            GbButton(stringResource(R.string.adb_ui_btn_cancel_notification), actions.cancelNotification,
                kind = GbButtonKind.Secondary)
        }
        GbButton(stringResource(R.string.adb_ui_btn_allow_notifications), actions.openNotificationSettings,
            kind = GbButtonKind.Secondary)
        StepNote(stringResource(R.string.adb_ui_step2_note))
        ManualPairing(state.pairing == AdbPairingState.Pairing, state.message, actions.pairManually)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun ManualPairing(pairing: Boolean, message: String, onPair: (String, CharArray) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var port by rememberSaveable { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    TextButton(onClick = { open = !open }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.adb_ui_manual_pair_title))
    }
    if (!open) return
    StepNote(stringResource(R.string.adb_ui_manual_pair_hint))
    OutlinedTextField(
        value = port,
        onValueChange = { port = it.filter(Char::isDigit).take(PORT_DIGITS) },
        label = { Text(stringResource(R.string.adb_ui_pair_port_label)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = code,
        onValueChange = { code = it.filter(Char::isDigit).take(CODE_DIGITS) },
        label = { Text(stringResource(R.string.adb_ui_pair_code_label)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth(),
    )
    GbButton(
        stringResource(if (pairing) R.string.adb_ui_btn_pairing else R.string.adb_ui_btn_pair_manual),
        {
            onPair(port, code.toCharArray())
            code = ""
        },
        enabled = !pairing && port.isNotEmpty() && code.length == CODE_DIGITS,
    )
    GbNotice(message)
}

@Composable
@Suppress("FunctionNaming")
internal fun TlsConnectStep(state: AdbScreenState, status: GbStepStatus, actions: AdbScreenActions) {
    GbStepCard(
        STEP_THREE,
        stringResource(R.string.adb_ui_step3_title),
        stringResource(R.string.adb_ui_step3_subtitle),
        status,
    ) {
        GbButton(
            stringResource(if (state.connecting) R.string.adb_ui_btn_verifying else R.string.adb_ui_btn_retry_connect),
            { actions.connect("") },
            enabled = !state.connecting,
            kind = GbButtonKind.secondaryIf(status != GbStepStatus.CURRENT),
        )
        GbNotice(state.connectionMessage, kind = if (state.verified) GbNoticeKind.Success else GbNoticeKind.Info)
        StepNote(stringResource(R.string.adb_ui_step3_note))
    }
}

@Composable
@Suppress("FunctionNaming")
internal fun LegacyEnableStep(status: GbStepStatus) {
    GbStepCard(
        STEP_ONE,
        stringResource(R.string.adb_ui_step1_legacy_title),
        stringResource(R.string.adb_ui_step1_legacy_subtitle),
        status,
    ) {
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = CyberCardElevated) {
            Text(
                stringResource(R.string.adb_ui_step1_legacy_commands),
                Modifier.padding(12.dp),
                color = BoosterCyan,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        StepNote(stringResource(R.string.adb_ui_step1_legacy_note))
        StepNote(stringResource(R.string.adb_ui_step1_legacy_security))
    }
}

@Composable
@Suppress("FunctionNaming")
internal fun LegacyConnectStep(state: AdbScreenState, status: GbStepStatus, actions: AdbScreenActions) {
    var port by rememberSaveable { mutableStateOf("5555") }
    GbStepCard(
        STEP_TWO,
        stringResource(R.string.adb_ui_step2_legacy_title),
        stringResource(R.string.adb_ui_step2_legacy_subtitle),
        status,
    ) {
        OutlinedTextField(
            value = port,
            onValueChange = { port = it.filter(Char::isDigit).take(PORT_DIGITS) },
            label = { Text(stringResource(R.string.adb_ui_legacy_port_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        GbButton(
            stringResource(if (state.connecting) R.string.adb_ui_btn_verifying else R.string.adb_ui_btn_connect_legacy),
            { actions.connect(port) },
            enabled = !state.connecting,
        )
        GbNotice(state.connectionMessage, kind = if (state.verified) GbNoticeKind.Success else GbNoticeKind.Info)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun StepNote(text: String) {
    Text(text, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun pairingLabel(pairing: AdbPairingState): String = when (pairing) {
    is AdbPairingState.Connected -> when (pairing.transport) {
        AdbConnectionTransport.LEGACY_RSA -> stringResource(R.string.adb_ui_pairing_connected_rsa, pairing.port)
        AdbConnectionTransport.TLS -> stringResource(R.string.adb_ui_pairing_connected_tls, pairing.port)
    }
    AdbPairingState.Pairing -> stringResource(R.string.adb_ui_pairing_in_progress)
    AdbPairingState.Connecting -> stringResource(R.string.adb_ui_pairing_connecting)
    AdbPairingState.PairedAwaitingConnection -> stringResource(R.string.adb_ui_pairing_saved_unverified)
    is AdbPairingState.AuthorizationRevoked -> stringResource(R.string.adb_ui_pairing_revoked)
    else -> stringResource(R.string.adb_ui_pairing_unverified)
}

@Composable
internal fun tunnelLabel(tunnel: AdbTunnelState): String = when (tunnel) {
    AdbTunnelState.Inactive -> stringResource(R.string.adb_ui_tunnel_inactive)
    AdbTunnelState.VipRequired -> stringResource(R.string.adb_ui_tunnel_vip_required)
    AdbTunnelState.PairingRequired -> stringResource(R.string.adb_ui_tunnel_pairing_required)
    is AdbTunnelState.Starting -> stringResource(R.string.adb_ui_tunnel_starting, tunnel.port)
    is AdbTunnelState.Ready -> stringResource(R.string.adb_ui_tunnel_ready, tunnel.capabilities.size)
    is AdbTunnelState.VipGrace -> stringResource(R.string.adb_ui_tunnel_vip_grace)
    is AdbTunnelState.Recovering -> stringResource(R.string.adb_ui_tunnel_recovering, tunnel.attempt)
    is AdbTunnelState.RestorationPending -> stringResource(R.string.adb_ui_tunnel_restoration_pending)
    is AdbTunnelState.Failed -> stringResource(R.string.adb_ui_tunnel_failed, tunnel.reason)
}

@Composable
private fun notificationLabel(state: AdbNotificationPairingState): String = when (state) {
    AdbNotificationPairingState.Inactive -> stringResource(R.string.adb_ui_notif_state_inactive)
    AdbNotificationPairingState.Searching -> stringResource(R.string.adb_ui_notif_state_searching)
    is AdbNotificationPairingState.Ready -> stringResource(R.string.adb_ui_notif_state_ready, state.port)
    AdbNotificationPairingState.Pairing -> stringResource(R.string.adb_ui_notif_state_pairing)
    AdbNotificationPairingState.Successful -> stringResource(R.string.adb_ui_notif_state_success)
    is AdbNotificationPairingState.Failed -> state.message
}
