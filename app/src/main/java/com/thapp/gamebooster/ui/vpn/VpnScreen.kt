package com.thapp.gamebooster.ui.vpn

import com.thapp.gamebooster.ui.navigation.Destination
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbChip
import android.app.Activity
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import com.thapp.gamebooster.ui.design.visual.GbBackground
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.layout.GbFeed
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.layout.LocalDeviceProfile
import com.thapp.gamebooster.ui.permissions.OemBackgroundGuide
import com.thapp.gamebooster.ui.design.layout.ScreenHeading
import com.thapp.gamebooster.ui.design.layout.fullItem
import com.thapp.gamebooster.ui.design.layout.rememberDeviceProfile
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.TextSecondary

internal enum class PendingVpnDisclosure { MASTER, HYBRID }

@Composable
@Suppress("FunctionNaming")
fun VpnRoute(
    onNavigate: (Destination) -> Unit,
    viewModel: VpnViewModel = hiltViewModel(),
) {
    val onOpenAdbWireless: () -> Unit = { onNavigate(Destination.ADB) }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val vpnLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            viewModel.onIntent(VpnContract.Intent.OnVpnPermissionGranted)
        } else {
            viewModel.onIntent(VpnContract.Intent.OnVpnPermissionDenied)
        }
    }

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.onIntent(VpnContract.Intent.RefreshClashStatus)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(viewModel) {
        viewModel.uiEffect.collect { effect ->
            when (effect) {
                VpnContract.Effect.RequestVpnPermission -> {
                    val prepare = VpnService.prepare(context)
                    if (prepare != null) vpnLauncher.launch(prepare)
                    else viewModel.onIntent(VpnContract.Intent.OnVpnPermissionGranted)
                }
            }
        }
    }

    VpnScreen(
        state = state,
        liveTraffic = viewModel.liveTraffic,
        onIntent = viewModel::onIntent,
        onOpenAdbWireless = onOpenAdbWireless,
    )
}

@Composable
@Suppress("FunctionNaming", "LongMethod")
fun VpnScreen(
    state: VpnContract.State,
    onIntent: (VpnContract.Intent) -> Unit,
    onOpenAdbWireless: () -> Unit = {},
    liveTraffic: StateFlow<VpnContract.LiveTraffic> = MutableStateFlow(VpnContract.LiveTraffic()),
) {
    val context = LocalContext.current
    val profile = rememberDeviceProfile()
    val heroColor = if (state.vpnActive) BoosterGreen else profile.brand.accent
    var ruleFilter by rememberSaveable { mutableStateOf(VpnRuleFilter.ALL) }
    var showClearBlocksConfirmation by remember { mutableStateOf(false) }
    var pendingDisclosure by remember { mutableStateOf<PendingVpnDisclosure?>(null) }

    val (userCount, systemCount) = remember(state.allApps) {
        val users = state.allApps.count { !it.isSystem }
        users to (state.allApps.size - users)
    }
    var section by rememberSaveable { mutableStateOf(0) }
    var displayedApps by remember { mutableStateOf(emptyList<VpnAppItem>()) }
    var debouncedQuery by remember { mutableStateOf(state.searchQuery) }
    LaunchedEffect(state.searchQuery) {
        if (state.searchQuery.isNotEmpty()) delay(150L)
        debouncedQuery = state.searchQuery
    }
    var filteringApps by remember { mutableStateOf(state.allApps.isEmpty()) }
    LaunchedEffect(state.allApps, state.selectedTab, debouncedQuery, ruleFilter) {
        displayedApps = withContext(Dispatchers.Default) {
            filterFirewallApps(
                state.allApps,
                state.selectedTab,
                debouncedQuery,
                ruleFilter,
            )
        }
        filteringApps = false
    }
    val allVisibleEligible = remember(displayedApps) {
        displayedApps.isNotEmpty() && displayedApps.all { it.blockEligible }
    }
    val editable = !state.savingRules && !state.forwardingAvailable && !filteringApps
    val env = remember(
        editable,
        state.vpnActive,
        state.forwardingAvailable,
        state.bandwidthShapingAvailable,
        state.hybridCertified,
    ) {
        VpnEnvFlags(
            editable = editable,
            vpnActive = state.vpnActive,
            forwardingAvailable = state.forwardingAvailable,
            bandwidthShapingAvailable = state.bandwidthShapingAvailable,
            hybridCertified = state.hybridCertified,
        )
    }

    VpnDialogs(
        pendingDisclosure = pendingDisclosure,
        showClearConfirm = showClearBlocksConfirmation,
        onDismissDisclosure = { pendingDisclosure = null },
        onConfirmDisclosure = { target ->
            pendingDisclosure = null
            when (target) {
                PendingVpnDisclosure.MASTER -> onIntent(VpnContract.Intent.ToggleMasterVpn(true))
                PendingVpnDisclosure.HYBRID -> onIntent(VpnContract.Intent.StartHybridVpn)
            }
        },
        onDismissClear = { showClearBlocksConfirmation = false },
        onConfirmClear = {
            showClearBlocksConfirmation = false
            onIntent(VpnContract.Intent.ClearAllBlocks)
        },
    )

    CompositionLocalProvider(LocalDeviceProfile provides profile) {
        GbBackground(accent = heroColor) {
            GbFeed(minCardWidth = 340.dp) {
                fullItem("heading") {
                    ScreenHeading(
                        eyebrow = stringResource(R.string.vpn_eyebrow),
                        title = stringResource(R.string.vpn_title),
                        subtitle = stringResource(R.string.vpn_subtitle),
                    )
                }
                fullItem("sections") {
                    GbChoiceRow {
                        listOf(R.string.vpn_section_firewall, R.string.vpn_section_apps, R.string.vpn_section_dns)
                            .forEachIndexed { index, label ->
                                GbChip(
                                    selected = section == index,
                                    onClick = { section = index },
                                    label = { Text(stringResource(label)) },
                                )
                            }
                    }
                }
                if (section == 0) {
                fullItem("hero") {
                    VpnHeroCard(
                        state = state,
                        liveTraffic = liveTraffic,
                        profile = profile,
                        heroColor = heroColor,
                        onToggleVpn = { enabled ->
                            if (enabled) pendingDisclosure = PendingVpnDisclosure.MASTER
                            else onIntent(VpnContract.Intent.ToggleMasterVpn(false))
                        },
                    )
                }
                item("hybrid_activation") {
                    GbPanel(accent = BoosterCyan) {
                        VpnHybridActivation(
                            state = state,
                            liveTraffic = liveTraffic,
                            onIntent = onIntent,
                            onRequestHybridStart = { pendingDisclosure = PendingVpnDisclosure.HYBRID },
                        )
                    }
                }
                if (profile.brand.needsBackgroundGuide) {
                    fullItem("oem_guide") {
                        GbPanel(accent = BoosterAmber) {
                            Text(
                                stringResource(R.string.neo_vpn_oem_title, profile.brand.label),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                stringResource(R.string.neo_vpn_oem_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary,
                            )
                            GbButton(
                                label = stringResource(R.string.neo_vpn_oem_action),
                                onClick = { OemBackgroundGuide.openOemBackgroundSettings(context, profile.brand) },
                                kind = GbButtonKind.Secondary,
                            )
                        }
                    }
                }
                }
                if (section == 2) {
                item("vpn_local_dns") {
                    GbPanel(accent = BoosterCyan) { VpnDnsSettings(state, onIntent) }
                }
                item("system_private_dns") { PrivateDnsPanel(onOpenAdbWireless = onOpenAdbWireless) }
                }
                if (section == 1) {
                fullItem("firewall_apps_toolbar") {
                    VpnAppsToolbar(
                        state = state,
                        userCount = userCount,
                        systemCount = systemCount,
                        displayedCount = displayedApps.size,
                        allVisibleEligible = allVisibleEligible,
                        editable = editable,
                        ruleFilter = ruleFilter,
                        onRuleFilterChange = { ruleFilter = it },
                        onRequestClearAll = { showClearBlocksConfirmation = true },
                        onIntent = onIntent,
                    )
                }
                if (state.isLoading || filteringApps) {
                    fullItem("loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                } else if (displayedApps.isEmpty()) {
                    fullItem("empty_apps") {
                        GbPanel(accent = BoosterAmber) {
                            Text(
                                stringResource(R.string.p6_vpn_no_apps_match),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            GbButton(
                                label = stringResource(R.string.ui_refresh_library),
                                onClick = { onIntent(VpnContract.Intent.RefreshApps) },
                                kind = GbButtonKind.Secondary,
                            )
                        }
                    }
                }
                items(
                    items = displayedApps,
                    key = { it.packageName },
                    contentType = { "vpn_app" },
                ) { app ->
                    VpnAppCard(
                        app = app,
                        env = env,
                        customDraft = state.customRateDrafts[app.packageName],
                        onIntent = onIntent,
                    )
                }
                }
            }
        }
    }
}

