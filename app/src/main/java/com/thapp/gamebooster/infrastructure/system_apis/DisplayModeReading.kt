package com.thapp.gamebooster.infrastructure.system_apis

data class DisplayModeReading(
    val modeId: Int,
    val widthPixels: Int,
    val heightPixels: Int,
    val refreshRateHz: Float,
    val alternativeRefreshRatesHz: List<Float>,
)
