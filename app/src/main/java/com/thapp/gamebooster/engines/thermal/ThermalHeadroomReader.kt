package com.thapp.gamebooster.engines.thermal

import com.thapp.gamebooster.R

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ThermalHeadroomReading {
    data class Available(
        val headroom: Float,
        val forecastSeconds: Int,
        val timestampMillis: Long,
        val fromCache: Boolean,
    ) : ThermalHeadroomReading

    data class Unsupported(val reason: String) : ThermalHeadroomReading

    data class Unavailable(val reason: String) : ThermalHeadroomReading
}

@Singleton
class ThermalHeadroomReader @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private data class CachedReading(
        val headroom: Float,
        val elapsedRealtimeMillis: Long,
        val wallClockMillis: Long,
    )

    private val lock = Any()
    private val cache = mutableMapOf<Int, CachedReading>()
    private var lastAttemptElapsedMillis: Long? = null

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    @Synchronized fun read(forecastSeconds: Int = 0): ThermalHeadroomReading {
        if (!isSupported()) {
            return ThermalHeadroomReading.Unsupported(
                context.getString(R.string.device_message_getthermalheadroom_requires_android_11_api_30_or_later_28),
            )
        }
        val powerManager = context.getSystemService(PowerManager::class.java)
            ?: return ThermalHeadroomReading.Unavailable(context.getString(R.string
                .device_message_powermanager_is_unavailable_29))

        val safeForecast = forecastSeconds.coerceIn(MIN_FORECAST_SECONDS, MAX_FORECAST_SECONDS)
        val nowElapsed = SystemClock.elapsedRealtime()

        synchronized(lock) {
            val cached = cache[safeForecast]
            if (cached != null && nowElapsed - cached.elapsedRealtimeMillis < MIN_INTERVAL_MILLIS) {
                return ThermalHeadroomReading.Available(
                    headroom = cached.headroom,
                    forecastSeconds = safeForecast,
                    timestampMillis = cached.wallClockMillis,
                    fromCache = true,
                )
            }
        }

        if (lastAttemptElapsedMillis?.let { nowElapsed - it < MIN_INTERVAL_MILLIS } == true) {
            return ThermalHeadroomReading.Unavailable(context.getString(R.string.platform_thermal_wait))
        }
        lastAttemptElapsedMillis = nowElapsed
        val value = try {
            powerManager.getThermalHeadroom(safeForecast)
        } catch (throwable: Throwable) {
            return ThermalHeadroomReading.Unavailable(
                throwable.message ?: context.getString(R.string
                    .device_message_the_system_rejected_the_thermal_headroom_reading_30),
            )
        }

        if (!value.isFinite() || value < 0f) {
            return ThermalHeadroomReading.Unavailable(
                context.getString(R.string.device_message_the_device_returned_an_invalid_thermal_headroom_value_31),
            )
        }

        val wallClock = System.currentTimeMillis()
        synchronized(lock) {
            cache[safeForecast] = CachedReading(value, nowElapsed, wallClock)
        }
        return ThermalHeadroomReading.Available(
            headroom = value,
            forecastSeconds = safeForecast,
            timestampMillis = wallClock,
            fromCache = false,
        )
    }

    private companion object {
        const val MIN_FORECAST_SECONDS = 0
        const val MAX_FORECAST_SECONDS = 60
        const val MIN_INTERVAL_MILLIS = 10_000L
    }
}
