package com.thapp.gamebooster.engines.resource

enum class GamingResourceMode {
    IDLE,
    GAMING,
    EMERGENCY;

    val isGaming: Boolean
        get() = this == GAMING || this == EMERGENCY
}

data class ResourceEfficiencyState(
    val mode: GamingResourceMode,
    val snapshotIntervalMillis: Long,
    val backgroundWorkAllowed: Boolean,
    val overlayUpdateIntervalMillis: Long,
    val reason: String,
    val changedAtMillis: Long,
)
