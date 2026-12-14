package com.thapp.gamebooster.domain.models

data class ThermalFrameSample(
    val packageName: String,
    val framesPerSecond: Double,
    val meanFrameMillis: Double,
    val worstFrameMillis: Double,
    val measuredAtMillis: Long,
    val revision: Long = 0L,
)
