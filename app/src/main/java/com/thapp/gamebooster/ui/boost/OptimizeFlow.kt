@file:Suppress("LongMethod", "TooGenericExceptionCaught")

package com.thapp.gamebooster.ui.boost

import android.content.Intent
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.operation.OperationMode
import com.thapp.gamebooster.core.operation.OperationRegistry
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.engines.boost.BoostReport
import com.thapp.gamebooster.engines.boost.BoostStep
import com.thapp.gamebooster.engines.session.ProfileGate
import com.thapp.gamebooster.engines.session.ProfileStep
import com.thapp.gamebooster.presentation.catalog.catalogText
import com.thapp.gamebooster.ui.boost.BoostContract.OptimizationStep
import com.thapp.gamebooster.ui.boost.BoostContract.OptimizationUi
import com.thapp.gamebooster.ui.boost.BoostContract.StepOutcome
import com.thapp.gamebooster.ui.boost.BoostContract.StepStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val DISPLAY_OPERATIONS: Set<Int> = setOf(
    OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE,
    OperationId.FORZAR_90HZ_EQUILIBRADO,
    OperationId.FORZAR_60HZ_AHORRO_TERMICO,
    OperationId.GAME_INTERVENTION_DOWNSCALE_0_85_120_FPS,
    OperationId.GAME_INTERVENTION_DOWNSCALE_0_75_90_FPS,
    OperationId.REDUCCION_DE_RESOLUCION_AL_85_SAFE_TEST,
).map { it.legacyNumber }.toSet()

internal suspend fun BoostViewModel.optimizeGame(pkg: String, label: String) {
    val launch = context.packageManager.getLaunchIntentForPackage(pkg)
    if (launch == null) {
        setState {
            copy(statusMessage = context.getString(R.string.message_select_an_installed_game_in_the_games_tab_first_10))
        }
        return
    }
    if (neverOptimize.isExempt(pkg)) {
        setState { copy(statusMessage = context.getString(R.string.home_optimize_never)) }
        return
    }
    setState { copy(optimization = OptimizationUi(running = true)) }
    try {
        coordinator.runSession(pkg, label) {
            val generation = coordinator.generation.value
            val blocked = tuning.prepareProfile()
            val plan = if (blocked == null) tuning.profilePlan(pkg) else emptyList()
            val reports = mutableListOf<OperationReport>()
            if (blocked != null) {
                reports += blocked
                setState {
                    copy(
                        optimization = optimization.copy(
                            steps = listOf(OptimizationStep(0, blocked.action, StepStatus.DONE, blocked.outcome())),
                        ),
                    )
                }
            } else {
                setState {
                    copy(
                        optimization = optimization.copy(
                            steps = plan.map { OptimizationStep(it.number, stepTitle(it.number)) },
                        ),
                    )
                }
            }
            plan.forEachIndexed { index, planned ->
                updateStep(index, StepStatus.RUNNING, null)
                val report = runStep(planned, pkg)
                publishAction(planned.number, pkg, report)
                reports += report
                updateStep(index, StepStatus.DONE, report.outcome())
            }
            val notes = gameExtras.prepareForGame(pkg)
            val boostReport = BoostReport(pkg, label, reports.map { it.toBoostStep() })
            setState {
                copy(optimization = optimization.copy(running = false, report = boostReport, notes = notes))
            }
            val displayChanged = plan.zip(reports.takeLast(plan.size)).any { (planned, report) ->
                planned.number in DISPLAY_OPERATIONS && report.outcome() == StepOutcome.APPLIED
            }
            if (displayChanged) {
                postOptimizeGuard.begin(
                    actionId = "optimize:$pkg",
                    actionLabel = label,
                    onRollback = { rollbackOptimization(generation) },
                )
            }
            withContext(Dispatchers.Main) { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    } finally {
        setState { copy(optimization = optimization.copy(running = false)) }
    }
}

private suspend fun BoostViewModel.runStep(planned: ProfileStep, pkg: String): OperationReport {
    val id = requireNotNull(OperationId.fromLegacyNumber(planned.number))
    val descriptor = OperationRegistry.get(id)
    val title = context.catalogText(descriptor.advertisedTitle)
    val mechanism = context.catalogText(descriptor.advertisedMechanism)
    val gate = planned.gate
    if (gate != null) {
        return OperationReport.notExecuted(
            title,
            mechanism,
            context.getString(
                if (gate == ProfileGate.VIP) R.string.home_step_reason_vip else R.string.home_step_reason_privilege,
            ),
            authorizationRequirement = when (id.requiredMode) {
                OperationMode.NORMAL -> OperationReport.AuthorizationRequirement.NORMAL
                OperationMode.SHELL -> OperationReport.AuthorizationRequirement.SHELL
                OperationMode.ROOT -> OperationReport.AuthorizationRequirement.ROOT
            },
            verificationStatus = if (gate == ProfileGate.VIP) {
                VerificationStatus.REQUIRES_VIP
            } else {
                VerificationStatus.REQUIRES_SHELL
            },
            operationId = id.name,
        )
    }
    return try {
        actions.dispatch(planned.number, pkg, planned.value)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        OperationReport.notExecuted(
            title,
            mechanism,
            error.message ?: context.getString(R.string.message_could_not_complete_the_operation_14),
            verificationStatus = VerificationStatus.FAILED,
            operationId = id.name,
        )
    }
}

private fun BoostViewModel.stepTitle(number: Int): String {
    val id = requireNotNull(OperationId.fromLegacyNumber(number))
    return context.catalogText(OperationRegistry.get(id).displayTitle)
}

private fun BoostViewModel.updateStep(index: Int, status: StepStatus, outcome: StepOutcome?) = setState {
    copy(
        optimization = optimization.copy(
            steps = optimization.steps.mapIndexed { position, step ->
                if (position == index) step.copy(status = status, outcome = outcome) else step
            },
        ),
    )
}

private suspend fun BoostViewModel.rollbackOptimization(generation: Long): String {
    actions.restoreNormalControls()
    val finished = coordinator.finish(generation)
    return if (finished && !coordinator.hasPendingRecovery()) {
        context.getString(R.string.home_guard_restored)
    } else {
        coordinator.recoveryMessage.value
    }
}

private fun OperationReport.outcome(): StepOutcome = when {
    verification == VerificationStatus.REQUIRES_VIP -> StepOutcome.NEEDS_VIP
    verification == VerificationStatus.REQUIRES_SHELL || verification == VerificationStatus.REQUIRES_ROOT ->
        StepOutcome.NEEDS_PRIVILEGE
    execution == OperationReport.ExecutionOutcome.APPLIED && error == null -> StepOutcome.APPLIED
    execution == OperationReport.ExecutionOutcome.FAILED || execution == OperationReport.ExecutionOutcome.PARTIAL ||
        error != null || verification.isFailureOrDenied -> StepOutcome.FAILED
    else -> StepOutcome.NOT_SUPPORTED
}

private fun OperationReport.toBoostStep(): BoostStep = BoostStep(
    action = action,
    method = method,
    authorizationRequirement = authorizationRequirement.name,
    compatibilityStatus = compatibility.name,
    executionResult = when (execution) {
        OperationReport.ExecutionOutcome.APPLIED -> BoostStep.ExecutionResult.APPLIED
        OperationReport.ExecutionOutcome.FAILED, OperationReport.ExecutionOutcome.PARTIAL ->
            BoostStep.ExecutionResult.FAILED
        OperationReport.ExecutionOutcome.NOT_EXECUTED -> BoostStep.ExecutionResult.NOT_EXECUTED
    },
    verificationResult = when {
        wasVerified -> BoostStep.VerificationResult.VERIFIED
        verification.isFailureOrDenied -> BoostStep.VerificationResult.FAILED
        execution == OperationReport.ExecutionOutcome.APPLIED -> BoostStep.VerificationResult.NOT_VERIFIED
        else -> BoostStep.VerificationResult.NOT_APPLICABLE
    },
    previousState = previousState.orEmpty(),
    newState = newState,
    reversible = reversible,
    restorationResult = restoration?.details,
)
