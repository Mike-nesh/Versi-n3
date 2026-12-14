package com.thapp.gamebooster.session.profile

data class GameProfile(
    val packageName: String,
    val displayName: String,
    val targetFps: Int?,
    val preferredRefreshRateHz: Float?,
    val preferredResolution: String?,
    val thermalMode: ThermalMode,
    val preferredDns: String?,
    val doNotDisturbEnabled: Boolean,
    val gameMode: GameMode = GameMode.PERFORMANCE,
) {
    enum class GameMode(val systemValue: Int) { PERFORMANCE(2), BATTERY(3) }

    enum class ThermalMode {
        SYSTEM_DEFAULT,
        BALANCED,
        PERFORMANCE,
    }
}
