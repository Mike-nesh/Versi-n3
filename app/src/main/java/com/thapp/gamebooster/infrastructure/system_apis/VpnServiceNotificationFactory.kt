package com.thapp.gamebooster.infrastructure.system_apis

import com.thapp.gamebooster.ui.navigation.Destination
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import com.thapp.gamebooster.MainActivity
import com.thapp.gamebooster.R

private const val VPN_CHANNEL_ID = "gb_vpn_channel"
private const val VPN_NOTIFICATION_ID = 1009

internal fun LoopbackVpnFirewallService.promoteToForeground(count: Int): Boolean =
    runCatching {
        ensureVpnNotificationChannel()
        val notification = buildVpnNotification(count)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                VPN_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(VPN_NOTIFICATION_ID, notification)
        }
    }.isSuccess

internal fun LoopbackVpnFirewallService.notifyVpnStatus(count: Int) {
    runCatching {
        getSystemService(NotificationManager::class.java)
            ?.notify(VPN_NOTIFICATION_ID, buildVpnNotification(count))
    }
}

private fun LoopbackVpnFirewallService.ensureVpnNotificationChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val nm = getSystemService(NotificationManager::class.java) ?: return
    if (nm.getNotificationChannel(VPN_CHANNEL_ID) == null) {
        nm.createNotificationChannel(
            NotificationChannel(
                VPN_CHANNEL_ID,
                getString(R.string.vpn_title),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }
}

private fun LoopbackVpnFirewallService.buildVpnNotification(count: Int): Notification {
    val open = PendingIntent.getActivity(
        this,
        3101,
        Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_DESTINATION, Destination.NETWORK.name)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val stop = PendingIntent.getService(
        this,
        1,
        Intent(this, LoopbackVpnFirewallService::class.java)
            .setAction(LoopbackVpnFirewallService.ACTION_STOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    return NotificationCompat.Builder(this, VPN_CHANNEL_ID)
        .setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle(
            when {
                hybridStarting -> getString(R.string.vpn_service_notif_hybrid_starting_title)
                hybridSession != null -> getString(R.string.vpn_service_notif_hybrid_title)
                else -> getString(R.string.vpn_active_badge)
            },
        )
        .setContentText(
            when {
                hybridStarting -> getString(R.string.vpn_service_notif_hybrid_starting_text)
                hybridSession != null -> getString(R.string.vpn_service_notif_hybrid_text)
                else -> getString(R.string.vpn_notification_body, count)
            },
        )
        .setOngoing(true)
        .setSilent(true)
        .setContentIntent(open)
        .addAction(0, getString(R.string.vpn_turn_off), stop)
        .build()
}
