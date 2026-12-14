package com.thapp.gamebooster.infrastructure.system_apis

import android.content.Context
import android.os.HardwarePropertiesManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class HardwarePropsAdapter @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun cpuTemperaturesCelsius(): List<Float>? =
        readTemperatures(HardwarePropertiesManager.DEVICE_TEMPERATURE_CPU)

    fun gpuTemperaturesCelsius(): List<Float>? =
        readTemperatures(HardwarePropertiesManager.DEVICE_TEMPERATURE_GPU)

    private fun readTemperatures(type: Int): List<Float>? {
        return runCatching {
            val manager = context.getSystemService(HardwarePropertiesManager::class.java)
                ?: return null
            manager.getDeviceTemperatures(
                type,
                HardwarePropertiesManager.TEMPERATURE_CURRENT,
            ).filter { it.isFinite() && it > -100f && it < 250f }
                .takeIf { it.isNotEmpty() }
        }.getOrNull()
    }
}
