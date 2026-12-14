package com.thapp.gamebooster.ui.boost

import android.content.Intent
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.R
import com.thapp.gamebooster.compat.report.CompatibilityFormatter
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.operation.OperationRegistry
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelState
import com.thapp.gamebooster.ui.profiles.DEFAULT_PROFILE_PACKAGE_NAME
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun BoostViewModel.handleBoostIntent(intent: BoostContract.Intent) {
    if (currentState.isWorking) return

    setState {
        copy(
            isWorking = true,
            workingActionNumber = (intent as? BoostContract.Intent.ExecuteCatalogAction)
                ?.actionNumber,
        )
    }

    val packageName = currentState.packageName
    val gameLabel = currentState.gameLabel
    val generation = coordinator.generation.value

    viewModelScope.launch(Dispatchers.IO) {
        try {
            handleBoostIntent(intent, packageName, gameLabel, generation)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            showBoostIntentError(error)
        } finally {
            setState { copy(isWorking = false, workingActionNumber = null) }
        }
    }
}

private suspend fun BoostViewModel.handleBoostIntent(
    intent: BoostContract.Intent,
    packageName: String,
    gameLabel: String,
    generation: Long,
) {
    when (intent) {
        is BoostContract.Intent.SelectAuthorizationMode ->
            selectAuthorizationMode(intent.mode, generation)

        is BoostContract.Intent.TurnOffAction ->
            turnOffAction(intent.actionNumber, packageName)

        is BoostContract.Intent.ExecuteCatalogAction ->
            executeCatalogAction(intent, packageName, gameLabel, generation)

        BoostContract.Intent.OptimizeGameNow -> optimizeGame(packageName, gameLabel)
        BoostContract.Intent.RestoreSnapshotNow -> restoreWorkspace(generation)

        is BoostContract.Intent.SetFocus,
        is BoostContract.Intent.SetAutoShield,
        BoostContract.Intent.KeepOptimization,
        BoostContract.Intent.RevertOptimization,
        BoostContract.Intent.DismissGuardNotice,
        BoostContract.Intent.ToggleOverlay,
        BoostContract.Intent.CompleteOnboarding -> Unit
    }
}

private suspend fun BoostViewModel.selectAuthorizationMode(
    requested: AuthorizationMode,
    generation: Long,
) {
    if (coordinator.hasPendingRecovery()) {
        val restored = coordinator.finish(generation)
        check(restored && !coordinator.hasPendingRecovery()) {
            context.getString(R.string.home_mode_blocked_pending_recovery)
        }
    }

    val requestedIsShell = requested == AuthorizationMode.SHELL_LEGACY ||
        requested == AuthorizationMode.SHELL_TLS
    if (!requestedIsShell &&
        requested != tuning.selectedMode &&
        adbTunnel.state.value !is AdbTunnelState.Inactive
    ) {
        check(adbTunnel.disconnect()) {
            context.getString(R.string.home_mode_blocked_adb_rollback)
        }
    }

    if (requested == AuthorizationMode.NORMAL) {
        tuning.selectMode(requested)
        authorization.selectMode(requested)
    } else {
        val auth = authorization.authorizeMode(requested)
        val ready = when (requested) {
            AuthorizationMode.NORMAL -> true
            AuthorizationMode.SHELL_LEGACY -> auth.isShellLegacyAvailable
            AuthorizationMode.SHELL_TLS -> auth.isShellTlsAvailable
            AuthorizationMode.ROOT_DIRECT -> auth.isRootAvailable
            AuthorizationMode.UNAVAILABLE -> false
        }

        tuning.selectMode(if (ready) requested else AuthorizationMode.NORMAL)
        setState {
            copy(
                rootReady = auth.isRootAvailable,
                shellReady = auth.isShellAvailable,
            )
        }
        check(ready) {
            context.getString(R.string.message_authorize_the_requested_mode_and_select_it_again_1)
        }
    }

    val formatter = CompatibilityFormatter(context)
    setState {
        copy(
            activeAuthorizationMode = tuning.selectedMode,
            statusMessage = context.getString(
                R.string.message_selected_mode_1_s_2,
                formatter.authorizationMode(tuning.selectedMode),
            ),
        )
    }
}

private suspend fun BoostViewModel.turnOffAction(
    actionNumber: Int,
    packageName: String,
) {
    val currentReport = currentState.actionReportsByNumber[actionNumber]
    val restoredReport = actions.restoreAction(actionNumber, packageName, currentReport)
        ?: error(context.getString(R.string.message_could_not_complete_the_operation_14))

    publishAction(actionNumber, packageName, restoredReport)
}

private suspend fun BoostViewModel.executeCatalogAction(
    intent: BoostContract.Intent.ExecuteCatalogAction,
    packageName: String,
    gameLabel: String,
    generation: Long,
) {
    val actionNumber = intent.actionNumber
    val operation = OperationId.fromLegacyNumber(actionNumber)
    if (operation != OperationId.GLOBAL_RESTORE && operation != null) {
        val descriptor = OperationRegistry.get(operation)
        check(!descriptor.requiresVip || vip.isVipEffectiveAfterRestore()) {
            context.getString(R.string.screen_requires_vip)
        }
        val gameIsInstalled = !descriptor.requiresGame ||
            (packageName != DEFAULT_PROFILE_PACKAGE_NAME &&
                context.packageManager.getLaunchIntentForPackage(packageName) != null)
        check(!descriptor.requiresGame || gameIsInstalled) {
            context.getString(R.string.message_select_an_installed_game_4)
        }
    }

    when (operation) {
        OperationId.GLOBAL_RESTORE -> restoreCatalogAction(actionNumber, packageName, generation)
        OperationId.METRICAS_EXACTAS_DE_FRAMETIME_JANK_P95_P99 ->
            startFrameMetrics(actionNumber, packageName, gameLabel)

        else -> {
            val report = actions.dispatch(
                actionNumber,
                packageName,
                intent.value,
                intent.manualConfirmed,
            )
            publishAction(actionNumber, packageName, report)
        }
    }
}

private suspend fun BoostViewModel.restoreCatalogAction(
    actionNumber: Int,
    packageName: String,
    generation: Long,
) {
    actions.restoreNormalControls()
    val hadPending = coordinator.hasPendingRecovery()
    val finished = coordinator.finish(generation)
    val pending = coordinator.hasPendingRecovery()
    val report = SnapshotRestoreReportFactory.create(
        hadPending,
        finished && !pending,
        coordinator.recoveryMessage.value,
        context::getString,
    ).copy(
        operationId = OperationId.GLOBAL_RESTORE.name,
        verification = if (pending || !finished) {
            VerificationStatus.ROLLBACK_PENDING
        } else if (hadPending) {
            VerificationStatus.APPLIED_VERIFIED
        } else {
            VerificationStatus.NOT_APPLICABLE
        },
    )
    publishAction(actionNumber, packageName, report)
}

private suspend fun BoostViewModel.startFrameMetrics(
    actionNumber: Int,
    packageName: String,
    gameLabel: String,
) {
    check(tuning.selectedMode != AuthorizationMode.NORMAL) {
        context.getString(R.string.message_select_shell_or_root_explicitly_41)
    }
    requireUsage()

    val launch = context.packageManager.getLaunchIntentForPackage(packageName)
        ?: error(context.getString(R.string.message_select_an_installed_game_4))
    coordinator.runSession(packageName, gameLabel) {
        withContext(Dispatchers.Main) {
            context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    val report = OperationReport.notExecuted(
        context.getString(R.string.message_surfaceflinger_metrics_5),
        context.getString(R.string.catalog_surfaceflinger_metrics_81),
        context.getString(R.string.workspace_monitoring_hint),
        verificationStatus = VerificationStatus.APPLIED_VERIFIED,
        operationId = OperationId.METRICAS_EXACTAS_DE_FRAMETIME_JANK_P95_P99.name,
    )
    publishAction(actionNumber, packageName, report)
}

private fun BoostViewModel.showBoostIntentError(error: Exception) {
    setState {
        copy(
            statusMessage = error.message
                ?: context.getString(R.string.message_could_not_complete_the_operation_14),
        )
    }
}
