package com.thapp.gamebooster.monitor.overlay

import com.thapp.gamebooster.ui.navigation.Destination
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.thapp.gamebooster.MainActivity
import com.thapp.gamebooster.R
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.ACTION_STOP
import com.thapp.gamebooster.monitor.overlay.OverlayService.Companion.CHANNEL_ID

internal fun OverlayService.buildNotification(): Notification {
    ensureNotificationChannel()

    val contentIntent = PendingIntent.getActivity(
        this,
        3103,
        Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_DESTINATION, Destination.MONITORING.name)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val stopIntent = PendingIntent.getService(
        this,
        1,
        Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    return NotificationCompat.Builder(this, CHANNEL_ID)
        .setContentTitle(getString(R.string.overlay_notification_title))
        .setContentText(getString(R.string.overlay_notification_text))
        .setSmallIcon(R.mipmap.ic_launcher)
        .setOngoing(true)
        .setSilent(true)
        .setContentIntent(contentIntent)
        .addAction(
            0,
            getString(R.string.overlay_notification_stop),
            stopIntent,
        )
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .build()
}

internal fun OverlayService.ensureNotificationChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val manager = getSystemService(NotificationManager::class.java) ?: return
    if (manager.getNotificationChannel(CHANNEL_ID) != null) return

    val channel = NotificationChannel(
        CHANNEL_ID,
        getString(R.string.overlay_notification_channel_name),
        NotificationManager.IMPORTANCE_LOW,
    ).apply {
        description = getString(R.string.overlay_notification_channel_description)
        setShowBadge(false)
    }

    manager.createNotificationChannel(channel)
}
