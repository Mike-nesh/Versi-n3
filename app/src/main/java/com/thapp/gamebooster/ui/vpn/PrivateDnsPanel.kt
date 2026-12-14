package com.thapp.gamebooster.ui.vpn

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.R
import com.thapp.gamebooster.compat.engine.CompatibilityEngine
import com.thapp.gamebooster.compat.engine.CompatibilityInvalidations
import com.thapp.gamebooster.domain.models.compat.FeatureAvailability
import com.thapp.gamebooster.domain.models.compat.FeatureId
import com.thapp.gamebooster.domain.models.compat.FeatureSupport
import com.thapp.gamebooster.compat.report.CompatibilityFormatter
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.engines.dns.DnsEngine
import com.thapp.gamebooster.engines.dns.PrivateDnsApplyResult
import com.thapp.gamebooster.engines.dns.PrivateDnsMode
import com.thapp.gamebooster.engines.dns.PrivateDnsPlan
import com.thapp.gamebooster.engines.dns.PrivateDnsState
import com.thapp.gamebooster.privileged.PrivilegedExecutor
import com.thapp.gamebooster.ui.design.layout.AdaptivePair
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbChip
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.design.components.OnResumeEffect
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.TextSecondary
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PrivateDnsUiState(
    val supportedByAndroid: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P,
    val observed: PrivateDnsState? = null,
    val feature: FeatureAvailability? = null,
    val targetMode: PrivateDnsMode = PrivateDnsMode.OPPORTUNISTIC,
    val hostnameDraft: String = PRESET_CLOUDFLARE,
    val lastPlan: PrivateDnsPlan? = null,
    val busy: Boolean = false,
    val feedback: String? = null,
    val feedbackSuccess: Boolean = false,
) {
    val canApplyDirectly: Boolean
        get() = supportedByAndroid && feature?.support == FeatureSupport.SUPPORTED
}

private const val PRESET_CLOUDFLARE = "one.one.one.one"
private const val PRESET_GOOGLE = "dns.google"
private const val PRESET_QUAD9 = "dns.quad9.net"

@HiltViewModel
class PrivateDnsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dnsEngine: DnsEngine,
    private val privilegedExecutor: PrivilegedExecutor,
    private val compatibilityEngine: CompatibilityEngine,
    private val invalidations: CompatibilityInvalidations,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {
    private val mutableState = MutableStateFlow(PrivateDnsUiState())
    internal val state = mutableState.asStateFlow()
    private var initializedDraft = false

    init {
        refresh()
        viewModelScope.launch {
            invalidations.events().collect { refresh() }
        }
    }

    fun refresh() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        viewModelScope.launch {
            val (observed, availability) = withContext(dispatchers.io) {
                val dns = dnsEngine.readState()
                val feat = runCatching {
                    compatibilityEngine.evaluateCompatibility()
                        .oemCompatibility.supportedFeatures[FeatureId.PRIVATE_DNS_CONTROL]
                }.getOrNull()
                dns to feat
            }
            mutableState.update { current ->
                val nextMode = if (!initializedDraft && observed.mode != PrivateDnsMode.UNKNOWN) {
                    observed.mode
                } else {
                    current.targetMode
                }
                val nextHost = if (!initializedDraft && !observed.specifier.isNullOrBlank()) {
                    observed.specifier
                } else {
                    current.hostnameDraft
                }
                initializedDraft = true
                current.copy(
                    observed = observed,
                    feature = availability,
                    targetMode = nextMode,
                    hostnameDraft = nextHost,
                )
            }
        }
    }

    fun selectPrivateDnsMode(mode: PrivateDnsMode) {
        if (mode == PrivateDnsMode.UNKNOWN) return
        mutableState.update { it.copy(targetMode = mode, feedback = null) }
    }

    fun updateHostname(value: String) {
        mutableState.update {
            it.copy(
                targetMode = PrivateDnsMode.HOSTNAME,
                hostnameDraft = value.trim(),
                feedback = null,
            )
        }
    }

    fun applySelected() {
        val snapshot = mutableState.value
        if (snapshot.busy || !snapshot.supportedByAndroid) return
        viewModelScope.launch {
            mutableState.update { it.copy(busy = true, feedback = null) }
            try {
                val outcome = withContext(dispatchers.io) {
                    when (val planned = dnsEngine.plan(snapshot.targetMode, snapshot.hostnameDraft)) {
                        is PrivateDnsApplyResult.Applied -> dnsEngine.applyPrivateDns(privilegedExecutor, planned.plan)
                        else -> planned
                    }
                }
                handleOutcome(outcome, isRestore = false)
            } finally {
                mutableState.update { it.copy(busy = false) }
            }
        }
    }

    fun restorePrevious() {
        val plan = mutableState.value.lastPlan ?: return
        if (mutableState.value.busy) return
        viewModelScope.launch {
            mutableState.update { it.copy(busy = true, feedback = null) }
            try {
                val outcome = withContext(dispatchers.io) {
                    dnsEngine.restore(privilegedExecutor, plan)
                }
                handleOutcome(outcome, isRestore = true)
            } finally {
                mutableState.update { it.copy(busy = false) }
            }
        }
    }

    private fun handleOutcome(result: PrivateDnsApplyResult, isRestore: Boolean) {
        val refreshed = dnsEngine.readState()
        when (result) {
            is PrivateDnsApplyResult.Applied -> mutableState.update {
                it.copy(
                    observed = result.verified,
                    lastPlan = if (isRestore) null else result.plan,
                    targetMode = result.verified.mode.takeIf { m -> m != PrivateDnsMode.UNKNOWN } ?: it.targetMode,
                    hostnameDraft = result.verified.specifier ?: it.hostnameDraft,
                    feedback = context.getString(
                        if (isRestore) R.string.p6_dns_restored_ok else R.string.p6_dns_applied_ok,
                        result.verified.describe(context),
                    ),
                    feedbackSuccess = true,
                )
            }
            is PrivateDnsApplyResult.Rejected -> updateFailure(refreshed, result.reason)
            is PrivateDnsApplyResult.ShellUnavailable -> updateFailure(refreshed, result.reason)
            is PrivateDnsApplyResult.CommandFailed -> updateFailure(
                refreshed,
                result.output.stderr.ifBlank { context.getString(R.string.p6_dns_apply_failed) },
            )
            is PrivateDnsApplyResult.VerificationFailed -> updateFailure(
                refreshed,
                context.getString(R.string.p6_dns_verify_failed),
            )
        }
    }

    private fun updateFailure(observed: PrivateDnsState, reason: String) {
        mutableState.update {
            it.copy(observed = observed, feedback = reason, feedbackSuccess = false)
        }
    }
}

@Composable
@Suppress("FunctionNaming")
internal fun PrivateDnsPanel(
    onOpenAdbWireless: () -> Unit,
    viewModel: PrivateDnsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()

    OnResumeEffect(viewModel) { viewModel.refresh() }

    GbPanel(accent = if (state.observed?.mode == PrivateDnsMode.HOSTNAME) BoosterGreen else BoosterCyan) {
        GbSectionHeader(
            stringResource(R.string.p6_dns_system_title),
            stringResource(R.string.p6_dns_system_subtitle),
        )
        if (!state.supportedByAndroid) {
            GbBadge(stringResource(R.string.p6_unsupported_device), BoosterAmber)
            Text(
                stringResource(R.string.p6_dns_unsupported_android),
                color = TextSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
            return@GbPanel
        }
        PrivateDnsObservedHeader(context, state)
        PrivateDnsModeInputs(state, viewModel)
        if (state.canApplyDirectly) {
            PrivateDnsDirectActions(context, state, viewModel)
        } else {
            PrivateDnsUnsupportedActions(context, state.feature, onOpenAdbWireless)
        }
        state.feedback?.let { GbNotice(it, kind = if (state.feedbackSuccess) GbNoticeKind.Success else GbNoticeKind.Warning) }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun PrivateDnsObservedHeader(context: Context, state: PrivateDnsUiState) {
    val observed = state.observed
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.p6_dns_current_label),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        GbBadge(
            stringResource(modeLabelRes(observed?.mode ?: PrivateDnsMode.UNKNOWN)),
            when (observed?.mode) {
                PrivateDnsMode.HOSTNAME, PrivateDnsMode.OPPORTUNISTIC -> BoosterGreen
                else -> BoosterAmber
            },
        )
    }
    observed?.let {
        Text(it.describe(context), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
    }
    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
@Suppress("FunctionNaming")
private fun PrivateDnsModeInputs(
    state: PrivateDnsUiState,
    viewModel: PrivateDnsViewModel,
) {
    val editable = state.canApplyDirectly && !state.busy
    GbChoiceRow {
        listOf(
            PrivateDnsMode.OFF,
            PrivateDnsMode.OPPORTUNISTIC,
            PrivateDnsMode.HOSTNAME,
        ).forEach { mode ->
            GbChip(
                selected = state.targetMode == mode,
                onClick = { viewModel.selectPrivateDnsMode(mode) },
                label = { Text(stringResource(modeLabelRes(mode))) },
                enabled = editable,
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
    if (state.targetMode == PrivateDnsMode.HOSTNAME) {
        GbChoiceRow {
            listOf(
                stringResource(R.string.profiles_dns_cloudflare) to PRESET_CLOUDFLARE,
                stringResource(R.string.profiles_dns_google) to PRESET_GOOGLE,
                stringResource(R.string.profiles_dns_quad9) to PRESET_QUAD9,
            ).forEach { (label, host) ->
                GbChip(
                    selected = state.hostnameDraft.equals(host, ignoreCase = true),
                    onClick = { viewModel.updateHostname(host) },
                    label = { Text(label) },
                    enabled = editable,
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        OutlinedTextField(
            value = state.hostnameDraft,
            onValueChange = viewModel::updateHostname,
            label = { Text(stringResource(R.string.p6_dns_hostname_label)) },
            singleLine = true,
            enabled = editable,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun PrivateDnsDirectActions(
    context: Context,
    state: PrivateDnsUiState,
    viewModel: PrivateDnsViewModel,
) {
    AdaptivePair(
        first = {
            GbButton(
                stringResource(R.string.p6_dns_apply_action),
                viewModel::applySelected,
                enabled = !state.busy,
            )
        },
        second = {
            GbButton(
                stringResource(R.string.p6_dns_open_system_settings),
                { openNetworkSettings(context) },
                kind = GbButtonKind.Secondary,
            )
        },
    )
    if (state.lastPlan != null) {
        GbButton(
            stringResource(R.string.p6_dns_restore_previous),
            viewModel::restorePrevious,
            enabled = !state.busy,
            kind = GbButtonKind.Secondary,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun PrivateDnsUnsupportedActions(
    context: Context,
    feature: FeatureAvailability?,
    onOpenAdbWireless: () -> Unit,
) {
    val formatter = remember(context) { CompatibilityFormatter(context) }
    val support = feature?.support
    GbBadge(
        support?.let(formatter::featureSupport) ?: stringResource(R.string.p6_unsupported_device),
        BoosterAmber,
    )
    feature?.reason?.takeIf { it.isNotBlank() }?.let {
        Text(it, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
    }
    val hintRes = when (support) {
        FeatureSupport.REQUIRES_SHELL -> R.string.profiles_enable_shell
        FeatureSupport.REQUIRES_ROOT -> R.string.profiles_enable_root
        FeatureSupport.UNVERIFIED -> R.string.profiles_enable_unverified
        else -> R.string.profiles_enable_none
    }
    Text(stringResource(hintRes), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
    if (support == FeatureSupport.REQUIRES_SHELL) {
        AdaptivePair(
            first = { GbButton(stringResource(R.string.common_open_adb_assistant), onOpenAdbWireless) },
            second = {
                GbButton(
                    stringResource(R.string.p6_dns_open_system_settings),
                    { openNetworkSettings(context) },
                    kind = GbButtonKind.Secondary,
                )
            },
        )
    } else {
        GbButton(
            stringResource(R.string.p6_dns_open_system_settings),
            { openNetworkSettings(context) },
            kind = GbButtonKind.Secondary,
        )
    }
}

private fun modeLabelRes(mode: PrivateDnsMode): Int = when (mode) {
    PrivateDnsMode.OFF -> R.string.common_off
    PrivateDnsMode.OPPORTUNISTIC -> R.string.p6_dns_mode_auto
    PrivateDnsMode.HOSTNAME -> R.string.p6_dns_mode_hostname
    PrivateDnsMode.UNKNOWN -> R.string.p6_dns_mode_unknown
}

internal fun openNetworkSettings(context: Context) {
    val opened = runCatching {
        context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    if (!opened) {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
