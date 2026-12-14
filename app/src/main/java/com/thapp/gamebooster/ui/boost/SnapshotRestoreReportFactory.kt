package com.thapp.gamebooster.ui.boost

import com.thapp.gamebooster.R

import com.thapp.gamebooster.core.result.AppError
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus

internal object SnapshotRestoreReportFactory {
    fun create(found: Boolean, allRestored: Boolean, summary: String, text: (Int) -> String): OperationReport {
        val verified = found && allRestored
        return OperationReport(
            action = text(R.string.profiles_message_restore_recorded_settings_8),
            method = text(R.string.message_sessioncoordinator_finish_session_journals_and_snapshot_3),
            authorizationRequirement = OperationReport.AuthorizationRequirement.NORMAL,
            compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
            execution = when {
                verified -> OperationReport.ExecutionOutcome.APPLIED
                found -> OperationReport.ExecutionOutcome.PARTIAL
                else -> OperationReport.ExecutionOutcome.NOT_EXECUTED
            },
            verification = when {
                verified -> VerificationStatus.VERIFIED
                found -> VerificationStatus.FAILED
                else -> VerificationStatus.NOT_APPLICABLE
            },
            previousState = if (found) text(R.string.profiles_message_partial_snapshot_recorded_10) else text(R
                .string.profiles_message_no_snapshot_11),
            newState = summary,
            reversible = false,
            restoration = OperationReport.RestorationOutcome(verified, summary),
            error = if (found && !verified) AppError.VerificationFailed(
                message = text(R.string.profiles_message_recovery_incomplete_some_settings_are_still_pending_12),
                expected = text(R.string.profiles_message_all_recorded_settings_restored_13),
                observed = summary,
            ) else null,
        )
    }
}
