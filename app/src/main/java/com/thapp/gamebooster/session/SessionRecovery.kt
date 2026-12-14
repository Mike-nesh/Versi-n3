package com.thapp.gamebooster.session

import com.thapp.gamebooster.engines.session.SessionTuningEngine
import com.thapp.gamebooster.session.extras.GameSessionExtras
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

@Singleton
class SessionRecovery @Inject constructor(
    private val tuning: SessionTuningEngine,
    private val gameExtras: GameSessionExtras,
) {
    suspend fun hasPendingRecovery(): Boolean = try {
        tuning.hasPendingTuningRestore() || gameExtras.hasPendingExtrasRestore()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        true
    }
}
