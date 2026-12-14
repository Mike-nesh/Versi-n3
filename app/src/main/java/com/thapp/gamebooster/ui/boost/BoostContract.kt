package com.thapp.gamebooster.ui.boost

import androidx.annotation.StringRes
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.mvi.UiEffect
import com.thapp.gamebooster.core.mvi.UiIntent
import com.thapp.gamebooster.core.mvi.UiState
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.engines.boost.BoostReport
import com.thapp.gamebooster.engines.guard.PostOptimizeGuardState

object BoostContract {
    enum class FpsUnavailable { NO_GAME, NEEDS_PRIVILEGE, MEASURING }
    enum class StepStatus { PENDING, RUNNING, DONE }
    enum class StepOutcome { APPLIED, FAILED, NEEDS_PRIVILEGE, NEEDS_VIP, NOT_SUPPORTED }

    data class OptimizationStep(
        val number: Int,
        val title: String,
        val status: StepStatus = StepStatus.PENDING,
        val outcome: StepOutcome? = null,
    )

    data class OptimizationUi(
        val running: Boolean = false,
        val steps: List<OptimizationStep> = emptyList(),
        val report: BoostReport? = null,
        val notes: List<String> = emptyList(),
    )

    data class LiveMetrics(
        val liveTempCelsius: Float? = null,
        val liveRamFreeMb: Long? = null,
        val liveRamUsedPercent: Int? = null,
        val liveCpuTempC: Float? = null,
        val liveGpuTempC: Float? = null,
        val sensorsNeedPrivilege: Boolean = false,
        @param:StringRes val thermalStatusRes: Int? = null,
        val liveBatteryPercent: Int? = null,
        val batteryCharging: Boolean = false,
        val liveFps: Int? = null,
        val fpsUnavailable: FpsUnavailable = FpsUnavailable.NO_GAME,
        val pingMillis: Long? = null,
        val pingFailed: Boolean = false,
    )

    data class State(
        val packageName: String = "com.thapp.gamebooster.default",
        val gameLabel: String = "",
        val activeAuthorizationMode: AuthorizationMode = AuthorizationMode.NORMAL,
        val shellReady: Boolean = false,
        val rootReady: Boolean = false,
        val vipUnlocked: Boolean = false,
        val vipRemainingFormatted: String = "",
        val overlayRunning: Boolean = false,
        val hasOverlayPermission: Boolean = false,
        val hasUsagePermission: Boolean = false,
        val onboardingCompleted: Boolean = true,
        val optimization: OptimizationUi = OptimizationUi(),
        val postOptimizeGuard: PostOptimizeGuardState = PostOptimizeGuardState.Idle,
        val supportedRefreshRates: List<Int> = emptyList(),
        val refreshNumbersInEffect: Set<Int> = emptySet(),
        val autoProfileEnabled: Boolean = false,
        val autoShieldEnabled: Boolean = false,
        val focusEnabled: Boolean = false,
        val isWorking: Boolean = false,
        val workingActionNumber: Int? = null,
        val hasActiveSnapshot: Boolean = false,
        val statusMessage: String = "",
        val actionReportsByNumber: Map<Int, OperationReport> = emptyMap(),
        val activeActionNumbers: Set<Int> = emptySet(),
        val releasedActionNumbers: Set<Int> = emptySet(),
        val reports: List<OperationReport> = emptyList(),
    ) : UiState {
        val activatedNumbers: Set<Int>
            get() = activeActionNumbers + actionReportsByNumber
                .filter { (number, report) -> report.isCurrentlyApplied && number !in releasedActionNumbers }
                .keys

        fun withRecovery(active: Set<Int>, pending: Boolean): State {
            val released = if (hasActiveSnapshot && !pending) {
                actionReportsByNumber.keys
            } else {
                activeActionNumbers - active
            }
            return copy(
                activeActionNumbers = active,
                releasedActionNumbers = releasedActionNumbers + released - active,
                hasActiveSnapshot = pending,
            )
        }
    }

    sealed interface Intent : UiIntent {
        data class SelectAuthorizationMode(val mode: AuthorizationMode) : Intent
        data class ExecuteCatalogAction(val actionNumber: Int, val value: String? = null,
            val manualConfirmed: Boolean = false) : Intent
        data class TurnOffAction(val actionNumber: Int) : Intent
        data class SetAutoShield(val enabled: Boolean) : Intent
        data class SetFocus(val enabled: Boolean) : Intent
        data object OptimizeGameNow : Intent
        data object RestoreSnapshotNow : Intent
        data object KeepOptimization : Intent
        data object RevertOptimization : Intent
        data object DismissGuardNotice : Intent
        data object ToggleOverlay : Intent
        data object CompleteOnboarding : Intent
    }
    sealed interface Effect : UiEffect {
        data object OpenOverlayPermission : Effect
    }
}
