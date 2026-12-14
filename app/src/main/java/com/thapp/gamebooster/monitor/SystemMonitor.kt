package com.thapp.gamebooster.monitor

import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.engines.resource.ResourceEfficiencyEngine
import com.thapp.gamebooster.infrastructure.system_apis.MultipathNetworkAdapter
import com.thapp.gamebooster.infrastructure.telemetry.HardwareTelemetryReader
import com.thapp.gamebooster.infrastructure.telemetry.MemorySnapshotReader
import com.thapp.gamebooster.infrastructure.telemetry.TemperatureSensorReader
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

@Singleton
class SystemMonitor @Inject constructor(
    private val gameSurfaceMonitor: GameSurfaceMonitor,
    private val batteryMonitor: BatteryMonitor,
    private val memoryReader: MemorySnapshotReader,
    private val hardwareReader: HardwareTelemetryReader,
    private val routes: MultipathNetworkAdapter,
    private val dispatcherProvider: DispatcherProvider,
    private val resources: ResourceEfficiencyEngine,
    private val sensors: TemperatureSensorReader,
) {
    fun captureSnapshot(nowMillis: Long = System.currentTimeMillis()): MonitorSnapshot =
        MonitorSnapshot(
            frameRate = gameSurfaceMonitor.readFrameRateSnapshot(),
            battery = batteryMonitor.readBatteryState(),
            memory = memoryReader.readMemorySnapshot(),
            capturedAtMillis = nowMillis,
            hardware = hardwareReader.readHardwareTelemetry(),
            networkRoute = routes.readNetworkRoute(),
        )

    suspend fun refreshSensors() = sensors.refresh()

    fun sensorsNeedPrivilege(): Boolean = sensors.needsPrivilege

    fun observeMonitorSnapshots(
        intervalMillis: Long = DEFAULT_INTERVAL_MILLIS,
        pacingMillis: () -> Long = { resources.state.value.snapshotIntervalMillis },
    ): Flow<MonitorSnapshot> {
        val safeInterval = intervalMillis.coerceAtLeast(MIN_INTERVAL_MILLIS)
        return flow {
            while (true) {
                refreshSensors()
                emit(captureSnapshot())
                delay(maxOf(safeInterval, pacingMillis()))
            }
        }.flowOn(dispatcherProvider.io)
    }

    fun startFrameMeasurement() {
        gameSurfaceMonitor.start()
    }

    fun stopFrameMeasurement() {
        gameSurfaceMonitor.stop()
    }

    fun setAdaptiveMeasurement(enabled: Boolean) {
        if (enabled) gameSurfaceMonitor.start("adaptive") else gameSurfaceMonitor.stop("adaptive")
    }

    private companion object {
        const val DEFAULT_INTERVAL_MILLIS = 1000L
        const val MIN_INTERVAL_MILLIS = 250L
    }
}
