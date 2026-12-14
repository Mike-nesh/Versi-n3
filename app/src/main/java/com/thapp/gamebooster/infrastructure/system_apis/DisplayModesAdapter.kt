package com.thapp.gamebooster.infrastructure.system_apis

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DisplayModesAdapter @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun availableModes(): List<DisplayModeReading> {
        val manager = context.getSystemService(DisplayManager::class.java) ?: return emptyList()
        val display = manager.getDisplay(Display.DEFAULT_DISPLAY) ?: return emptyList()
        return runCatching {
            display.supportedModes.map { mode ->
                DisplayModeReading(
                    modeId = mode.modeId,
                    widthPixels = mode.physicalWidth,
                    heightPixels = mode.physicalHeight,
                    refreshRateHz = mode.refreshRate,
                    alternativeRefreshRatesHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        mode.alternativeRefreshRates.toList()
                    } else emptyList(),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun currentMode(): DisplayModeReading? {
        val manager = context.getSystemService(DisplayManager::class.java) ?: return null
        val mode = manager.getDisplay(Display.DEFAULT_DISPLAY)?.mode ?: return null
        return availableModes().firstOrNull { it.modeId == mode.modeId }
    }
}
