package com.thapp.gamebooster.engines.thermal

import com.thapp.gamebooster.R

import java.util.EnumMap
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.collections.ArrayDeque

@Singleton
class SensorSanityChecker @Inject constructor(
    @ApplicationContext private val context: Context) {

    private data class Sample(val value: Float, val timestampMillis: Long)

    private val lock = Any()
    private val history = EnumMap<ThermalSensorSource, ArrayDeque<Sample>>(ThermalSensorSource::class.java)

    fun recordSensorReading(
        source: ThermalSensorSource, value: Float, timestampMillis: Long = System.currentTimeMillis()
    ) {
        if (value.isNaN() || value.isInfinite()) return
        synchronized(lock) {
            val queue = history.getOrPut(source) { ArrayDeque() }
            queue.addLast(Sample(value, timestampMillis))
            while (queue.size > MAX_SAMPLES) queue.removeFirst()
        }
    }

    fun clear() {
        synchronized(lock) { history.clear() }
    }

    fun evaluateSensorSanity(
        thermalStatusLevel: Int?, nowMillis: Long = System.currentTimeMillis()
    ): SensorSanityReport {
        val snapshot: Map<ThermalSensorSource, List<Sample>> = synchronized(lock) {
            ThermalSensorSource.entries.associateWith { source -> history[source]?.toList().orEmpty() }
        }
        val findings = mutableListOf<SanityFinding>()

        val totalSamples = snapshot.values.sumOf { samples -> samples.size }
        if (totalSamples < FROZEN_MIN_SAMPLES) {
            findings += SanityFinding(
                type = SanityFindingType.INSUFFICIENT_DATA,
                severity = SanitySeverity.INFO,
                source = null,
                details = context.getString(R.string
                    .remaining_message_too_few_samples_1_s_to_evaluate_frozen_sensors_at_least_23,
                    (totalSamples).toString(), (FROZEN_MIN_SAMPLES).toString()),
            )
        }

        findings += detectImplausible(snapshot)
        findings += detectFrozen(snapshot)
        findings += detectStatusMismatch(snapshot, thermalStatusLevel)

        return SensorSanityReport(
            findings = findings,
            sampleCounts = snapshot.mapValues { entry -> entry.value.size },
            evaluatedAtMillis = nowMillis,
        )
    }

    private fun detectImplausible(snapshot: Map<ThermalSensorSource, List<Sample>>): List<SanityFinding> {
        val findings = mutableListOf<SanityFinding>()
        snapshot[ThermalSensorSource.BATTERY_TEMPERATURE_C]?.lastOrNull()?.let { sample ->
            if (sample.value < BATTERY_MIN_PLAUSIBLE_C || sample.value > BATTERY_MAX_PLAUSIBLE_C) {
                findings += SanityFinding(
                    type = SanityFindingType.IMPLAUSIBLE_VALUE,
                    severity = SanitySeverity.CRITICAL,
                    source = ThermalSensorSource.BATTERY_TEMPERATURE_C,
                    details = context.getString(R.string
                        .remaining_message_battery_temperature_1_s_c_is_outside_the_plausible_phys_24, (sample
                        .value).toString()),
                )
            }
        }
        snapshot[ThermalSensorSource.THERMAL_HEADROOM]?.lastOrNull()?.let { sample ->
            if (sample.value < 0f || sample.value > HEADROOM_MAX_PLAUSIBLE) {
                findings += SanityFinding(
                    type = SanityFindingType.IMPLAUSIBLE_VALUE,
                    severity = SanitySeverity.CRITICAL,
                    source = ThermalSensorSource.THERMAL_HEADROOM,
                    details = context.getString(R.string
                        .remaining_message_thermal_headroom_1_s_is_outside_the_plausible_range_25, (sample
                        .value).toString()),
                )
            }
        }
        return findings
    }

    private fun detectFrozen(snapshot: Map<ThermalSensorSource, List<Sample>>): List<SanityFinding> {
        val findings = mutableListOf<SanityFinding>()
        for (source in ThermalSensorSource.entries) {
            val samples = snapshot[source].orEmpty()
            if (samples.size < FROZEN_MIN_SAMPLES) continue
            val window = samples.takeLast(FROZEN_MIN_SAMPLES)
            val range = window.maxOf { sample -> sample.value } - window.minOf { sample -> sample.value }
            if (range > constantTolerance(source)) continue
            val spanMillis = window.last().timestampMillis - window.first().timestampMillis
            if (spanMillis < FROZEN_MIN_SPAN_MILLIS) continue

            val reference = ThermalSensorSource.entries.firstOrNull { other ->
                other != source && referenceMoved(snapshot[other].orEmpty(), window.first().timestampMillis, other)
            }
            findings += if (reference != null) {
                SanityFinding(
                    type = SanityFindingType.FROZEN_CONFIRMED_BY_REFERENCE,
                    severity = SanitySeverity.CRITICAL,
                    source = source,
                    details = context.getString(R.string
                        .remaining_message_sensor_1_s_remained_constant_for_2_s_s_while_3_s_change_26, source,
                        (spanMillis / 1000).toString(), reference) +
                            context.getString(R.string.remaining_message_possible_frozen_sensor_or_blocked_reading_27),
                )
            } else {
                SanityFinding(
                    type = SanityFindingType.CONSTANT_UNCONFIRMED,
                    severity = SanitySeverity.INFO,
                    source = source,
                    details = context.getString(R.string
                        .remaining_message_sensor_1_s_remained_constant_for_2_s_s_28, source,
                        (spanMillis / 1000).toString()) +
                            context.getString(R.string
                                .remaining_message_but_other_sources_agree_the_reading_may_be_stable_29),
                )
            }
        }
        return findings
    }

    private fun detectStatusMismatch(
        snapshot: Map<ThermalSensorSource, List<Sample>>,
        thermalStatusLevel: Int?,
    ): List<SanityFinding> {
        val latestHeadroom = snapshot[ThermalSensorSource.THERMAL_HEADROOM]?.lastOrNull() ?: return emptyList()
        if (thermalStatusLevel == null) return emptyList()
        if (latestHeadroom.value >= HEADROOM_NEAR_LIMIT && thermalStatusLevel <= STATUS_LIGHT) {
            return listOf(
                SanityFinding(
                    type = SanityFindingType.STATUS_HEADROOM_MISMATCH,
                    severity = SanitySeverity.WARNING,
                    source = ThermalSensorSource.THERMAL_HEADROOM,
                    details = context.getString(R.string
                        .remaining_message_thermal_headroom_1_s_is_near_the_limit_but_official_the_30,
                        (latestHeadroom.value).toString()) +
                            context.getString(R.string
                                .remaining_message_is_1_s_none_or_light_the_system_may_not_report_all_thro_31,
                                (thermalStatusLevel).toString()),
                ),
            )
        }
        return emptyList()
    }

    private fun referenceMoved(samples: List<Sample>, sinceMillis: Long, source: ThermalSensorSource): Boolean {
        val relevant = samples.filter { sample -> sample.timestampMillis >= sinceMillis }
        if (relevant.size < 2) return false
        val range = relevant.maxOf { sample -> sample.value } - relevant.minOf { sample -> sample.value }
        return range >= movementThreshold(source)
    }

    private fun constantTolerance(source: ThermalSensorSource): Float = when (source) {
        ThermalSensorSource.BATTERY_TEMPERATURE_C -> 0.05f
        ThermalSensorSource.THERMAL_HEADROOM -> 0.001f
    }

    private fun movementThreshold(source: ThermalSensorSource): Float = when (source) {
        ThermalSensorSource.BATTERY_TEMPERATURE_C -> 0.3f
        ThermalSensorSource.THERMAL_HEADROOM -> 0.03f
    }

    private companion object {
        const val MAX_SAMPLES = 64
        const val FROZEN_MIN_SAMPLES = 8
        const val FROZEN_MIN_SPAN_MILLIS = 60_000L
        const val BATTERY_MIN_PLAUSIBLE_C = -30f
        const val BATTERY_MAX_PLAUSIBLE_C = 120f
        const val HEADROOM_MAX_PLAUSIBLE = 5f
        const val HEADROOM_NEAR_LIMIT = 0.95f
        const val STATUS_LIGHT = 1
    }
}
