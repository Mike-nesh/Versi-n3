package com.thapp.gamebooster.ui.permissions

import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.assist.GameAssistAccessibilityService
import com.thapp.gamebooster.privileged.root.RootEngineCapability
import com.thapp.gamebooster.privileged.root.RootEngineState
import com.thapp.gamebooster.privileged.root.RootImplementation
import com.thapp.gamebooster.privileged.root.RootVerificationStatus
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbSwitch
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.TextSecondary

@Composable
@Suppress("FunctionNaming")
internal fun RootAuthorizationCard(
    viewModel: RootAuthorizationViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val isConnecting = state.status == RootVerificationStatus.CONNECTING
    val verified = state.status == RootVerificationStatus.VERIFIED
    val (statusLabel, statusColor) = rootStatusBadge(state.status)

    GbPanel(accent = if (verified) BoosterGreen else BoosterCyan) {
        GbSectionHeader(
            stringResource(R.string.root_engine_title),
            stringResource(R.string.root_engine_description),
        )
        GbBadge(stringResource(statusLabel), statusColor)
        if (isConnecting) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        RootVerifiedDetails(state)
        val noticeText = error ?: state.message
        if (noticeText.isNotBlank()) {
            GbNotice(noticeText, kind = if (verified) GbNoticeKind.Success else GbNoticeKind.Info)
        }
        GbButton(
            stringResource(if (verified) R.string.root_engine_verify else R.string.root_engine_request),
            viewModel::verify,
            enabled = !isConnecting,
        )
        val canRelease = state.status != RootVerificationStatus.DISCONNECTED &&
            state.status != RootVerificationStatus.PROVIDER_NOT_FOUND
        if (canRelease) {
            GbButton(
                stringResource(R.string.root_engine_release),
                viewModel::release,
                enabled = !isConnecting,
                kind = GbButtonKind.Secondary,
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun RootVerifiedDetails(state: RootEngineState) {
    if (state.uid != null) {
        Text(
            "${stringResource(R.string.root_engine_uid)}: ${state.uid}",
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (state.uid != 0) return
    val provider = when (state.implementation) {
        RootImplementation.MAGISK -> "Magisk"
        RootImplementation.KERNEL_SU -> "KernelSU"
        RootImplementation.APATCH -> "APatch"
        RootImplementation.UNKNOWN -> stringResource(R.string.root_engine_provider_unknown)
    }
    Text(
        "${stringResource(R.string.root_engine_provider)}: $provider",
        color = TextSecondary,
        style = MaterialTheme.typography.bodySmall,
    )
    state.selinuxMode?.let {
        Text(
            "${stringResource(R.string.root_engine_selinux)}: $it",
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Text(stringResource(R.string.root_engine_capabilities), style = MaterialTheme.typography.labelLarge)
    GbChoiceRow {
        state.capabilities.forEach { capability ->
            GbBadge(stringResource(capabilityLabel(capability)), BoosterGreen)
        }
    }
}

private fun rootStatusBadge(status: RootVerificationStatus) = when (status) {
    RootVerificationStatus.DISCONNECTED -> R.string.root_engine_disconnected to BoosterAmber
    RootVerificationStatus.CONNECTING -> R.string.root_engine_connecting to BoosterCyan
    RootVerificationStatus.VERIFIED -> R.string.root_engine_verified to BoosterGreen
    RootVerificationStatus.PROVIDER_NOT_FOUND -> R.string.root_engine_provider_missing to BoosterAmber
    RootVerificationStatus.AUTHORIZATION_REQUIRED -> R.string.root_engine_authorization_required to BoosterAmber
    RootVerificationStatus.WRONG_UID -> R.string.root_engine_wrong_uid to BoosterAmber
    RootVerificationStatus.ROOT_SERVICE_UNAVAILABLE -> R.string.root_engine_service_unavailable to BoosterAmber
    RootVerificationStatus.ERROR -> R.string.root_engine_error to BoosterAmber
}

private fun capabilityLabel(capability: RootEngineCapability): Int = when (capability) {
    RootEngineCapability.UID_0_VERIFIED -> R.string.root_engine_capability_uid
    RootEngineCapability.LIBSU_SHELL -> R.string.root_engine_capability_shell
    RootEngineCapability.ROOT_SERVICE_BINDER -> R.string.root_engine_capability_service
    RootEngineCapability.SELINUX_INSPECTION -> R.string.root_engine_capability_selinux
}

@Composable
@Suppress("FunctionNaming")
internal fun AssistiveControlsCard(onOpenSystemSettings: (PermissionId) -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) {
        context.getSharedPreferences(GameAssistAccessibilityService.PREFS, Context.MODE_PRIVATE)
    }
    var consent by remember { mutableStateOf(prefs.getBoolean(GameAssistAccessibilityService.KEY_CONSENT, false)) }
    var overlay by remember { mutableStateOf(prefs.getBoolean(GameAssistAccessibilityService.KEY_OVERLAY, false)) }
    var disclosure by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var enabled by remember { mutableStateOf(isAssistServiceEnabled(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) enabled = isAssistServiceEnabled(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    GbPanel(accent = if (enabled) BoosterGreen else null) {
        GbSectionHeader(stringResource(R.string.gb2_assist_title), stringResource(R.string.gb2_assist_description))
        GbBadge(
            stringResource(if (enabled) R.string.gb2_access_enabled else R.string.gb2_access_disabled),
            if (enabled) BoosterGreen else BoosterAmber,
        )
        Text(
            stringResource(R.string.gb2_access_limitations),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        if (!consent) {
            GbButton(stringResource(R.string.gb2_access_review), { disclosure = true })
        } else {
            AssistiveConsentControls(
                enabled = enabled,
                overlay = overlay,
                prefs = prefs,
                onOverlayChange = { overlay = it },
                onRevoke = {
                    consent = false
                    overlay = false
                },
                onOpenSettings = { onOpenSystemSettings(PermissionId.ACCESSIBILITY) },
            )
        }
    }
    if (disclosure) {
        AssistiveDisclosureDialog(
            onAccept = {
                prefs.edit { putBoolean(GameAssistAccessibilityService.KEY_CONSENT, true) }
                consent = true
                disclosure = false
                onOpenSystemSettings(PermissionId.ACCESSIBILITY)
            },
            onDismiss = { disclosure = false },
        )
    }
}

@Composable
@Suppress("FunctionNaming", "LongParameterList")
private fun AssistiveConsentControls(
    enabled: Boolean,
    overlay: Boolean,
    prefs: SharedPreferences,
    onOverlayChange: (Boolean) -> Unit,
    onRevoke: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    GbButton(stringResource(R.string.gb2_access_open_settings), onOpenSettings, kind = GbButtonKind.Secondary)
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.gb2_assist_show_controls),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        GbSwitch(
            checked = overlay,
            onCheckedChange = { checked ->
                onOverlayChange(checked)
                prefs.edit { putBoolean(GameAssistAccessibilityService.KEY_OVERLAY, checked) }
            },
            enabled = enabled,
        )
    }
    TextButton(
        onClick = {
            onRevoke()
            prefs.edit {
                putBoolean(GameAssistAccessibilityService.KEY_OVERLAY, false)
                putBoolean(GameAssistAccessibilityService.KEY_CONSENT, false)
            }
        },
        modifier = Modifier.heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.gb2_access_revoke_consent)) }
}

@Composable
@Suppress("FunctionNaming")
private fun AssistiveDisclosureDialog(onAccept: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.gb2_access_disclosure_title)) },
        text = { Text(stringResource(R.string.gb2_access_disclosure)) },
        confirmButton = {
            TextButton(onClick = onAccept) { Text(stringResource(R.string.gb2_access_accept)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@SuppressLint("UseKtx")
private fun isAssistServiceEnabled(context: Context): Boolean {
    val manager = context.getSystemService(AccessibilityManager::class.java)
    return manager?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        ?.any {
            it.resolveInfo.serviceInfo.packageName == context.packageName &&
                it.resolveInfo.serviceInfo.name == GameAssistAccessibilityService::class.java.name
        } == true
}
