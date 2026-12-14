package com.thapp.gamebooster.ui.boost

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.monitor.overlay.OverlayPermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.thapp.gamebooster.presentation.catalog.catalogText
import com.thapp.gamebooster.ui.profiles.DEFAULT_PROFILE_PACKAGE_NAME
import com.thapp.gamebooster.ui.games.InstalledGame
import com.thapp.gamebooster.ui.games.GamesViewModel
import com.thapp.gamebooster.ui.boost.catalog.ActionLevelFilter
import com.thapp.gamebooster.ui.boost.catalog.BoostActionCatalog
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.layout.AdaptivePair
import com.thapp.gamebooster.ui.design.layout.GbFeed
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbMetricTile
import com.thapp.gamebooster.ui.design.layout.ScreenHeading
import com.thapp.gamebooster.ui.design.layout.fullItem
import com.thapp.gamebooster.ui.overlay.OverlayControlCard
import com.thapp.gamebooster.ui.theme.CyberSurface
import com.thapp.gamebooster.ui.theme.TextSecondary
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

private const val SEARCH_DEBOUNCE_MS = 200L

@Immutable
data class BoostNavigation(
    val onOpenGames: () -> Unit = {},
    val onOpenVpn: () -> Unit = {},
    val onOpenProfiles: () -> Unit = {},
    val onOpenPermissions: () -> Unit = {},
    val onOpenVip: () -> Unit = {},
    val onOpenDiagnostics: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onOpenAdbWireless: () -> Unit = {},
    val onOpenMonitoring: () -> Unit = {},
    val onSelectGame: (InstalledGame) -> Unit = {},
)

@Immutable
data class BoostScreenOptions(
    val navigation: BoostNavigation = BoostNavigation(),
    val monitoring: Boolean = false,
    val openCatalogByDefault: Boolean = false,
    val gamesLoading: Boolean = false,
)

@Composable
@Suppress("FunctionNaming")
fun BoostRoute(
    navigation: BoostNavigation = BoostNavigation(),
    monitoring: Boolean = false,
    openCatalogByDefault: Boolean = false,
    viewModel: BoostViewModel = hiltViewModel(),
    gamesViewModel: GamesViewModel? = null,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val gamesState = gamesViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val onIntent = remember(viewModel) { viewModel::onIntent }
    val gamesLoading = gamesState?.isLoading == true
    val screenOptions = remember(navigation, monitoring, openCatalogByDefault, gamesLoading, gamesViewModel) {
        BoostScreenOptions(
            navigation.copy(
                onSelectGame = { game ->
                    scope.launch { gamesViewModel?.selectForBoost(game.packageName, game.label) }
                },
            ),
            monitoring,
            openCatalogByDefault,
            gamesLoading = gamesLoading,
        )
    }
    LaunchedEffect(viewModel) {
        viewModel.uiEffect.collect { effect ->
            when (effect) {
                BoostContract.Effect.OpenOverlayPermission -> OverlayPermissionHelper.openPermissionSettings(context)
            }
        }
    }
    BoostScreen(
        state = state,
        liveMetrics = viewModel.liveMetrics,
        games = gamesState?.displayedGames.orEmpty(),
        onIntent = onIntent,
        options = screenOptions,
    )
}

@Composable

@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
fun BoostScreen(
    state: BoostContract.State,
    liveMetrics: StateFlow<BoostContract.LiveMetrics>,
    onIntent: (BoostContract.Intent) -> Unit,
    games: List<InstalledGame> = emptyList(),
    options: BoostScreenOptions = BoostScreenOptions(),
) {
    val navigation = options.navigation
    val monitoring = options.monitoring
    var filter by rememberSaveable { mutableStateOf(ActionLevelFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var restoreRequested by rememberSaveable { mutableStateOf(false) }
    var showTools by rememberSaveable { mutableStateOf(options.openCatalogByDefault) }

    if (restoreRequested) {
        RestoreAllDialog({ restoreRequested = false }) {
            restoreRequested = false
            onIntent(BoostContract.Intent.RestoreSnapshotNow)
        }
    }

    val hasGame = state.packageName != DEFAULT_PROFILE_PACKAGE_NAME

    val context = LocalContext.current
    val configuration = LocalConfiguration.current

    val localeTag = configuration.locales.let { if (it.size() > 0) it[0].toLanguageTag() else "" }
    val localizedCatalog by produceState(
        initialValue = BoostActionCatalog.peekCached(localeTag).orEmpty(),
        context,
        localeTag,
    ) {
        if (value.isEmpty()) {
            value = withContext(Dispatchers.Default) {
                BoostActionCatalog.cachedForLocale(localeTag, context::catalogText)
            }
        }
    }

    val screenCatalog = remember(localizedCatalog, monitoring) {
        localizedCatalog.filter {
            it.isSupportedOnDevice && (it.number in monitoringOperations) == monitoring &&
                it.number != OperationId.GLOBAL_RESTORE.legacyNumber
        }
    }
    var searchQuery by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        delay(SEARCH_DEBOUNCE_MS)
        searchQuery = query
    }
    val activatedNumbers = if (filter == ActionLevelFilter.ACTIVATED) state.activatedNumbers else emptySet()
    val actions = remember(screenCatalog, filter, searchQuery, activatedNumbers) {
        BoostActionCatalog.filterActions(filter, searchQuery, screenCatalog, activatedNumbers)
    }

    Column(Modifier.fillMaxSize()) {
        GbFeed(modifier = Modifier.weight(1f), singleColumn = true) {
            if (monitoring) fullItem("heading") {
                ScreenHeading(
                    stringResource(R.string.app_name),
                    stringResource(R.string.workspace_monitoring),
                    stringResource(R.string.workspace_monitoring_hint),
                )
            }
            if (monitoring) {
                fullItem("metrics") { MonitoringMetrics(liveMetrics) }
            }
            if (!monitoring && !options.openCatalogByDefault) homeSections(
                state = state,
                liveMetrics = liveMetrics,
                games = games,
                gamesLoading = options.gamesLoading,
                actions = HomeActions(
                    onIntent = onIntent,
                    openGames = navigation.onOpenGames,
                    openVpn = navigation.onOpenVpn,
                    openAdb = navigation.onOpenAdbWireless,
                    openProfiles = navigation.onOpenProfiles,
                    openPermissions = navigation.onOpenPermissions,
                    openVip = navigation.onOpenVip,
                    selectGame = navigation.onSelectGame,
                    onRestoreSnapshot = { restoreRequested = true },
                ),
            )
            if (options.openCatalogByDefault && !monitoring) fullItem("session") {
                SessionControls(
                    state = state,
                    onIntent = onIntent,
                    navigation = SessionNavigation(
                        onGames = navigation.onOpenGames,
                        onProfiles = navigation.onOpenProfiles,
                        onPermissions = navigation.onOpenPermissions,
                        onVip = navigation.onOpenVip,
                        onOpenAdbWireless = navigation.onOpenAdbWireless,
                    ),
                )
            }
            if (monitoring) {
                fullItem("overlay_control") { OverlayControlCard() }
                fullItem("monitor_settings") {
                    GbButton(
                        stringResource(R.string.workspace_preferences),
                        navigation.onOpenSettings,
                        kind = GbButtonKind.Secondary,
                    )
                }
            } else {
                if (!options.openCatalogByDefault) fullItem("tool_toggle") {
                    GbPanel {
                        Text(stringResource(R.string.home_advanced_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.home_advanced_hint), color = TextSecondary)
                        GbButton(
                            label = stringResource(
                                if (showTools) R.string.home_advanced_hide else R.string.home_advanced_show,
                            ),
                            onClick = { showTools = !showTools },
                            kind = GbButtonKind.Secondary,
                        )
                    }
                }
                if (showTools) {
                    boostCatalogFilters(
                        query = query,
                        onQueryChanged = { query = it },
                        selectedFilter = filter,
                        onFilterChanged = { filter = it },
                    )
                }
            }
            if (monitoring || showTools) {
                boostCatalogItems(actions, state, hasGame, navigation, onIntent)
            }
            if (monitoring) boostRecentReports(state)
        }

        val hasUnrestoredReport = remember(state.actionReportsByNumber, state.releasedActionNumbers) {
            state.actionReportsByNumber.any { (number, report) ->
                number !in state.releasedActionNumbers && report.wasVerified && report.reversible &&
                    report.restoration?.success != true
            }
        }
        if (state.hasActiveSnapshot || hasUnrestoredReport) {
            Surface(modifier = Modifier.fillMaxWidth(), color = CyberSurface, shadowElevation = 12.dp) {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    GbButton(
                        label = stringResource(R.string.phase3_restore_all_button),
                        onClick = { restoreRequested = true },
                        enabled = !state.isWorking,
                        kind = GbButtonKind.Secondary,
                    )
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun MonitoringMetrics(liveMetrics: StateFlow<BoostContract.LiveMetrics>) {
    val live by liveMetrics.collectAsStateWithLifecycle()
    AdaptivePair(
        {
            GbMetricTile(
                stringResource(R.string.screen_battery_temp_short),
                live.liveTempCelsius?.let { stringResource(R.string.metric_degrees, it) }
                    ?: stringResource(R.string.metric_missing_degrees),
            )
        },
        {
            GbMetricTile(
                stringResource(R.string.screen_free_ram),
                live.liveRamFreeMb?.let { stringResource(R.string.metric_mb, it) }
                    ?: stringResource(R.string.metric_missing_mb),
            )
        },
    )
}

internal val monitoringOperations = setOf(
    OperationId.LECTURA_COMPLETA_DE_SENSORES_TERMICOS.legacyNumber,
    OperationId.METRICAS_EXACTAS_DE_FRAMETIME_JANK_P95_P99.legacyNumber,
    OperationId.LECTURA_REAL_DE_PRIORIDADES_NICE_OOM_SCORE_ADJ.legacyNumber,
    OperationId.CONNECTION_DIAGNOSTIC.legacyNumber,
    OperationId.PERMISSION_DIAGNOSTIC.legacyNumber,
    OperationId.GAME_DIAGNOSTIC.legacyNumber,
    OperationId.THERMAL_DIAGNOSTIC.legacyNumber,
)
