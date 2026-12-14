package com.thapp.gamebooster.ui.boost

import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.result.VerificationStatus
import kotlinx.coroutines.CancellationException

@Suppress("TooGenericExceptionCaught")
internal suspend fun BoostViewModel.restoreWorkspace(generation: Long) {
    val normalFailure = try {
        actions.restoreNormalControls()
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        error
    }
    val finished = coordinator.finish(generation)
    val pending = normalFailure != null || !finished || coordinator.hasPendingRecovery()
    setState {
        copy(
            statusMessage = if (pending) normalFailure?.message
                ?: coordinator.recoveryMessage.value
            else context.getString(R.string.boost_feature_restored),
            actionReportsByNumber = if (!pending) emptyMap() else actionReportsByNumber.mapValues { (_, report) ->
                report.copy(verification = VerificationStatus.ROLLBACK_PENDING)
            },
            hasActiveSnapshot = pending,
        )
    }
    refreshActiveActions()
}
