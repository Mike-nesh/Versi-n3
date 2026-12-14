package com.thapp.gamebooster.monitor.overlay

import kotlinx.coroutines.flow.conflate
import com.thapp.gamebooster.engines.thermal.ThermalStatusLevel
import com.thapp.gamebooster.R

import android.app.Service
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.mutableStatus
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.Status

internal fun OverlayService.restartUpdates() {
    stopUpdates()
    if (currentConfig.showFps) systemMonitor.startFrameMeasurement() else systemMonitor.stopFrameMeasurement()
    val interval = currentConfig.updateIntervalMillis
        .coerceIn(
            OverlayConfig.MIN_UPDATE_INTERVAL_MILLIS,
            OverlayConfig.MAX_UPDATE_INTERVAL_MILLIS,
        )

    updateJob = serviceScope.launch(Dispatchers.Main) {
        try {
            var network: com.thapp.gamebooster.monitor.NetworkOverlaySnapshot? = null
            var lastProbe = 0L
            var thermal = thermalEngine.readThermalStatus()
            launch { thermalEngine.observeThermalStatus().collect { thermal = it } }
            systemMonitor.observeMonitorSnapshots(interval) { resources.state.value.overlayUpdateIntervalMillis }
                .conflate()
                .collect { captured ->
                    if (!OverlayPermissionHelper.hasOverlayPermission(this@restartUpdates)) {
                        mutableStatus.value = Status(error = getString(R.string
                            .service_message_floating_monitor_permission_was_revoked_16))
                        stopSelfSafely()
                        updateJob?.cancel()
                        return@collect
                    }
                    val offline = captured.networkRoute?.connected == false
                    if (offline) network = null
                    if (!offline && currentConfig.showNetwork &&
                        android.os.SystemClock.elapsedRealtime() - lastProbe >= 15_000L) {
                        lastProbe = android.os.SystemClock.elapsedRealtime()
                        val result = pingMeter.measure("1.1.1.1", attempts = 3, timeoutMillis = 1000, port = 443)
                        val samples = result.samples.filter { it.success }.map { it.roundTripMillis }
                        val variation = if (result.isFullySuccessful) samples.zipWithNext { a, b -> kotlin.math.abs(a - b)
                            .toDouble() }.average() else null
                        network = com.thapp.gamebooster.monitor.NetworkOverlaySnapshot(result.averageMillis,
                            variation, System.currentTimeMillis())
                    }
                    val snapshot = captured.copy(networkProbe = if (currentConfig.showNetwork) network else null)
                    val alert = thermal?.takeIf { it.androidValue >= ThermalStatusLevel.SEVERE.androidValue }
                    val memoryCritical = snapshot.memory?.isLowMemory == true
                    if (alert != null || memoryCritical) {
                        resources.onEmergency(thermal?.let { getString(it.labelRes) }.orEmpty(), alert != null,
                            memoryCritical)
                    } else {
                        resources.onEmergencyCleared()
                    }
                    overlayView?.submitSnapshot(snapshot.copy(thermalAlert = alert))
                }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            mutableStatus.value = Status(error = getString(R.string
                .service_message_could_not_update_the_monitor_enable_it_again_1_s_17, error.message.orEmpty()))
            stopSelfSafely()
        }
    }
}

internal fun OverlayService.stopUpdates() {
    updateJob?.cancel()
    updateJob = null
}

internal fun OverlayService.stopSelfSafely() {
    stopUpdates()
    removeOverlay()
    mutableStatus.value = mutableStatus.value.copy(running = false, starting = false)
    stopForeground(Service.STOP_FOREGROUND_REMOVE)
    stopSelf()
}
