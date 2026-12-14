package com.thapp.gamebooster.engines.session

import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.command.ExtendedCatalogSpec
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.privileged.command.SettingKey
import com.thapp.gamebooster.privileged.command.SystemCommand

private const val HZ_THRESHOLD = 60.5f
private const val BASE_REFRESH_HZ = 60f
private const val GESTURE_NAV_BUTTONS_MODE = "0"
private const val EDGE_INSET_SCALE_HALF = "0.5"
private const val MOTOROLA_GAMEMODE_PERFORMANCE = "2"

internal suspend fun ExtendedShellOps.reduceEdgeGestures(
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
    tx: TransactionApplier,
): OperationReport {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        return unsupported(
            mode,
            "back_gesture_inset_scale",
            context.getString(R.string.session_op_android_10_required),
        )
    }
    val nav = runner.run(SystemCommand.ReadValue(SettingKey.of(ExtendedCatalogSpec.KEY_NAVIGATION_MODE)), mode)
    val left = if (nav.isSuccess && nav.stdout.trim() == GESTURE_NAV_BUTTONS_MODE) {
        null
    } else {
        runner.run(SystemCommand.ReadValue(SettingKey.of(ExtendedCatalogSpec.KEY_BACK_INSET_LEFT)), mode)
    }
    val right = if (left?.isSuccess == true) {
        runner.run(SystemCommand.ReadValue(SettingKey.of(ExtendedCatalogSpec.KEY_BACK_INSET_RIGHT)), mode)
    } else {
        null
    }
    return when {
        nav.isSuccess && nav.stdout.trim() == GESTURE_NAV_BUTTONS_MODE -> unsupported(
            mode,
            "back_gesture_inset_scale",
            context.getString(R.string.session_op_gesture_nav_inactive),
        )
        left?.isSuccess != true || right?.isSuccess != true -> unsupported(
            mode,
            "back_gesture_inset_scale",
            context.getString(R.string.phase6_reason_node_incompatible),
        )
        else -> fromOutcome(
            mode,
            "settings secure back_gesture_inset_scale_left/right",
            tx.applyChanges(
                listOf(
                    ExtendedCatalogSpec.KEY_BACK_INSET_LEFT to EDGE_INSET_SCALE_HALF,
                    ExtendedCatalogSpec.KEY_BACK_INSET_RIGHT to EDGE_INSET_SCALE_HALF,
                ),
            ),
        )
    }
}

internal suspend fun ExtendedShellOps.touchBoostSetting(
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
    tx: TransactionApplier,
): OperationReport {
    val mfg = Build.MANUFACTURER.lowercase()
    val key = when {
        mfg.contains("samsung") -> ExtendedCatalogSpec.KEY_INCREASE_TOUCH
        mfg.contains("xiaomi") || mfg.contains("poco") -> ExtendedCatalogSpec.KEY_SPEED_MODE
        else -> return unsupported(
            mode,
            "OEM touch boost",
            context.getString(R.string.phase6_reason_node_incompatible),
        )
    }
    return probeAndApplyBinaryKey(key, "1", mode, runner, tx, "OEM touch sensitivity ($key)")
}

internal suspend fun ExtendedShellOps.disableThreeFingerScreenshot(
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
    tx: TransactionApplier,
): OperationReport {
    val candidates = listOf(
        ExtendedCatalogSpec.KEY_THREE_GESTURE_SCREENSHOT,
        ExtendedCatalogSpec.KEY_ENABLE_THREE_FINGER,
    )
    for (key in candidates) {
        val res = runner.run(SystemCommand.ReadValue(SettingKey.of(key)), mode)
        if (res.isSuccess && res.stdout.trim() in setOf("0", "1")) {
            return fromOutcome(mode, "settings system $key", tx.applyChanges(listOf(key to "0")))
        }
    }
    return unsupported(
        mode,
        "OEM 3-finger screenshot",
        context.getString(R.string.phase6_reason_node_incompatible),
    )
}

internal suspend fun ExtendedShellOps.xiaomiTouchSampling(
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
    tx: TransactionApplier,
): OperationReport {
    if (!isXiaomiFamily()) {
        return unsupported(
            mode,
            "Xiaomi Game Turbo",
            context.getString(R.string.session_op_requires_xiaomi),
        )
    }
    return probeAndApplyBinaryKey(
        ExtendedCatalogSpec.KEY_SPEED_MODE,
        "1",
        mode,
        runner,
        tx,
        "MIUI/HyperOS speed_mode",
    )
}

internal suspend fun ExtendedShellOps.samsungHighRefresh(
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
    tx: TransactionApplier,
): OperationReport {
    if (!Build.MANUFACTURER.lowercase().contains("samsung")) {
        return unsupported(
            mode,
            "Samsung One UI",
            context.getString(R.string.session_op_requires_samsung),
        )
    }
    val key = SettingKey.of(ExtendedCatalogSpec.KEY_REFRESH_RATE_MODE)
    val readMode = runner.run(SystemCommand.ReadValue(key), mode)
    val dm = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    val maxHz = dm?.supportedModes.orEmpty().maxOfOrNull { it.refreshRate } ?: BASE_REFRESH_HZ
    return when {
        !readMode.isSuccess || readMode.stdout.trim() !in setOf("0", "1", "2") -> unsupported(
            mode,
            "Samsung One UI refresh_rate_mode",
            context.getString(R.string.phase6_reason_node_incompatible),
        )
        maxHz < HZ_THRESHOLD -> unsupported(
            mode,
            "Samsung One UI",
            context.getString(R.string.session_op_display_no_high_hz),
        )
        else -> fromOutcome(
            mode,
            "settings secure refresh_rate_mode=1",
            tx.applyChanges(listOf(ExtendedCatalogSpec.KEY_REFRESH_RATE_MODE to "1")),
        )
    }
}

internal suspend fun ExtendedShellOps.oplusHighPerf(
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
    tx: TransactionApplier,
): OperationReport {
    val rom = romDetector.detectRomName().lowercase()
    val mfg = Build.MANUFACTURER.lowercase()
    val isOplus = rom.contains("coloros") || rom.contains("oxygenos") ||
        mfg in setOf("realme", "oneplus", "oppo")
    if (!isOplus) {
        return unsupported(
            mode,
            "Realme/OnePlus/OPPO",
            context.getString(R.string.session_op_requires_oplus),
        )
    }
    return probeAndApplyBinaryKey(
        ExtendedCatalogSpec.KEY_HIGH_PERF_OPLUS,
        "1",
        mode,
        runner,
        tx,
        "ColorOS/OxygenOS high_performance_mode_on",
    )
}

internal suspend fun ExtendedShellOps.motorolaGameTime(
    pkg: String,
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
    tx: TransactionApplier,
): OperationReport {
    if (!Build.MANUFACTURER.lowercase().contains("motorola")) {
        return unsupported(
            mode,
            "Motorola Game Time",
            context.getString(R.string.session_op_requires_motorola),
        )
    }
    val readPwr = runner.run(SystemCommand.ReadValue(SettingKey.of(ExtendedCatalogSpec.KEY_POWER_MODE)), mode)
    val powerOutcome = if (readPwr.isSuccess && readPwr.stdout.trim() in setOf("0", "1", "low", "middle", "high")) {
        val target = if (readPwr.stdout.trim() in setOf("0", "1")) "1" else "high"
        target to tx.applyChanges(listOf(ExtendedCatalogSpec.KEY_POWER_MODE to target))
    } else {
        null
    }
    val gameOutcome = if (powerOutcome?.second?.verified != true &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        pkg != SessionTuningEngine.DEFAULT_PACKAGE) {
        tx.applyChanges(listOf("game:$pkg" to MOTOROLA_GAMEMODE_PERFORMANCE))
    } else {
        null
    }
    return when {
        powerOutcome != null && powerOutcome.second.verified ->
            fromOutcome(mode, "Motorola power_mode=${powerOutcome.first}", powerOutcome.second)
        gameOutcome?.verified == true ->
            fromOutcome(mode, "Motorola GameManager mode=2", gameOutcome)
        else -> unsupported(mode, "Motorola Game Time", context.getString(R.string.phase6_reason_node_incompatible))
    }
}

private fun ExtendedShellOps.isXiaomiFamily(): Boolean {
    val rom = romDetector.detectRomName().lowercase()
    val mfg = Build.MANUFACTURER.lowercase()
    return rom.contains("miui") || rom.contains("hyperos") ||
        mfg.contains("xiaomi") || mfg.contains("poco")
}
