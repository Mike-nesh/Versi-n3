package com.thapp.gamebooster.engines.session
import com.thapp.gamebooster.R

import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus

internal fun SessionTuningEngine.report(action: String, outcome: TuningOutcome, privileged: Boolean) = OperationReport(
    action = action,
    method = context.getString(R.string.session_message_read_persistent_journal_and_readback_97),
    authorizationRequirement = if (!privileged) {
        OperationReport.AuthorizationRequirement.NORMAL
    } else if (channel == AuthorizationMode.ROOT_DIRECT) {
        OperationReport.AuthorizationRequirement.ROOT
    } else {
        OperationReport.AuthorizationRequirement.SHELL
    },
    compatibility = if (outcome.verified) {
        OperationReport.CompatibilityAssessment.SUPPORTED
    } else {
        OperationReport.CompatibilityAssessment.UNVERIFIED
    },
    execution = if (outcome.verified) {
        OperationReport.ExecutionOutcome.APPLIED
    } else if (outcome.pending) {
        OperationReport.ExecutionOutcome.PARTIAL
    } else if (outcome.unsupported) {
        OperationReport.ExecutionOutcome.NOT_EXECUTED
    } else {
        OperationReport.ExecutionOutcome.FAILED
    },
    verification = outcome.verification,
    previousState = outcome.previousState ?: if (outcome.verified || outcome.pending) {
        context.getString(R.string.session_message_see_recorded_recovery_for_the_changes_made_98)
    } else {
        context.getString(R.string.session_message_no_confirmed_change_99)
    },
    newState = listOfNotNull(outcome.newState, outcome.detail).joinToString("\n"),
    reversible = hasPendingTuningRestore(),
    restoration = null,
    error = if (outcome.verification == VerificationStatus.FAILED) com.thapp.gamebooster.core.result.AppError
        .Unknown(outcome.detail) else null,
)

internal fun SessionTuningEngine.publishOperationReport(report: OperationReport) {
    mutableReports.value = listOf(report) + mutableReports.value.take(19)
}
