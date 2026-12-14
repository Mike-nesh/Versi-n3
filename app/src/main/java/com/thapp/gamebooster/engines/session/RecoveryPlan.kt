package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.R
import com.thapp.gamebooster.presentation.AppStrings
import kotlinx.coroutines.CancellationException

object RecoveryPlan {
    suspend fun runRecoveryPlan(strings: AppStrings, privileged: suspend () -> TuningOutcome, normal: () ->
        TuningOutcome): TuningOutcome {
        val advanced = try {
            privileged()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            TuningOutcome(false, true, strings.get(R.string.recovery_advanced_failed, error.message))
        }
        val ordinary = try {
            normal()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            TuningOutcome(false, true, strings.get(R.string.recovery_dnd_pending, error.message))
        }
        val ok = advanced.verified && ordinary.verified
        return TuningOutcome(ok, !ok, "${advanced.detail} ${ordinary.detail}")
    }
}
