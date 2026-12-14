package com.thapp.gamebooster.infrastructure.normal.actions

import android.content.Context
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.session.reminders.BreakReminderEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NormalSessionActions @Inject constructor(
    @ApplicationContext private val context: Context,
    private val breakReminderEngine: BreakReminderEngine,
) {
    fun executeBreakReminderSchedule(intervalMinutes: Int = 45): OperationReport {
        val safeMinutes = if (intervalMinutes in setOf(0, 30, 45, 60)) intervalMinutes else 45
        val result = breakReminderEngine.configureBreakInterval(safeMinutes)
        return OperationReport(
            action = context.getString(R.string.legacy_message_normal_26_configure_break_reminder_1_s_min_74,
                (safeMinutes).toString()),
            method = context.getString(R.string
                .legacy_message_persistent_setting_and_timer_tied_to_the_session_servic_75),
            authorizationRequirement = OperationReport.AuthorizationRequirement.NORMAL,
            compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
            execution = if (result.saved) OperationReport.ExecutionOutcome.APPLIED else OperationReport
                .ExecutionOutcome.FAILED,
            verification = if (result.saved) VerificationStatus.APPLIED_VERIFIED else VerificationStatus.FAILED,
            previousState = context.getString(R.string.legacy_message_previous_setting_not_included_in_this_report_76),
            newState = result.details,
            reversible = true,
            restoration = null,
            error = null,
        )
    }
}
