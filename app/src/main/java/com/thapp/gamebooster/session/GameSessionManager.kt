package com.thapp.gamebooster.session

import com.thapp.gamebooster.R
import com.thapp.gamebooster.presentation.AppStrings

import com.thapp.gamebooster.core.session.GameSessionGate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@Singleton
class GameSessionManager @Inject constructor(private val strings: AppStrings,
    coroutineScope: CoroutineScope) : GameSessionGate {
    private val debouncer = SessionDebouncer(coroutineScope)
    private val state = MutableStateFlow<SessionState>(SessionState.Idle)
    val sessionState = state.asStateFlow()
    private var endEpoch = 0L

    override fun isSessionIdle(): Boolean = sessionState.value is SessionState.Idle

    @Synchronized fun startOrResumeSession(packageName: String, gameLabel: String, nowMillis: Long = System.currentTimeMillis()) {
        val previous = state.value
        ++endEpoch
        debouncer.cancelSessionDebounce()
        val started = when (previous) {
            is SessionState.Active -> previous.startedAtMillis.takeIf { previous.packageName == packageName }
            is SessionState.Ending -> previous.startedAtMillis.takeIf { previous.packageName == packageName }
            else -> null
        } ?: nowMillis
        state.value = SessionState.Active(packageName, gameLabel, started)
    }

    @Synchronized fun scheduleSessionEnd(endReason: String = strings.get(R.string.remaining_message_game_in_background_63)) {
        val active = state.value as? SessionState.Active ?: return
        state.value = SessionState.Ending(active.packageName, active.gameLabel, active.startedAtMillis)
        val ticket = ++endEpoch
        val ending = state.value
        debouncer.schedule { synchronized(this) {
            if (endEpoch == ticket && state.value === ending) state.value = SessionState.Idle
        } }
    }

    @Synchronized fun stopSessionNow(nowMillis: Long = System.currentTimeMillis(), endReason: String = strings.get(R.string.remaining_message_session_ended_64)) {
        ++endEpoch
        debouncer.cancelSessionDebounce()
        state.value = SessionState.Idle
    }
}
