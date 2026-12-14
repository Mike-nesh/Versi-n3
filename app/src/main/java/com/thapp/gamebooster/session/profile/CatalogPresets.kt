package com.thapp.gamebooster.session.profile

object CatalogPresets {

    private const val FPS_MINIMUM = 30
    private const val FPS_ECONOMY = 45
    private const val FPS_STANDARD = 60
    private const val FPS_HIGH = 90
    private const val FPS_ULTRA = 120
    private const val THERMAL_LEVEL_REDUCE_FPS = 2

    fun configureCatalogPreset(
        profile: GameProfile, choice: String, maximumHz: Int, thermalStatus: Int?, unknownPreset: () -> String
    ): GameProfile {
        val normalized = choice.trim().lowercase()
        val desiredFps = when (normalized) {
            "competitivo", "shooter" -> maximumHz.coerceAtLeast(FPS_STANDARD)
            "equilibrado", "moba", "battle royale", "carreras" -> FPS_STANDARD
            "ahorro" -> if (maximumHz >= FPS_ECONOMY) FPS_ECONOMY else FPS_MINIMUM
            "temperatura" -> if (thermalStatus == null ||
                thermalStatus >= THERMAL_LEVEL_REDUCE_FPS) FPS_MINIMUM else FPS_STANDARD
            else -> error(unknownPreset())
        }
        val fps = listOf(FPS_MINIMUM, FPS_ECONOMY, FPS_STANDARD, FPS_HIGH,
            FPS_ULTRA).lastOrNull { it <= desiredFps && it <= maximumHz } ?: FPS_MINIMUM
        val resolution = when (normalized) {
            "competitivo" -> "100%"
            "equilibrado", "shooter", "battle royale" -> "85%"
            "ahorro", "temperatura" -> "75%"
            else -> "85%"
        }
        val mode = when (normalized) {
            "ahorro", "temperatura" -> GameProfile.GameMode.BATTERY
            else -> GameProfile.GameMode.PERFORMANCE
        }
        return profile.copy(
            targetFps = fps,
            preferredRefreshRateHz = null,
            preferredResolution = resolution,
            gameMode = mode,
            doNotDisturbEnabled = normalized in setOf("competitivo", "shooter", "battle royale"),
            thermalMode = if (normalized == "competitivo") GameProfile.ThermalMode.PERFORMANCE else GameProfile
                .ThermalMode.BALANCED,
        )
    }
}
