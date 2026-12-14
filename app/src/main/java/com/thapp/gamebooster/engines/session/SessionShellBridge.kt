package com.thapp.gamebooster.engines.session

import android.hardware.display.DisplayManager
import android.view.Display
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.command.TuningSpec
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.infrastructure.adb_wireless.setAnimationScalesThroughBridge
import com.thapp.gamebooster.infrastructure.adb_wireless.setDisplayModeThroughBridge
import com.thapp.gamebooster.infrastructure.adb_wireless.setFixedPerformanceThroughBridge
import com.thapp.gamebooster.infrastructure.adb_wireless.setGameFpsThroughBridge
import com.thapp.gamebooster.infrastructure.adb_wireless.setGameModeThroughBridge
import com.thapp.gamebooster.privileged.command.SystemCommand
import kotlin.math.abs
import kotlinx.coroutines.delay

private val animationKeys = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")

internal fun AuthorizationMode.usesShellBridge(): Boolean =
    this == AuthorizationMode.SHELL_LEGACY || this == AuthorizationMode.SHELL_TLS

internal suspend fun SessionTuningEngine.applyThroughShellBridge(
    command: SystemCommand.ApplyValue,
    key: String,
    value: String,
    read: suspend (String) -> String?,
): Boolean {
    val handled = key.startsWith("game:") || key.startsWith("overlay:") || key in animationKeys
    if (!handled || !channel.usesShellBridge() || adbTunnel.isTargetingBlocked(command)) return false
    compatibility.beforeWrite(command, channel)
    val applied = when {
        key.startsWith("game:") ->
            value.toIntOrNull()?.let { adbTunnel.setGameModeThroughBridge(key.removePrefix("game:"), it) } == true
        key.startsWith("overlay:") -> applyFpsThroughBridge(key.removePrefix("overlay:"), value, read(key))
        else -> {
            val scales = animationKeys.mapNotNull { (if (it == key) value else read(it))?.toFloatOrNull() }
            scales.size == animationKeys.size && adbTunnel.setAnimationScalesThroughBridge(
                sessionPackage() ?: context.packageName, scales,
            )
        }
    }
    if (!applied) return false
    repeat(5) {
        if (read(key)?.let { TuningSpec.same(key, it, value) } == true) return true
        delay(200)
    }
    return false
}

private fun SessionTuningEngine.applyFpsThroughBridge(pkg: String, value: String, previous: String?): Boolean {
    if (previous == null) return false
    val fps = listOf(30, 40, 45, 60, 90, 120).firstOrNull {
        runCatching { TuningSpec.mergeOverlay(previous, 2, null, it) }.getOrNull() == value
    } ?: return false
    return adbTunnel.setGameFpsThroughBridge(pkg, fps)
}

internal fun SessionTuningEngine.preferDisplayMode(hz: Float) {
    if (!channel.usesShellBridge()) return
    val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return
    val mode = display.supportedModes.firstOrNull {
        it.physicalWidth == display.mode.physicalWidth &&
            it.physicalHeight == display.mode.physicalHeight && abs(it.refreshRate - hz) < 0.5f
    } ?: return
    adbTunnel.setDisplayModeThroughBridge(
        sessionPackage() ?: context.packageName, Display.DEFAULT_DISPLAY, mode.modeId,
    )
}

internal fun SessionTuningEngine.enableFixedPerformance(pkg: String): OperationReport? {
    if (!resolveEffectiveChannel().usesShellBridge() || thermalUnsafe() || batteryLow()) return null
    if (!adbTunnel.setFixedPerformanceThroughBridge(pkg)) return null
    val outcome = TuningOutcome(true, true, context.getString(R.string.session_fixed_performance_restore))
    return report(context.getString(R.string.session_fixed_performance_on), outcome, true)
        .also(::publishOperationReport)
}
