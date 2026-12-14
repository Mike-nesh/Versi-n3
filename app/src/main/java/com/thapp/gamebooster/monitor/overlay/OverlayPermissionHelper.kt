package com.thapp.gamebooster.monitor.overlay

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.net.toUri

object OverlayPermissionHelper {

    fun hasOverlayPermission(context: Context): Boolean {
        return Settings.canDrawOverlays(context)
    }

    fun buildPermissionIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            "package:${context.packageName}".toUri(),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun openPermissionSettings(context: Context): Boolean {
        val intent = buildPermissionIntent(context)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
