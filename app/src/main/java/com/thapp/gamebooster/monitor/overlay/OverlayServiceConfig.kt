package com.thapp.gamebooster.monitor.overlay

import android.content.Intent
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.EXTRA_CORNER
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.EXTRA_SHOW_FPS
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.EXTRA_SHOW_BATTERY
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.EXTRA_SHOW_MEMORY
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.EXTRA_UPDATE_INTERVAL
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.EXTRA_MARGIN_DP
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.EXTRA_PADDING_DP
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.EXTRA_TEXT_SIZE_SP
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.EXTRA_BACKGROUND_COLOR
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.EXTRA_TEXT_COLOR

internal fun OverlayService.readConfigFromIntent(intent: Intent): OverlayConfig {
    return OverlayConfig(
        corner = OverlayCorner.entries.getOrElse(
            intent.getIntExtra(EXTRA_CORNER, OverlayConfig.Default.corner.ordinal),
        ) { OverlayConfig.Default.corner },
        showFps = intent.getBooleanExtra(
            EXTRA_SHOW_FPS,
            OverlayConfig.Default.showFps,
        ),
        showBattery = intent.getBooleanExtra(
            EXTRA_SHOW_BATTERY,
            OverlayConfig.Default.showBattery,
        ),
        showMemory = intent.getBooleanExtra(
            EXTRA_SHOW_MEMORY,
            OverlayConfig.Default.showMemory,
        ),
        updateIntervalMillis = intent.getLongExtra(
            EXTRA_UPDATE_INTERVAL,
            OverlayConfig.Default.updateIntervalMillis,
        ),
        marginDp = intent.getIntExtra(EXTRA_MARGIN_DP, OverlayConfig.Default.marginDp),
        paddingDp = intent.getIntExtra(EXTRA_PADDING_DP, OverlayConfig.Default.paddingDp),
        textSizeSp = intent.getFloatExtra(
            EXTRA_TEXT_SIZE_SP,
            OverlayConfig.Default.textSizeSp,
        ),
        backgroundColorArgb = intent.getIntExtra(
            EXTRA_BACKGROUND_COLOR,
            OverlayConfig.Default.backgroundColorArgb,
        ),
        textColorArgb = intent.getIntExtra(
            EXTRA_TEXT_COLOR,
            OverlayConfig.Default.textColorArgb,
        ),
        showTemperature = intent.getBooleanExtra("extra_temperature", false),
        showNetwork = intent.getBooleanExtra("extra_network", false),
    ).sanitized()
}
