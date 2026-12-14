package com.thapp.gamebooster.engines.resource

import com.thapp.gamebooster.R
import com.thapp.gamebooster.presentation.AppStrings

import com.thapp.gamebooster.core.resource.BackgroundWorkGate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Singleton
class ResourceEfficiencyEngine @Inject constructor(private val strings: AppStrings) : BackgroundWorkGate {

    private val mutableState = MutableStateFlow(
        ResourceEfficiencyState(
            mode = GamingResourceMode.IDLE,
            snapshotIntervalMillis = IDLE_SNAPSHOT_INTERVAL_MILLIS,
            backgroundWorkAllowed = true,
            overlayUpdateIntervalMillis = IDLE_OVERLAY_INTERVAL_MILLIS,
            reason = strings.get(R.string.remaining_message_booster_idle_no_active_session_18),
            changedAtMillis = System.currentTimeMillis(),
        ),
    )

    val state: StateFlow<ResourceEfficiencyState> = mutableState.asStateFlow()

    override fun isBackgroundWorkAllowed(): Boolean = state.value.backgroundWorkAllowed

    private var beforeEmergency: ResourceEfficiencyState? = null

    fun onGameSessionStarted(reason: String = strings.get(R.string.remaining_message_game_session_started_19)) {
        mutableState.value = ResourceEfficiencyState(
            mode = GamingResourceMode.GAMING,
            snapshotIntervalMillis = GAMING_SNAPSHOT_INTERVAL_MILLIS,
            backgroundWorkAllowed = false,
            overlayUpdateIntervalMillis = GAMING_OVERLAY_INTERVAL_MILLIS,
            reason = reason,
            changedAtMillis = System.currentTimeMillis(),
        )
    }

    fun onGameSessionEnded(reason: String = strings.get(R.string.remaining_message_game_session_ended_20)) {
        mutableState.value = ResourceEfficiencyState(
            mode = GamingResourceMode.IDLE,
            snapshotIntervalMillis = IDLE_SNAPSHOT_INTERVAL_MILLIS,
            backgroundWorkAllowed = true,
            overlayUpdateIntervalMillis = IDLE_OVERLAY_INTERVAL_MILLIS,
            reason = reason,
            changedAtMillis = System.currentTimeMillis(),
        )
    }

    fun onEmergency(
        reason: String,
        thermalCritical: Boolean,
        memoryCritical: Boolean,
    ) {
        if (mutableState.value.mode != GamingResourceMode.EMERGENCY) beforeEmergency = mutableState.value
        mutableState.value = ResourceEfficiencyState(
            mode = GamingResourceMode.EMERGENCY,
            snapshotIntervalMillis = EMERGENCY_SNAPSHOT_INTERVAL_MILLIS,
            backgroundWorkAllowed = false,
            overlayUpdateIntervalMillis = EMERGENCY_OVERLAY_INTERVAL_MILLIS,
            reason = buildString {
                append(reason)
                if (thermalCritical) append(strings.get(R.string.remaining_message_critical_heat_21))
                if (memoryCritical) append(strings.get(R.string.remaining_message_critical_memory_22))
            },
            changedAtMillis = System.currentTimeMillis(),
        )
    }

    fun onEmergencyCleared() {
        if (mutableState.value.mode != GamingResourceMode.EMERGENCY) return
        beforeEmergency?.let { mutableState.value = it }
    }

    private companion object {
        const val IDLE_SNAPSHOT_INTERVAL_MILLIS = 1000L
        const val GAMING_SNAPSHOT_INTERVAL_MILLIS = 2000L
        const val EMERGENCY_SNAPSHOT_INTERVAL_MILLIS = 5000L

        const val IDLE_OVERLAY_INTERVAL_MILLIS = 1000L
        const val GAMING_OVERLAY_INTERVAL_MILLIS = 1500L
        const val EMERGENCY_OVERLAY_INTERVAL_MILLIS = 3000L
    }
}
