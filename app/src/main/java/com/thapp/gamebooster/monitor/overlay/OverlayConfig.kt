package com.thapp.gamebooster.monitor.overlay

enum class OverlayCorner {
    TOP_START,
    TOP_END,
    BOTTOM_START,
    BOTTOM_END,
}

data class OverlayConfig(
    val corner: OverlayCorner,
    val showFps: Boolean,
    val showBattery: Boolean,
    val showMemory: Boolean,
    val updateIntervalMillis: Long,
    val marginDp: Int,
    val paddingDp: Int,
    val textSizeSp: Float,
    val backgroundColorArgb: Int,
    val textColorArgb: Int,
    val showTemperature: Boolean = false,
    val showNetwork: Boolean = false,
) {

    fun sanitized(): OverlayConfig {
        return copy(
            updateIntervalMillis = updateIntervalMillis.coerceIn(
                MIN_UPDATE_INTERVAL_MILLIS,
                MAX_UPDATE_INTERVAL_MILLIS,
            ),
            marginDp = marginDp.coerceIn(MIN_MARGIN_DP, MAX_MARGIN_DP),
            paddingDp = paddingDp.coerceIn(MIN_PADDING_DP, MAX_PADDING_DP),
            textSizeSp = if (textSizeSp.isFinite()) textSizeSp.coerceIn(MIN_TEXT_SP,
                MAX_TEXT_SP) else Default.textSizeSp,
        )
    }

    val hasAnyVisibleField: Boolean
        get() = showFps || showBattery || showMemory || showTemperature || showNetwork

    companion object {

        const val MIN_UPDATE_INTERVAL_MILLIS = 250L
        const val MAX_UPDATE_INTERVAL_MILLIS = 5000L
        const val MIN_MARGIN_DP = 4
        const val MAX_MARGIN_DP = 64
        const val MIN_PADDING_DP = 2
        const val MAX_PADDING_DP = 24
        const val MIN_TEXT_SP = 8f
        const val MAX_TEXT_SP = 24f

        val Default = OverlayConfig(
            corner = OverlayCorner.TOP_START,
            showFps = true,
            showBattery = true,
            showMemory = false,
            updateIntervalMillis = 1000L,
            marginDp = 12,
            paddingDp = 6,
            textSizeSp = 12f,
            backgroundColorArgb = 0xB0000000.toInt(),
            textColorArgb = 0xFFE8EAED.toInt(),
        )
    }
}
