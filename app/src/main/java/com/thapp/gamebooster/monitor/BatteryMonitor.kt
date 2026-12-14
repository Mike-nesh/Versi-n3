package com.thapp.gamebooster.monitor

import com.thapp.gamebooster.R

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BatteryMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val batteryManager: BatteryManager?
        get() = context.getSystemService(BatteryManager::class.java)

    fun readBatteryState(): BatterySnapshot? {
        val manager = batteryManager ?: return null

        val levelPercent = manager
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            .takeIf { value -> value in 0..100 }

        val currentMicroAmps = manager
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            .takeIf { value -> value != Int.MIN_VALUE && value != 0 }

        val chargeCounterMicroAh = manager
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            .takeIf { value -> value != Int.MIN_VALUE && value != 0 }

        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        val temperatureTenths = batteryIntent
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { value -> value != Int.MIN_VALUE }

        val voltageMilliVolts = batteryIntent
            ?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, Int.MIN_VALUE)
            ?.takeIf { value -> value != Int.MIN_VALUE && value > 0 }

        val statusRaw = batteryIntent
            ?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            ?: -1

        val pluggedRaw = batteryIntent
            ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            ?: 0

        val isCharging = pluggedRaw != 0 &&
                statusRaw != BatteryManager.BATTERY_STATUS_DISCHARGING

        return BatterySnapshot(
            levelPercent = levelPercent,
            temperatureCelsius = temperatureTenths?.let { tenths -> tenths / 10f },
            voltageMilliVolts = voltageMilliVolts,
            currentMicroAmps = currentMicroAmps,
            chargeCounterMicroAmpHours = chargeCounterMicroAh,
            isCharging = isCharging,
            statusLabel = describeStatus(statusRaw),
            capturedAtMillis = System.currentTimeMillis(),
        )
    }

    private fun describeStatus(status: Int): String {
        return when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> context.getString(R.string.diagnostics_message_charging_38)
            BatteryManager.BATTERY_STATUS_DISCHARGING -> context.getString(R.string.diagnostics_message_discharging_39)
            BatteryManager.BATTERY_STATUS_FULL -> context.getString(R.string.diagnostics_message_full_40)
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> context.getString(R.string
                .diagnostics_message_not_charging_41)
            BatteryManager.BATTERY_STATUS_UNKNOWN -> context.getString(R.string.diagnostics_message_unknown_42)
            else -> context.getString(R.string.diagnostics_message_unknown_43)
        }
    }
}
