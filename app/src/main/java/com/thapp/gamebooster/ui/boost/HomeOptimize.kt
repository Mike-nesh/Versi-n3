@file:Suppress("MagicNumber", "MatchingDeclarationName")

package com.thapp.gamebooster.ui.boost

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.engines.guard.PostOptimizeGuardState
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterBlue
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.BoosterPurple
import com.thapp.gamebooster.ui.theme.BoosterRed
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.ModeNormalGreen
import com.thapp.gamebooster.ui.theme.ModeRootRed
import com.thapp.gamebooster.ui.theme.TextSecondary
import kotlinx.coroutines.delay

@Suppress("LongParameterList")
internal class OptimizeActions(
    val onIntent: (BoostContract.Intent) -> Unit,
    val onChooseGame: () -> Unit,
    val onOpenProfiles: () -> Unit,
    val onOpenAdb: () -> Unit,
    val onOpenVip: () -> Unit,
    val onRestoreSnapshot: () -> Unit,
)

@Composable
@Suppress("FunctionNaming", "LongMethod")
internal fun OptimizeCard(state: BoostContract.State, hasGame: Boolean, actions: OptimizeActions) {
    val optimization = state.optimization
    val (modeLabelRes, modeColor) = optimizeModeBadge(state.activeAuthorizationMode)
    GbPanel(accent = BoosterPurple) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpacingSmall),
        ) {
            Text(
                stringResource(R.string.home_optimize_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            GbBadge(stringResource(modeLabelRes), modeColor)
        }
        Text(
            if (hasGame) state.gameLabel else stringResource(R.string.home_optimize_choose_hint),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (optimization.running) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = BoosterCyan)
        }
        GbButton(
            stringResource(
                when {
                    optimization.running -> R.string.home_optimizing
                    hasGame -> R.string.home_optimize_now
                    else -> R.string.ui_choose_game
                },
            ),
            { if (hasGame) actions.onIntent(BoostContract.Intent.OptimizeGameNow) else actions.onChooseGame() },
            enabled = !optimization.running && !state.isWorking,
        )
        if (state.hasActiveSnapshot) {
            GbButton(
                stringResource(R.string.phase3_restore_all_button),
                actions.onRestoreSnapshot,
                enabled = !optimization.running && !state.isWorking,
                kind = GbButtonKind.Secondary,
            )
        }
        val report = optimization.report
        optimization.steps.forEachIndexed { index, step ->
            StepRow(step, report?.steps?.getOrNull(index)?.newState)
        }
        if (report != null && !optimization.running) {
            OptimizeResult(optimization, actions)
        }
    }
}

private fun optimizeModeBadge(mode: AuthorizationMode): Pair<Int, androidx.compose.ui.graphics.Color> = when (mode) {
    AuthorizationMode.ROOT_DIRECT -> R.string.diagnostic_root to ModeRootRed
    AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS -> R.string.shell_mode_adb to BoosterBlue
    AuthorizationMode.NORMAL, AuthorizationMode.UNAVAILABLE -> R.string.diagnostic_normal to ModeNormalGreen
}

@Composable
@Suppress("FunctionNaming")
private fun StepRow(step: BoostContract.OptimizationStep, detail: String?) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.SpacingXSmall)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpacingSmall),
        ) {
            Text(step.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            val (label, color) = when {
                step.status == BoostContract.StepStatus.PENDING -> R.string.home_step_pending to TextSecondary
                step.status == BoostContract.StepStatus.RUNNING -> R.string.home_step_running to BoosterCyan
                else -> when (step.outcome) {
                    BoostContract.StepOutcome.APPLIED -> R.string.home_step_applied to BoosterGreen
                    BoostContract.StepOutcome.FAILED -> R.string.home_step_failed to BoosterRed
                    BoostContract.StepOutcome.NEEDS_PRIVILEGE -> R.string.home_step_needs_privilege to BoosterAmber
                    BoostContract.StepOutcome.NEEDS_VIP -> R.string.home_step_needs_vip to BoosterAmber
                    else -> R.string.home_step_not_supported to TextSecondary
                }
            }
            GbBadge(stringResource(label), color)
        }
        if (step.outcome != null && step.outcome != BoostContract.StepOutcome.APPLIED && !detail.isNullOrBlank()) {
            Text(detail, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun OptimizeResult(optimization: BoostContract.OptimizationUi, actions: OptimizeActions) {
    val report = checkNotNull(optimization.report)
    val outcomes = optimization.steps.mapNotNull { it.outcome }
    Text(
        stringResource(
            R.string.home_result_summary,
            report.appliedStepCount,
            report.failedStepCount,
            report.notExecutedStepCount,
        ),
        style = MaterialTheme.typography.titleSmall,
    )
    if (report.steps.isEmpty()) {
        GbNotice(stringResource(R.string.home_result_nothing))
        GbButton(stringResource(R.string.home_result_edit_profile), actions.onOpenProfiles, kind = GbButtonKind.Secondary)
    }
    if (BoostContract.StepOutcome.NEEDS_PRIVILEGE in outcomes) {
        GbNotice(stringResource(R.string.home_result_needs_privilege), kind = GbNoticeKind.Warning)
        GbButton(stringResource(R.string.common_open_adb_assistant), actions.onOpenAdb, kind = GbButtonKind.Secondary)
    }
    if (BoostContract.StepOutcome.NEEDS_VIP in outcomes) {
        GbNotice(stringResource(R.string.home_result_needs_vip), kind = GbNoticeKind.Warning)
        GbButton(stringResource(R.string.home_open_vip), actions.onOpenVip, kind = GbButtonKind.Secondary)
    }
    optimization.notes.forEach {
        Text(it, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
@Suppress("FunctionNaming")
internal fun PostOptimizeGuardCard(guard: PostOptimizeGuardState, onIntent: (BoostContract.Intent) -> Unit) {
    when (guard) {
        is PostOptimizeGuardState.Active -> {
            val remaining by produceState(guard.remainingMillis(System.currentTimeMillis()), guard.ticketId) {
                while (true) {
                    value = guard.remainingMillis(System.currentTimeMillis())
                    delay(1000)
                }
            }
            val seconds = remaining / 1000
            GbPanel(accent = BoosterAmber) {
                Text(stringResource(R.string.home_guard_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.home_guard_body, seconds / 60, seconds % 60),
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dimens.SpacingSmall)) {
                    GbButton(
                        stringResource(R.string.home_guard_keep),
                        { onIntent(BoostContract.Intent.KeepOptimization) },
                        Modifier.weight(1f),
                    )
                    GbButton(
                        stringResource(R.string.home_guard_revert),
                        { onIntent(BoostContract.Intent.RevertOptimization) },
                        Modifier.weight(1f),
                        kind = GbButtonKind.Secondary,
                    )
                }
            }
        }
        is PostOptimizeGuardState.RollbackExecuted -> GbPanel(accent = BoosterAmber) {
            val time = android.text.format.DateFormat.getTimeFormat(androidx.compose.ui.platform.LocalContext.current)
                .format(java.util.Date(guard.executedAtMillis))
            Text(
                stringResource(R.string.home_guard_reverted) + " · " + time,
                style = MaterialTheme.typography.bodyMedium,
            )
            GbButton(
                stringResource(R.string.home_dismiss),
                { onIntent(BoostContract.Intent.DismissGuardNotice) },
                Modifier.padding(top = Dimens.SpacingXSmall),
                kind = GbButtonKind.Secondary,
            )
        }
        PostOptimizeGuardState.Idle, is PostOptimizeGuardState.Confirmed -> Unit
    }
}
