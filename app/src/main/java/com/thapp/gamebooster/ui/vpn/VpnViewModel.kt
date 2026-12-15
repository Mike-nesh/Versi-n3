package com.thapp.gamebooster.ui.vpn

import android.content.Context
import android.net.VpnService
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.core.mvi.MviViewModel
import com.thapp.gamebooster.core.net.AppNetPolicy
import com.thapp.gamebooster.core.net.AppNetRule
import com.thapp.gamebooster.core.net.ThrottlePreset
import com.thapp.gamebooster.engines.network.VpnClashDetector
import com.thapp.gamebooster.infrastructure.system_apis.LoopbackVpnFirewallService
import com.thapp.gamebooster.engines.vpn.dns.DnsPrivacyPolicyRepository
import com.thapp.gamebooster.engines.vpn.policy.AppNetPolicyRepository
import com.thapp.gamebooster.engines.vpn.policy.HybridVpnRuntimeCertification
import com.thapp.gamebooster.session.GameSessionManager
import com.thapp.gamebooster.session.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@HiltViewModel
@Suppress("LongParameterList", "TooManyFunctions")
class VpnViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val policies: AppNetPolicyRepository,
    private val dns: DnsPrivacyPolicyRepository,
    private val sessions: GameSessionManager,
    private val clashDetector: VpnClashDetector,
    private val runtimeCertification: HybridVpnRuntimeCertification,
    private val dispatchers: DispatcherProvider,
) : MviViewModel<VpnContract.State, VpnContract.Intent, VpnContract.Effect>(
    VpnContract.State(),
) {
    private val policyMutation = Mutex()
    private val dnsMutation = Mutex()
    private val mutableLiveTraffic = MutableStateFlow(VpnContract.LiveTraffic())
    val liveTraffic: StateFlow<VpnContract.LiveTraffic> = mutableLiveTraffic.asStateFlow()

    private enum class ConsentRequest { NONE, BLOCK, HYBRID }
    private var pendingConsent = ConsentRequest.NONE

    init {
        observeBackend()
        observePolicies()
        observeDns()
        observeSession()
        refreshClashStatus()
        refreshHybridCertification()
        loadApps()
    }

    private fun refreshHybridCertification(): Boolean {
        val certified = runtimeCertification.evaluateHybridCertification().certified
        setState { copy(hybridCertified = certified) }
        return certified
    }

    private fun observeBackend() {
        viewModelScope.launch {
            LoopbackVpnFirewallService.status.collectLatest { value ->
                val wasRunning = currentState.vpnActive
                mutableLiveTraffic.value = VpnContract.LiveTraffic(
                    activeTcpConnections = value.activeTcpConnections,
                    activeUdpFlows = value.activeUdpFlows,
                    dnsCacheHits = value.dnsCacheHits,
                    dnsBlockedDomains = value.dnsBlockedDomains,
                    shapedUploadBytes = value.shapedUploadBytes,
                    shapedDownloadBytes = value.shapedDownloadBytes,
                    limitedUidCount = value.limitedUidCount,
                    refusedConnections = value.refusedConnections,
                    droppedPackets = value.droppedPackets,
                    inspectedBytes = value.inspectedBytes,
                    ipv4Packets = value.ipv4Packets,
                    ipv6Packets = value.ipv6Packets,
                )
                setState {
                    copy(
                        vpnActive = value.running,
                        liveBlockedCount = value.blockedCount,
                        liveCapturedCount = value.capturedCount,
                        forwardingAvailable = value.forwardingSupported,
                        bandwidthShapingAvailable = value.bandwidthThrottlingSupported,
                        thirdPartyVpnWarning = if (value.running) null else thirdPartyVpnWarning,
                        statusMessage = resolveStatusMessage(
                            error = value.error,
                            running = value.running,
                            forwardingSupported = value.forwardingSupported,
                            shapingSupported = value.bandwidthThrottlingSupported,
                            previous = statusMessage,
                        ),
                    )
                }
                if (!value.running && wasRunning) {
                    refreshClashStatus()
                    refreshHybridCertification()
                }
            }
        }
    }

    private fun resolveStatusMessage(
        error: String?,
        running: Boolean,
        forwardingSupported: Boolean,
        shapingSupported: Boolean,
        previous: String?,
    ): String? = when {
        error != null -> error
        running && forwardingSupported ->
            if (shapingSupported) {
                context.getString(R.string.vpn_status_hybrid_active_full)
            } else {
                context.getString(R.string.vpn_status_hybrid_active_allow_only)
            }
        running -> context.getString(R.string.vpn_status_block_active)
        else -> previous
    }

    private fun observePolicies() {
        viewModelScope.launch(dispatchers.io) {
            try {
                policies.rules.collectLatest { snapshot ->
                    val blocked = snapshot.values.asSequence()
                        .filter { it.policy == AppNetPolicy.BLOCK }
                        .mapTo(linkedSetOf()) { it.packageName }
                    setState {
                        copy(
                            blockedPackages = blocked,
                            allApps = sortApps(
                                allApps.map { app ->
                                    val rule = snapshot[app.packageName]
                                    app.copy(
                                        policy = rule?.policy ?: AppNetPolicy.BYPASS,
                                        preset = rule?.preset ?: ThrottlePreset.KB64,
                                        customBytesPerSecond = rule?.customBytesPerSecond,
                                    )
                                },
                            ),
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                setState {
                    copy(statusMessage = context.getString(R.string.vpn_status_policies_read_error))
                }
            }
        }
    }

    private fun observeDns() {
        viewModelScope.launch(dispatchers.io) {
            try {
                dns.policies.collectLatest { value ->
                    setState {
                        copy(
                            dnsEnabled = if (dnsDirty) dnsEnabled else value.active,
                            dnsDomainsDraft = if (dnsDirty) {
                                dnsDomainsDraft
                            } else {
                                value.blocked.sorted().joinToString("\n")
                            },
                            dnsSavedCount = value.blocked.size,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                setState {
                    copy(dnsStatusMessage = context.getString(R.string.vpn_status_dns_read_error))
                }
            }
        }
    }

    private fun observeSession() {
        viewModelScope.launch {
            sessions.sessionState.collectLatest { current ->
                setState {
                    copy(isGameSessionActive = current !is SessionState.Idle)
                }
            }
        }
    }

    private fun refreshClashStatus(): String? {
        if (LoopbackVpnFirewallService.status.value.running) {
            setState { copy(thirdPartyVpnWarning = null) }
            return null
        }
        val report = runCatching { clashDetector.detect() }.getOrNull()
        val warning = if (report != null && report.hasConflict &&
            report.ownerPackageName != context.packageName
        ) {
            val ownerLabel = report.ownerPackageName
                ?: context.getString(R.string.vpn_clash_unknown_owner)
            context.getString(R.string.vpn_clash_banner, ownerLabel)
        } else {
            null
        }
        setState { copy(thirdPartyVpnWarning = warning) }
        return warning
    }

    override fun onIntent(intent: VpnContract.Intent) {
        when (intent) {
            VpnContract.Intent.RefreshApps -> {
                refreshClashStatus()
                refreshHybridCertification()
                loadApps()
            }
            VpnContract.Intent.RefreshClashStatus -> {
                refreshClashStatus()
                refreshHybridCertification()
            }
            is VpnContract.Intent.SelectTab -> setState { copy(selectedTab = intent.tab) }
            is VpnContract.Intent.UpdateSearch -> setState { copy(searchQuery = intent.query) }
            is VpnContract.Intent.ToggleAppBlock ->
                saveAppPolicy(
                    intent.packageName,
                    if (intent.blocked) AppNetPolicy.BLOCK else AppNetPolicy.BYPASS,
                )
            is VpnContract.Intent.SetAppPolicy -> saveAppPolicy(intent.packageName, intent.policy)
            is VpnContract.Intent.SetThrottlePreset -> saveThrottlePreset(intent.packageName, intent.preset)
            is VpnContract.Intent.UpdateCustomRateDraft ->
                setState {
                    copy(
                        customRateDrafts = customRateDrafts +
                            (intent.packageName to intent.draft.take(MAX_CUSTOM_DIGITS)),
                    )
                }
            is VpnContract.Intent.SaveCustomRate -> saveCustomRate(intent.packageName)
            is VpnContract.Intent.ToggleMasterVpn -> toggleVpn(intent.enable)
            VpnContract.Intent.StartHybridVpn -> requestHybridVpn()
            VpnContract.Intent.OnVpnPermissionGranted -> handlePermissionGranted()
            VpnContract.Intent.OnVpnPermissionDenied -> {
                pendingConsent = ConsentRequest.NONE
                setState {
                    copy(statusMessage = context.getString(R.string.vpn_status_permission_denied))
                }
            }
            VpnContract.Intent.BlockAllDisplayed -> saveBatch(AppNetPolicy.BLOCK)
            VpnContract.Intent.AllowAllDisplayed -> saveBatch(AppNetPolicy.BYPASS)
            VpnContract.Intent.ClearAllBlocks -> editPolicies { policies.setBlockedPackages(emptySet()) }
            is VpnContract.Intent.SetDnsEnabled -> setState { copy(dnsEnabled = intent.enabled, dnsDirty = true) }
            is VpnContract.Intent.UpdateDnsDomainsDraft ->
                setState {
                    copy(
                        dnsDomainsDraft = intent.draft.take(MAX_DNS_DRAFT_CHARS),
                        dnsDirty = true,
                    )
                }
            VpnContract.Intent.SaveDnsSettings -> saveDnsSettings()
        }
    }

    private fun handlePermissionGranted() {
        val request = pendingConsent
        pendingConsent = ConsentRequest.NONE
        when (request) {
            ConsentRequest.HYBRID -> startHybridVpnInternal()
            ConsentRequest.BLOCK -> startVpnInternal(currentState.blockedPackages)
            ConsentRequest.NONE -> Unit
        }
    }

    private fun loadApps() {
        viewModelScope.launch(dispatchers.io) {
            setState { copy(isLoading = true) }
            try {
                val installed = policies.visibleInternetApplications()
                val saved = policyMutation.withLock { policies.readAppNetRules() }
                val visible = sortApps(
                    installed.map { app ->
                        val rule = saved[app.packageName]
                        VpnAppItem(
                            packageName = app.packageName,
                            label = app.label,
                            isSystem = app.systemApp,
                            blockEligible = app.blockEligible,
                            sharedUidPackageCount = app.sharedUidPackageCount,
                            policy = rule?.policy ?: AppNetPolicy.BYPASS,
                            preset = rule?.preset ?: ThrottlePreset.KB64,
                            customBytesPerSecond = rule?.customBytesPerSecond,
                        )
                    },
                )
                setState {
                    copy(
                        isLoading = false,
                        allApps = visible,
                        blockedPackages = saved.values
                            .filter { it.policy == AppNetPolicy.BLOCK }
                            .mapTo(linkedSetOf()) { it.packageName },
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                setState {
                    copy(
                        isLoading = false,
                        statusMessage = context.getString(R.string.vpn_status_apps_load_error),
                    )
                }
            }
        }
    }

    private fun sortApps(items: List<VpnAppItem>): List<VpnAppItem> =
        items.sortedWith(
            compareBy<VpnAppItem> { policySortOrder(it.policy) }
                .thenBy { it.label.lowercase() },
        )

    private fun policySortOrder(policy: AppNetPolicy): Int = when (policy) {
        AppNetPolicy.BLOCK -> 0
        AppNetPolicy.THROTTLE -> 1
        AppNetPolicy.ALLOW -> 2
        AppNetPolicy.BYPASS -> BYPASS_SORT_ORDER
    }

    private fun saveAppPolicy(packageName: String, policy: AppNetPolicy) {
        val app = currentState.allApps.firstOrNull { it.packageName == packageName }
        if (app == null) {
            setState { copy(statusMessage = context.getString(R.string.vpn_status_app_unverified)) }
            return
        }
        if (policy != AppNetPolicy.BYPASS && !app.blockEligible) {
            setState { copy(statusMessage = context.getString(R.string.vpn_status_block_ineligible)) }
            return
        }
        val canHotReload = app.policy != AppNetPolicy.BYPASS && policy != AppNetPolicy.BYPASS
        editPolicies(allowHybridHotReload = canHotReload) {
            val stored = policies.readAppNetRules()[packageName]
            if (policy == AppNetPolicy.BYPASS && stored?.customBytesPerSecond == null) {
                policies.removeRule(packageName)
            } else {
                policies.setRule(
                    AppNetRule(
                        packageName = packageName,
                        policy = policy,
                        preset = stored?.preset ?: ThrottlePreset.KB64,
                        customBytesPerSecond = stored?.customBytesPerSecond,
                    ),
                )
            }
        }
    }

    private fun saveThrottlePreset(packageName: String, preset: ThrottlePreset) {
        val app = currentState.allApps.firstOrNull { it.packageName == packageName } ?: return
        if (!app.blockEligible) {
            setState { copy(statusMessage = context.getString(R.string.vpn_status_block_ineligible)) }
            return
        }
        val canHotReload = app.policy != AppNetPolicy.BYPASS
        editPolicies(allowHybridHotReload = canHotReload) {
            val stored = policies.readAppNetRules()[packageName]
            val custom = stored?.customBytesPerSecond ?: ThrottlePreset.KB64.bytesPerSecond
            policies.setRule(
                AppNetRule(
                    packageName = packageName,
                    policy = AppNetPolicy.THROTTLE,
                    preset = preset,
                    customBytesPerSecond = if (preset == ThrottlePreset.CUSTOM) {
                        custom
                    } else {
                        stored?.customBytesPerSecond
                    },
                ),
            )
        }
    }

    private fun saveCustomRate(packageName: String) {
        val app = currentState.allApps.firstOrNull { it.packageName == packageName } ?: return
        if (!app.blockEligible) {
            setState { copy(statusMessage = context.getString(R.string.vpn_status_block_ineligible)) }
            return
        }
        val draft = currentState.customRateDrafts[packageName]
            ?: (app.customBytesPerSecond ?: DEFAULT_CUSTOM_BYTES).toString()
        val rate = draft.toIntOrNull()
        if (rate == null || rate !in AppNetRule.MIN_CUSTOM_RATE..AppNetRule.MAX_CUSTOM_RATE) {
            setState { copy(statusMessage = context.getString(R.string.vpn_status_custom_rate_range)) }
            return
        }
        val canHotReload = app.policy != AppNetPolicy.BYPASS
        editPolicies(allowHybridHotReload = canHotReload) {
            policies.setRule(
                AppNetRule(
                    packageName = packageName,
                    policy = AppNetPolicy.THROTTLE,
                    preset = ThrottlePreset.CUSTOM,
                    customBytesPerSecond = rate,
                ),
            )
        }
    }

    private fun saveBatch(policy: AppNetPolicy) {
        val shown = currentState.displayedApps
        if (shown.isEmpty()) return
        if (policy != AppNetPolicy.BYPASS && shown.any { !it.blockEligible }) {
            setState { copy(statusMessage = context.getString(R.string.vpn_status_batch_block_canceled)) }
            return
        }
        val selected = shown.mapTo(linkedSetOf()) { it.packageName }
        editPolicies { policies.setPoliciesForPackages(selected, policy) }
    }

    private fun editPolicies(
        allowHybridHotReload: Boolean = false,
        persist: suspend () -> Unit,
    ) {
        viewModelScope.launch(dispatchers.io) {
            policyMutation.withLock {
                val guardMessage = activePolicyLockReason(allowHybridHotReload)
                if (guardMessage != null) {
                    setState { copy(statusMessage = guardMessage) }
                    return@withLock
                }
                setState { copy(savingRules = true) }
                try {
                    persist()
                    val blocked = policies.blockedPackages()
                    LoopbackVpnFirewallService.saveBlocked(context, blocked)
                    val currentStatus = LoopbackVpnFirewallService.status.value
                    if (currentStatus.running) {
                        if (currentStatus.forwardingSupported) {
                            LoopbackVpnFirewallService.reloadHybridPolicies(context)
                        } else {
                            LoopbackVpnFirewallService.startOrUpdate(context, blocked)
                        }
                    }
                    setState {
                        copy(
                            blockedPackages = blocked,
                            statusMessage = context.getString(R.string.vpn_status_rules_saved_certified),
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    setState {
                        copy(statusMessage = context.getString(R.string.vpn_status_rules_apply_error))
                    }
                } finally {
                    setState { copy(savingRules = false) }
                }
            }
        }
    }

    private fun activePolicyLockReason(allowHybridHotReload: Boolean = false): String? = when {
        LoopbackVpnFirewallService.status.value.forwardingSupported && !allowHybridHotReload ->
            context.getString(R.string.vpn_status_stop_hybrid_first)
        LoopbackVpnFirewallService.isTemporary(context) ->
            context.getString(R.string.vpn_status_temp_session_active)
        else -> null
    }

    private fun saveDnsSettings() {
        viewModelScope.launch(dispatchers.io) {
            dnsMutation.withLock {
                val enabled = currentState.dnsEnabled
                val raw = currentState.dnsDomainsDraft
                setState { copy(savingDns = true) }
                try {
                    val suffixes = raw.split('\n', ',', ';')
                        .asSequence().map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .toSet()
                    dns.replace(enabledByUser = enabled, suffixes = suffixes)
                    val hybridRunning = currentState.vpnActive && currentState.forwardingAvailable
                    if (hybridRunning) {
                        LoopbackVpnFirewallService.reloadHybridDns(context)
                    }
                    val activeFilter = enabled && suffixes.isNotEmpty()
                    val messageRes = if (hybridRunning && activeFilter) {
                        R.string.vpn_status_dns_saved_active
                    } else {
                        R.string.vpn_status_dns_saved_certified
                    }
                    setState {
                        copy(
                            savingDns = false,
                            dnsDirty = false,
                            dnsSavedCount = suffixes.size,
                            dnsStatusMessage = context.getString(messageRes),
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    setState {
                        copy(
                            savingDns = false,
                            dnsStatusMessage = context.getString(R.string.vpn_status_dns_save_error),
                        )
                    }
                }
            }
        }
    }

    private fun requestHybridVpn() {
        pendingConsent = ConsentRequest.NONE
        val certified = refreshHybridCertification()
        if (!certified) {
            degradeThrottleAndFallbackOrNotify()
            return
        }
        if (currentState.vpnActive || currentState.isGameSessionActive ||
            LoopbackVpnFirewallService.isTemporary(context)
        ) {
            setState { copy(statusMessage = context.getString(R.string.vpn_status_hybrid_stop_previous)) }
            return
        }
        refreshClashStatus()?.let { warning ->
            setState { copy(statusMessage = warning) }
            return
        }
        if (VpnService.prepare(context) != null) {
            pendingConsent = ConsentRequest.HYBRID
            emitEffect(VpnContract.Effect.RequestVpnPermission)
        } else {
            startHybridVpnInternal()
        }
    }

    private fun startHybridVpnInternal() {
        if (isHybridStartBlocked()) {
            setState { copy(statusMessage = context.getString(R.string.vpn_status_hybrid_preconditions)) }
            return
        }
        viewModelScope.launch(dispatchers.io) {
            policyMutation.withLock {
                try {
                    policies.pruneOrphanedRules()
                    val rules = policies.readAppNetRules()
                    require(
                        rules.values.any {
                            it.policy == AppNetPolicy.BLOCK ||
                                it.policy == AppNetPolicy.THROTTLE ||
                                it.policy == AppNetPolicy.ALLOW
                        },
                    ) { context.getString(R.string.vpn_status_hybrid_no_rules) }
                    LoopbackVpnFirewallService.startHybridWhenValidated(context)
                    setState { copy(statusMessage = context.getString(R.string.vpn_status_hybrid_requested)) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    setState {
                        copy(
                            statusMessage = error.message
                                ?: context.getString(R.string.vpn_status_hybrid_start_failed),
                        )
                    }
                }
            }
        }
    }

    private fun degradeThrottleAndFallbackOrNotify() {
        val blocked = currentState.blockedPackages
        if (blocked.isEmpty()) {
            setState { copy(statusMessage = context.getString(R.string.vpn_status_hybrid_pending_gate)) }
            return
        }
        refreshClashStatus()?.let { warning ->
            setState { copy(statusMessage = warning) }
            return
        }
        setState { copy(statusMessage = context.getString(R.string.vpn_status_hybrid_degraded_block_only)) }
        if (VpnService.prepare(context) != null) {
            pendingConsent = ConsentRequest.BLOCK
            emitEffect(VpnContract.Effect.RequestVpnPermission)
        } else {
            startVpnInternal(blocked)
        }
    }

    private fun isHybridStartBlocked(): Boolean =
        !refreshHybridCertification() ||
            VpnService.prepare(context) != null ||
            currentState.vpnActive ||
            LoopbackVpnFirewallService.isTemporary(context)

    private fun requestStop() {
        pendingConsent = ConsentRequest.NONE
        setState { copy(statusMessage = context.getString(R.string.vpn_status_stopping)) }
        viewModelScope.launch(dispatchers.io) {
            val confirmed = LoopbackVpnFirewallService.stopAndAwait(context)
            if (!confirmed) {
                setState { copy(statusMessage = context.getString(R.string.vpn_status_stop_unconfirmed)) }
            } else if (!LoopbackVpnFirewallService.status.value.running) {
                setState { copy(statusMessage = context.getString(R.string.vpn_status_stopped)) }
                refreshClashStatus()
            }
        }
    }

    private fun toggleVpn(enable: Boolean) {
        pendingConsent = ConsentRequest.NONE
        if (!enable) {
            requestStop()
            return
        }
        refreshClashStatus()?.let { warning ->
            setState { copy(statusMessage = warning) }
            return
        }
        val state = currentState
        val needHybrid = state.requiresHybridTransport ||
            (state.hasAnyHybridRule && state.dnsEnabled && state.dnsSavedCount > 0)
        if (needHybrid) {
            requestHybridVpn()
            return
        }
        if (state.blockedPackages.isEmpty()) {
            setState { copy(statusMessage = context.getString(R.string.vpn_select_apps_first)) }
            return
        }
        if (VpnService.prepare(context) != null) {
            pendingConsent = ConsentRequest.BLOCK
            emitEffect(VpnContract.Effect.RequestVpnPermission)
        } else {
            startVpnInternal(state.blockedPackages)
        }
    }

    private fun startVpnInternal(blocked: Set<String>) {
        if (VpnService.prepare(context) != null) {
            setState { copy(statusMessage = context.getString(R.string.vpn_status_android_unauthorized)) }
            return
        }
        viewModelScope.launch(dispatchers.io) {
            try {
                val saved = policies.blockedPackages()
                require(saved.isNotEmpty()) { context.getString(R.string.vpn_status_no_blocked_apps) }
                require(saved == blocked) { context.getString(R.string.vpn_status_list_changed) }
                LoopbackVpnFirewallService.startOrUpdate(context, saved)
                setState { copy(statusMessage = context.getString(R.string.vpn_status_block_requested)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                setState { copy(statusMessage = context.getString(R.string.vpn_status_block_start_failed)) }
            }
        }
    }

    private companion object {
        const val MAX_DNS_DRAFT_CHARS = 16_384
        const val MAX_CUSTOM_DIGITS = 12
        const val DEFAULT_CUSTOM_BYTES = 65_536
        const val BYPASS_SORT_ORDER = 3
    }
}
