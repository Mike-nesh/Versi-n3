package com.thapp.gamebooster.ui.boost

import com.thapp.gamebooster.engines.display.DisplayEngine
import com.thapp.gamebooster.core.operation.OperationId
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ads.vip.VipManager
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.mvi.MviViewModel
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.engines.authorization.AuthorizationInteractor
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelOrchestrator
import com.thapp.gamebooster.engines.boost.BoostActionDispatcher
import com.thapp.gamebooster.engines.guard.PostOptimizeGuard
import com.thapp.gamebooster.engines.network.PingMeter
import com.thapp.gamebooster.engines.thermal.ThermalEngine
import com.thapp.gamebooster.engines.thermal.ThermalStatusLevel
import com.thapp.gamebooster.engines.whitelist.NeverOptimizeList
import com.thapp.gamebooster.monitor.overlay.OverlayConfigStore
import com.thapp.gamebooster.monitor.overlay.OverlayPermissionHelper
import com.thapp.gamebooster.monitor.overlay.OverlayService
import com.thapp.gamebooster.session.GameSessionManager
import com.thapp.gamebooster.session.SessionState
import com.thapp.gamebooster.engines.session.SessionTuningEngine
import com.thapp.gamebooster.monitor.SystemMonitor
import com.thapp.gamebooster.session.SessionCoordinator
import com.thapp.gamebooster.session.extras.GameSessionExtras
import com.thapp.gamebooster.session.detection.UsageStatsReader
import com.thapp.gamebooster.ui.profiles.ActiveProfileBus
import com.thapp.gamebooster.ui.settings.AppearancePreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@HiltViewModel
@Suppress("LongParameterList")
class BoostViewModel @Inject constructor(
    @ApplicationContext internal val context: Context,
    internal val coordinator: SessionCoordinator,
    internal val tuning: SessionTuningEngine,
    internal val actions: BoostActionDispatcher,
    internal val authorization: AuthorizationInteractor,
    internal val adbTunnel: AdbTunnelOrchestrator,
    internal val vip: VipManager,
    internal val monitor: SystemMonitor,
    internal val usage: UsageStatsReader,
    internal val gameExtras: GameSessionExtras,
    internal val thermalEngine: ThermalEngine,
    internal val pingMeter: PingMeter,
    internal val postOptimizeGuard: PostOptimizeGuard,
    internal val sessions: GameSessionManager,
    internal val neverOptimize: NeverOptimizeList,
    private val appearancePreferences: AppearancePreferences,
    private val displayEngine: DisplayEngine,
) : MviViewModel<BoostContract.State, BoostContract.Intent, BoostContract.Effect>(BoostContract.State(
    gameLabel = context.getString(R.string.ui_choose_game),
    statusMessage = context.getString(R.string.boost_choose_game_and_mode),
    onboardingCompleted = appearancePreferences.state.value.onboardingCompleted,
    hasOverlayPermission = OverlayPermissionHelper.hasOverlayPermission(context),
    hasUsagePermission = usage.hasUsageAccess(),
)) {
    private val mutableLiveMetrics = MutableStateFlow(BoostContract.LiveMetrics())
    val liveMetrics: StateFlow<BoostContract.LiveMetrics> = mutableLiveMetrics.asStateFlow()

    init {
        setState { copy(autoShieldEnabled = gameExtras.autoShieldEnabled, focusEnabled = gameExtras.focusEnabled) }
        viewModelScope.launch {
            appearancePreferences.state.collectLatest { prefs ->
                setState { copy(onboardingCompleted = prefs.onboardingCompleted) }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            uiSubscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { visible ->
                if (visible) displayEngine.observeRefreshRateInfo().collect { updateRefreshInEffect() }
            }
        }
        viewModelScope.launch {
            postOptimizeGuard.state.collectLatest { guard -> setState { copy(postOptimizeGuard = guard) } }
        }
        viewModelScope.launch {
            OverlayService.status.collectLatest { status -> setState { copy(overlayRunning = status.running) } }
        }
        viewModelScope.launch {
            ActiveProfileBus.selectedProfile.collectLatest { profile ->
                setState {
                    val sameGame = packageName == profile.packageName
                    copy(
                        packageName = profile.packageName,
                        gameLabel = profile.displayName,
                        actionReportsByNumber = if (sameGame) actionReportsByNumber else emptyMap(),
                        activeActionNumbers = if (sameGame) activeActionNumbers else emptySet(),
                        releasedActionNumbers = if (sameGame) releasedActionNumbers else emptySet(),
                        autoProfileEnabled = tuning.autoEnabled(profile.packageName),
                    )
                }
                launch(Dispatchers.IO) { refreshActiveActions() }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            tuning.reports.collectLatest { reports ->
                setState { copy(reports = reports) }
                refreshActiveActions()
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            uiSubscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { visible ->
                if (visible) {
                    var lastAuthRefreshAt = 0L
                    while (isActive) {
                        if (currentState.optimization.running) {
                            delay(PING_INTERVAL_MILLIS)
                            continue
                        }
                        try {
                            val sessionActive = sessions.sessionState.value is SessionState.Active
                            val now = SystemClock.elapsedRealtime()
                            val auth = if (lastAuthRefreshAt == 0L ||
                                (!sessionActive && now - lastAuthRefreshAt >= AUTH_REFRESH_INTERVAL_MILLIS)) {
                                authorization.refresh(
                                    probeRoot = tuning.selectedMode == AuthorizationMode.ROOT_DIRECT,
                                ).also { lastAuthRefreshAt = now }
                            } else {
                                null
                            }
                            val state = vip.refreshFromMemoryClock()
                            monitor.refreshSensors()
                            val sample = monitor.captureSnapshot()
                            val frame = sample.frameRate?.takeIf { it.isReliable }
                            val thermalStatusRes = sample.hardware?.thermalStatus
                                ?.let { ThermalStatusLevel.fromAndroid(it).labelRes }
                            mutableLiveMetrics.update {
                                it.copy(
                                    liveTempCelsius = sample.battery?.temperatureCelsius,
                                    thermalStatusRes = thermalStatusRes,
                                    liveRamFreeMb = sample.memory?.availableBytes?.div(1024L * 1024L),
                                    liveRamUsedPercent = sample.memory?.usedPercent,
                                    liveCpuTempC = sample.hardware?.cpuTemperaturesCelsius?.maxOrNull(),
                                    liveGpuTempC = sample.hardware?.gpuTemperaturesCelsius?.maxOrNull(),
                                    sensorsNeedPrivilege = monitor.sensorsNeedPrivilege(),
                                    liveBatteryPercent = sample.battery?.levelPercent,
                                    batteryCharging = sample.battery?.isCharging == true,
                                    liveFps = frame?.let { kotlin.math.round(it.framesPerSecond).toInt() },
                                    fpsUnavailable = when {
                                        !sessionActive -> BoostContract.FpsUnavailable.NO_GAME
                                        tuning.selectedMode == AuthorizationMode.NORMAL ->
                                            BoostContract.FpsUnavailable.NEEDS_PRIVILEGE
                                        else -> BoostContract.FpsUnavailable.MEASURING
                                    },
                                )
                            }
                            setState {
                                copy(
                                    vipUnlocked = state.isUnlocked,
                                    vipRemainingFormatted = state.remainingFormatted,
                                    rootReady = auth?.isRootAvailable ?: rootReady,
                                    shellReady = auth?.isShellAvailable ?: shellReady,
                                    hasOverlayPermission = OverlayPermissionHelper.hasOverlayPermission(context),
                                    hasUsagePermission = usage.hasUsageAccess(),
                                    activeAuthorizationMode = tuning.selectedMode,
                                    supportedRefreshRates = supportedRefreshRates.ifEmpty {
                                        tuning.supportedRates().map { kotlin.math.round(it).toInt() }.distinct()
                                    },
                                    autoProfileEnabled = tuning.autoEnabled(packageName),
                                )
                            }
                            actions.expireTimedActions()
                            refreshActiveActions()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            mutableLiveMetrics.update {
                                it.copy(
                                    liveTempCelsius = null,
                                    liveRamFreeMb = null,
                                    liveRamUsedPercent = null,
                                    liveCpuTempC = null,
                                    liveGpuTempC = null,
                                    liveFps = null,
                                )
                            }
                            setState {
                                copy(
                                    statusMessage = context.getString(R.string
                                        .message_could_not_update_telemetry_will_retry_1_s_19, error.message),
                                )
                            }
                        }
                        delay(5000)
                    }
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            uiSubscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { visible ->
                while (visible && isActive) {
                    if (!currentState.optimization.running && sessions.sessionState.value !is SessionState.Active) {
                        val result = runCatching {
                            pingMeter.measure(PING_HOST, PING_ATTEMPTS, PING_TIMEOUT_MILLIS, PING_PORT)
                        }.getOrNull()
                        val average = result?.averageMillis?.let { kotlin.math.round(it).toLong() }
                        mutableLiveMetrics.update { it.copy(pingMillis = average, pingFailed = average == null) }
                    }
                    delay(PING_INTERVAL_MILLIS)
                }
            }
        }
    }

    override fun onIntent(intent: BoostContract.Intent) {
        when (intent) {
            is BoostContract.Intent.SetAutoShield -> {
                if (currentState.isWorking) return
                gameExtras.autoShieldEnabled = intent.enabled
                setState { copy(autoShieldEnabled = intent.enabled) }
            }
            is BoostContract.Intent.SetFocus -> {
                if (currentState.isWorking) return
                gameExtras.focusEnabled = intent.enabled
                setState { copy(focusEnabled = intent.enabled) }
            }
            BoostContract.Intent.KeepOptimization -> postOptimizeGuard.confirmPostOptimizeGuard()
            BoostContract.Intent.RevertOptimization -> postOptimizeGuard.revertNow()
            BoostContract.Intent.DismissGuardNotice -> postOptimizeGuard.reset()
            BoostContract.Intent.ToggleOverlay -> toggleOverlay()
            BoostContract.Intent.CompleteOnboarding -> appearancePreferences.completeOnboarding()
            else -> handleBoostIntent(intent)
        }
    }

    private fun toggleOverlay() {
        if (OverlayService.status.value.running) {
            OverlayService.stop(context)
        } else if (!OverlayPermissionHelper.hasOverlayPermission(context)) {
            emitEffect(BoostContract.Effect.OpenOverlayPermission)
        } else {
            OverlayService.start(
                context,
                OverlayConfigStore(context).load().copy(corner = OverlayService.savedCorner(context)),
            )
        }
    }

    internal suspend fun publishAction(number: Int, pkg: String, report: OperationReport) {
        refreshActiveActions()
        setState {
            if (packageName != pkg) {
                this
            } else {
                copy(
                    actionReportsByNumber = actionReportsByNumber + (number to report),
                    releasedActionNumbers = releasedActionNumbers - number,
                    statusMessage = report.newState,
                    reports = listOf(report) + reports.take(19),
                )
            }
        }
    }

    internal suspend fun refreshActiveActions() {
        val active = actions.activeActionNumbers(currentState.packageName)
        val pending = coordinator.hasPendingRecovery()
        setState { withRecovery(active, pending) }
        if (!currentState.isWorking && REFRESH_OPERATION_HZ.keys.none { it in active }) {
            displayEngine.requestRefreshRate(null)
        }
        updateRefreshInEffect()
    }

    private fun updateRefreshInEffect() {
        val requested = displayEngine.requestedRefreshRateHz.value
        val inEffect = REFRESH_OPERATION_HZ.filter { (number, hz) ->
            val custom = number == OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE.legacyNumber
            displayEngine.isRefreshRateActive(if (custom) requested ?: hz else hz)
        }.keys
        setState { copy(refreshNumbersInEffect = inEffect) }
    }

    internal fun requireUsage() {
        check(usage.hasUsageAccess()) {
            context.getString(R.string.message_grant_usage_access_in_permissions_to_detect_when_the_ga_20)
        }
    }

    private companion object {
        val REFRESH_OPERATION_HZ = mapOf(
            OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE.legacyNumber to 120f,
            OperationId.FORZAR_90HZ_EQUILIBRADO.legacyNumber to 90f,
            OperationId.FORZAR_60HZ_AHORRO_TERMICO.legacyNumber to 60f,
        )
        const val PING_HOST = "1.1.1.1"
        const val PING_PORT = 443
        const val PING_ATTEMPTS = 2
        const val PING_TIMEOUT_MILLIS = 1500
        const val PING_INTERVAL_MILLIS = 10_000L
        const val AUTH_REFRESH_INTERVAL_MILLIS = 15_000L
    }
}
