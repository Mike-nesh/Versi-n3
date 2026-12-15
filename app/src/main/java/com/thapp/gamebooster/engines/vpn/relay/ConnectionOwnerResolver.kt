package com.thapp.gamebooster.engines.vpn.relay

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import android.system.OsConstants
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * Mandatory Android SDK bridge for resolving connection ownership UID on new flows.
 * Rust's OwnerCache caches results per 5-tuple so this Binder IPC is never called per packet.
 */
class ConnectionOwnerResolver(
    context: Context,
) {
    private val connectivityManager: ConnectivityManager? =
        context.getSystemService(ConnectivityManager::class.java)

    fun resolveOwnerUid(
        protocol: Int,
        srcIp: ByteArray,
        srcPort: Int,
        dstIp: ByteArray,
        dstPort: Int,
    ): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return Process.INVALID_UID
        val cm = connectivityManager ?: return Process.INVALID_UID
        if (protocol != OsConstants.IPPROTO_TCP && protocol != OsConstants.IPPROTO_UDP) {
            return Process.INVALID_UID
        }
        if ((srcIp.size != 4 && srcIp.size != 16) || srcIp.size != dstIp.size) {
            return Process.INVALID_UID
        }
        if (srcPort !in 1..65_535 || dstPort !in 1..65_535) {
            return Process.INVALID_UID
        }
        return try {
            val local = InetSocketAddress(InetAddress.getByAddress(srcIp), srcPort)
            val remote = InetSocketAddress(InetAddress.getByAddress(dstIp), dstPort)
            cm.getConnectionOwnerUid(protocol, local, remote)
        } catch (_: SecurityException) {
            Process.INVALID_UID
        } catch (_: IllegalArgumentException) {
            Process.INVALID_UID
        }
    }
}
