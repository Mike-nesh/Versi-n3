package com.thapp.gamebooster.session.profile

object ProfileDefaults {

    const val MIN_TARGET_FPS = 30
    const val MAX_TARGET_FPS = 240

    fun createDefaultProfile(
        packageName: String,
        displayName: String,
    ): GameProfile {
        return GameProfile(
            packageName = packageName,
            displayName = displayName,
            targetFps = null,
            preferredRefreshRateHz = null,
            preferredResolution = null,
            thermalMode = GameProfile.ThermalMode.BALANCED,
            preferredDns = null,
            doNotDisturbEnabled = false,
        )
    }

    fun isValidTargetFps(
        targetFps: Int?,
    ): Boolean {
        return targetFps == null ||
                targetFps in MIN_TARGET_FPS..MAX_TARGET_FPS
    }
}
