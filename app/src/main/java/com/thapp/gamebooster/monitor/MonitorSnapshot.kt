package com.thapp.gamebooster.monitor

import com.thapp.gamebooster.engines.thermal.ThermalStatusLevel
import com.thapp.gamebooster.infrastructure.system_apis.NetworkRouteSnapshot
import com.thapp.gamebooster.infrastructure.telemetry.HardwareTelemetrySnapshot

data class MonitorSnapshot(
    val frameRate: FrameRateSnapshot?,
    val battery: BatterySnapshot?,
    val memory: MemorySnapshot?,
    val capturedAtMillis: Long,
    val networkProbe: NetworkOverlaySnapshot? = null,
    val hardware: HardwareTelemetrySnapshot? = null,
    val networkRoute: NetworkRouteSnapshot? = null,
    val thermalAlert: ThermalStatusLevel? = null,
)
