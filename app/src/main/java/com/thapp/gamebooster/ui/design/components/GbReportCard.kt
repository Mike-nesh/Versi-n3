package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.result.AppError
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.StatusError
import com.thapp.gamebooster.ui.theme.StatusSuccess
import com.thapp.gamebooster.ui.theme.TextDisabledDark
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary

/** Resultado de una operación: acción, estado verificado, método, antes/después y error. */
@Composable
@Suppress("FunctionNaming")
fun GbReportCard(report: OperationReport, modifier: Modifier = Modifier) {
    GbPanel(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
            Text(report.action, color = TextPrimaryDark, style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(statusLabel(report)),
                style = MaterialTheme.typography.labelLarge,
                color = statusColor(report),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
            ReportLine(stringResource(R.string.ui_action_method_1_s_7a0202, report.method), TextSecondary)
            ReportLine(
                stringResource(R.string.ui_action_execution_1_s_2a1e17, stringResource(outcomeLabel(report))),
                TextSecondary,
            )
            ReportLine(
                stringResource(
                    R.string.ui_action_before_1_s_8ea569,
                    report.previousState ?: stringResource(R.string.screen_no_changes),
                ),
                TextPrimaryDark,
            )
            ReportLine(stringResource(R.string.ui_action_after_1_s_5a11b3, report.newState), TextPrimaryDark)
        }
        report.error?.let { error ->
            Text(errorText(error), style = MaterialTheme.typography.bodyMedium, color = StatusError)
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun ReportLine(text: String, color: Color) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)
}

@Composable
private fun errorText(error: AppError): String {
    if (error !is AppError.InvalidInput) return error.message
    val label = when (error.field) {
        AppError.RangeField.RESOLUTION_SCALE -> R.string.validation_resolution_scale
        AppError.RangeField.DENSITY_DPI -> R.string.validation_density_dpi
        AppError.RangeField.TARGET_FPS -> R.string.validation_target_fps
        AppError.RangeField.ZRAM_MB -> R.string.validation_zram_mb
    }
    return stringResource(label, error.value, error.minimum, error.maximum)
}

private fun statusLabel(report: OperationReport): Int =
    if (report.execution == OperationReport.ExecutionOutcome.NOT_EXECUTED &&
        report.verification == VerificationStatus.VERIFIED
    ) {
        R.string.screen_no_changes
    } else {
        report.verification.labelResource()
    }

private fun outcomeLabel(report: OperationReport): Int = when (report.execution) {
    OperationReport.ExecutionOutcome.NOT_EXECUTED -> R.string.outcome_not_executed
    OperationReport.ExecutionOutcome.APPLIED -> R.string.outcome_applied
    OperationReport.ExecutionOutcome.PARTIAL -> R.string.outcome_partial
    OperationReport.ExecutionOutcome.FAILED -> R.string.outcome_failed
}

private fun statusColor(report: OperationReport): Color = when {
    report.wasVerified -> StatusSuccess
    report.needsUserAttention -> StatusError
    else -> TextDisabledDark
}
