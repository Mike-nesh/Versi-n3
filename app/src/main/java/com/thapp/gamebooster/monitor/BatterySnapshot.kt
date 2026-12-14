package com.thapp.gamebooster.monitor

data class BatterySnapshot(
    val levelPercent: Int?,
    val temperatureCelsius: Float?,
    val voltageMilliVolts: Int?,
    val currentMicroAmps: Int?,
    val chargeCounterMicroAmpHours: Int?,
    val isCharging: Boolean,
    val statusLabel: String,
    val capturedAtMillis: Long,
)
