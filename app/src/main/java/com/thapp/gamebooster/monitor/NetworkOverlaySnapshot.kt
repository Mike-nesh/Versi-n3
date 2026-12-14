package com.thapp.gamebooster.monitor

data class NetworkOverlaySnapshot(
    val averageMillis: Double?,
    val jitterMillis: Double?,
    val sampledAtMillis: Long,
)
