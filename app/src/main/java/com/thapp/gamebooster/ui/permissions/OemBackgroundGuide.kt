package com.thapp.gamebooster.ui.permissions

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.net.toUri
import com.thapp.gamebooster.ui.design.layout.OemBrand

object OemBackgroundGuide {
    private fun candidates(brand: OemBrand): List<Pair<String, String>> = when (brand) {
        OemBrand.XIAOMI -> listOf(
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
        )
        OemBrand.OPPO -> listOf(
            "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
            "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity",
        )
        OemBrand.SAMSUNG -> listOf(
            "com.samsung.android.lool" to "com.samsung.android.sm.ui.battery.BatteryActivity",
        )
        OemBrand.HUAWEI -> listOf(
            "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        )
        OemBrand.VIVO -> listOf(
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
        )
        else -> emptyList()
    }

    @Suppress("ReturnCount")
    fun openOemBackgroundSettings(context: Context, brand: OemBrand): Boolean {
        for ((pkg, cls) in candidates(brand)) {
            if (tryStart(context, Intent().setComponent(ComponentName(pkg, cls)))) return true
        }
        return openBatteryOptimizationExemption(context)
    }

    @android.annotation.SuppressLint("BatteryLife")
    @Suppress("ReturnCount")
    fun openBatteryOptimizationExemption(context: Context): Boolean {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            "package:${context.packageName}".toUri(),
        )
        if (tryStart(context, direct)) return true
        if (tryStart(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) return true
        return tryStart(
            context,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()),
        )
    }

    private fun tryStart(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Exception) {
        false
    }
}
