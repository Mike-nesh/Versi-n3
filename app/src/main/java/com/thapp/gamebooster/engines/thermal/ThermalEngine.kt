package com.thapp.gamebooster.engines.thermal

import com.thapp.gamebooster.R

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers

enum class ThermalStatusLevel(val androidValue: Int, @androidx.annotation.StringRes val labelRes: Int) {
    NONE(0, R.string.models_message_no_throttling_66),
    LIGHT(1, R.string.models_message_light_67),
    MODERATE(2, R.string.models_message_moderate_68),
    SEVERE(3, R.string.models_message_severe_69),
    CRITICAL(4, R.string.models_message_critical_70),
    EMERGENCY(5, R.string.models_message_emergency_71),
    SHUTDOWN(6, R.string.models_message_shutdown_imminent_72);

    companion object {
        fun fromAndroid(value: Int): ThermalStatusLevel {
            return entries.firstOrNull { level -> level.androidValue == value } ?: NONE
        }
    }
}

enum class ThermalAssessment {
    COOL,
    WARM,
    THROTTLING_RISK,
    THROTTLING_ACTIVE,
    UNRELIABLE,
    UNKNOWN,
}

data class ThermalSnapshot(
    val batteryTemperatureC: Float?,
    val thermalStatus: ThermalStatusLevel?,
    val currentHeadroom: ThermalHeadroomReading,
    val forecastHeadroom: ThermalHeadroomReading,
    val sanityReport: SensorSanityReport,
    val assessment: ThermalAssessment,
    val explanation: String,
    val timestampMillis: Long,
)

@Singleton
class ThermalEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val headroomReader: ThermalHeadroomReader,
    private val sensorSanityChecker: SensorSanityChecker,
) {

    fun readSnapshot(): ThermalSnapshot {
        val now = System.currentTimeMillis()
        val batteryTemperature = readBatteryTemperatureC()
        val status = readThermalStatus()
        val current = headroomReader.read(forecastSeconds = 0)
        val forecast = headroomReader.read(forecastSeconds = FORECAST_SECONDS)

        batteryTemperature?.let { temperature ->
            sensorSanityChecker.recordSensorReading(ThermalSensorSource.BATTERY_TEMPERATURE_C, temperature, now)
        }
        if (current is ThermalHeadroomReading.Available && !current.fromCache) {
            sensorSanityChecker.recordSensorReading(ThermalSensorSource.THERMAL_HEADROOM, current.headroom, now)
        }

        val sanity = sensorSanityChecker.evaluateSensorSanity(status?.androidValue, now)
        val headroomValue = (current as? ThermalHeadroomReading.Available)?.headroom
        val forecastValue = (forecast as? ThermalHeadroomReading.Available)?.headroom
        val (assessment, explanation) = assess(status, headroomValue, forecastValue, sanity)

        return ThermalSnapshot(
            batteryTemperatureC = batteryTemperature?.takeIf {
                sanity.isTrustworthy || sanity.findings.none { finding ->
                    finding.severity == SanitySeverity.CRITICAL &&
                        finding.source == ThermalSensorSource.BATTERY_TEMPERATURE_C
                }
            },
            thermalStatus = status,
            currentHeadroom = current,
            forecastHeadroom = forecast,
            sanityReport = sanity,
            assessment = assessment,
            explanation = explanation,
            timestampMillis = now,
        )
    }

    fun observeThermalSnapshots(intervalMillis: Long = DEFAULT_INTERVAL_MILLIS): Flow<ThermalSnapshot> {
        val safeInterval = intervalMillis.coerceAtLeast(MIN_INTERVAL_MILLIS)
        return flow {
            while (true) {
                emit(readSnapshot())
                delay(safeInterval)
            }
        }.flowOn(Dispatchers.Default)
    }

    fun observeThermalStatus(): Flow<ThermalStatusLevel> = callbackFlow {
        val powerManager = context.getSystemService(PowerManager::class.java)
        if (powerManager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            close()
            return@callbackFlow
        }
        val listener = PowerManager.OnThermalStatusChangedListener { status ->
            trySend(ThermalStatusLevel.fromAndroid(status))
        }
        powerManager.addThermalStatusListener(context.mainExecutor, listener)
        awaitClose { powerManager.removeThermalStatusListener(listener) }
    }

    fun readThermalStatus(): ThermalStatusLevel? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val powerManager = context.getSystemService(PowerManager::class.java) ?: return null
        val raw = runCatching { powerManager.currentThermalStatus }.getOrNull() ?: return null
        return ThermalStatusLevel.fromAndroid(raw)
    }

    fun readBatteryTemperatureC(): Float? {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return null
        val raw = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        if (raw == Int.MIN_VALUE) return null
        return raw / 10f
    }

    private fun assess(
        status: ThermalStatusLevel?,
        headroom: Float?,
        forecast: Float?,
        sanity: SensorSanityReport,
    ): Pair<ThermalAssessment, String> {
        if (sanity.hasCritical) {
            return ThermalAssessment.UNRELIABLE to
                    context.getString(R.string
                        .models_message_a_sensor_is_frozen_or_reporting_impossible_values_therm_73)
        }
        if (status != null && status.androidValue >= ThermalStatusLevel.MODERATE.androidValue) {
            return ThermalAssessment.THROTTLING_ACTIVE to
                    context.getString(R.string
                        .models_message_the_system_reports_thermal_status_1_s_throttling_is_act_74, context
                        .getString(status.labelRes))
        }
        val worstHeadroom = listOfNotNull(headroom, forecast).maxOrNull()
        if (worstHeadroom != null && worstHeadroom >= HEADROOM_RISK) {
            return ThermalAssessment.THROTTLING_RISK to
                    context.getString(R.string
                        .models_message_thermal_headroom_1_s_is_close_to_the_severe_throttling_75, "%.2f"
                        .format(worstHeadroom))
        }
        if (status == ThermalStatusLevel.LIGHT) {
            return ThermalAssessment.THROTTLING_RISK to
                    context.getString(R.string.models_message_the_system_reports_light_throttling_76)
        }
        if (worstHeadroom != null && worstHeadroom >= HEADROOM_WARM) {
            return ThermalAssessment.WARM to
                    context.getString(R.string
                        .models_message_thermal_headroom_1_s_the_device_is_warm_without_reporte_77, "%.2f"
                        .format(worstHeadroom))
        }
        if (worstHeadroom != null || status != null) {
            return ThermalAssessment.COOL to
                    context.getString(R.string.models_message_ample_thermal_headroom_and_no_reported_throttling_78)
        }
        return ThermalAssessment.UNKNOWN to
                context.getString(R.string.models_message_thermal_headroom_and_thermal_status_are_unavailable_thr_79)
    }

    private companion object {
        const val FORECAST_SECONDS = 10
        const val DEFAULT_INTERVAL_MILLIS = 2000L
        const val MIN_INTERVAL_MILLIS = 1000L
        const val HEADROOM_RISK = 0.9f
        const val HEADROOM_WARM = 0.7f
    }
}
