package com.thapp.gamebooster.monitor.overlay

import com.thapp.gamebooster.R

import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import kotlin.math.roundToInt
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.mutableStatus
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.Status

internal fun OverlayService.startOverlay() {
    if (overlayView != null) {
        overlayView?.applyConfig(currentConfig)
        updateWindowPosition()
        if (overlayView == null) return
        restartUpdates()
        publishRunning()
        return
    }
    if (!OverlayPermissionHelper.hasOverlayPermission(this)) {
        mutableStatus.value = Status(error = getString(R.string
            .service_message_grant_permission_to_display_the_monitor_over_other_apps_12))
        stopSelfSafely()
        return
    }
    val manager = windowManager ?: run {
        mutableStatus.value = Status(error = getString(R.string
            .service_message_the_android_window_service_is_unavailable_13))
        stopSelfSafely()
        return
    }

    val view = OverlayView(this).apply { applyConfig(currentConfig) }

    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    val marginPx = (currentConfig.marginDp * getResources().displayMetrics.density).roundToInt()

    val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = resolveGravity(currentConfig.corner)
        x = marginPx
        y = marginPx
    }

    runCatching {
        manager.addView(view, params)
        overlayView = view
        layoutParams = params
    }.onFailure {
        mutableStatus.value = Status(error = getString(R.string
            .service_message_android_did_not_allow_the_floating_monitor_to_appear_14))
        stopSelfSafely()
        return
    }

    restartUpdates()
    publishRunning()
}

internal fun OverlayService.publishRunning() {
    mutableStatus.value = Status(running = overlayView != null, corner = currentConfig.corner, config = currentConfig)
}

internal fun OverlayService.removeOverlay() {
    val view = overlayView ?: return
    val manager = windowManager ?: return
    runCatching { manager.removeView(view) }
    overlayView = null
    layoutParams = null
}

internal fun OverlayService.updateWindowPosition() {
    val view = overlayView ?: return
    val params = layoutParams ?: return
    val manager = windowManager ?: return

    val marginPx = (currentConfig.marginDp * getResources().displayMetrics.density).roundToInt()
    params.gravity = resolveGravity(currentConfig.corner)
    params.x = marginPx
    params.y = marginPx

    runCatching { manager.updateViewLayout(view, params) }.onFailure {
        mutableStatus.value = Status(error = getString(R.string
            .service_message_could_not_update_the_monitor_position_15))
        stopSelfSafely()
    }
}

internal fun OverlayService.resolveGravity(corner: OverlayCorner): Int {
    return when (corner) {
        OverlayCorner.TOP_START -> Gravity.TOP or Gravity.START
        OverlayCorner.TOP_END -> Gravity.TOP or Gravity.END
        OverlayCorner.BOTTOM_START -> Gravity.BOTTOM or Gravity.START
        OverlayCorner.BOTTOM_END -> Gravity.BOTTOM or Gravity.END
    }
}
