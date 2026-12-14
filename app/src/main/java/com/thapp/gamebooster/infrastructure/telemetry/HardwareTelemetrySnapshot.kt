package com.thapp.gamebooster.infrastructure.telemetry

data class HardwareTelemetrySnapshot(
    val cpuTemperaturesCelsius: List<Float>?,
    val gpuTemperaturesCelsius: List<Float>?,
    val thermalStatus: Int?,
    val thermalHeadroom: Float?,
    val capturedAtMillis: Long,
) {
    val hasMeasurements: Boolean
        get() = cpuTemperaturesCelsius != null ||
            gpuTemperaturesCelsius != null ||
            thermalStatus != null ||
            thermalHeadroom != null
}
