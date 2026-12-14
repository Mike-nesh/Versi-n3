package com.thapp.gamebooster.engines.network

import com.thapp.gamebooster.R

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

enum class VpnConflictSeverity {
    NONE,
    INFO,
    WARNING,
    CRITICAL,
}

data class VpnClashReport(
    val vpnActive: Boolean,
    val vpnOwnerUid: Int?,
    val ownerPackageName: String?,
    val severity: VpnConflictSeverity,
    val recommendation: String,
    val checkedAtMillis: Long,
) {
    val hasConflict: Boolean
        get() = severity == VpnConflictSeverity.WARNING ||
                severity == VpnConflictSeverity.CRITICAL
}

@Singleton
class VpnClashDetector @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val connectivityManager: ConnectivityManager?
        get() = context.getSystemService(ConnectivityManager::class.java)

    fun detect(nowMillis: Long = System.currentTimeMillis()): VpnClashReport {
        val manager = connectivityManager
            ?: return neutral(
                reason = context.getString(R.string.detection_message_connectivitymanager_is_unavailable_21),
                nowMillis = nowMillis,
            )

        val activeNetwork = try { manager.activeNetwork } catch (_: Exception) { null }
            ?: return neutral(
                reason = context.getString(R.string.detection_message_no_active_network_or_vpn_conflict_22),
                nowMillis = nowMillis,
            )

        val capabilities = try { manager.getNetworkCapabilities(activeNetwork) } catch (_: Exception) { null }
            ?: return neutral(
                reason = context.getString(R.string.detection_message_could_not_read_networkcapabilities_23),
                nowMillis = nowMillis,
            )

        val vpnActive = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        if (!vpnActive) {
            return neutral(
                reason = context.getString(R.string.detection_message_no_vpn_detected_on_the_default_network_24),
                nowMillis = nowMillis,
            )
        }

        val ownerUid = visibleVpnOwnerUid(capabilities)
        val ownerPackageName = resolveOwnerPackageName(ownerUid)

        val recommendation = buildString {
            append(context.getString(R.string.detection_message_a_vpn_is_active_on_the_default_network_26))
            append(context.getString(R.string
                .detection_message_a_third_party_vpn_may_affect_private_dns_ping_and_laten_27))
            append(context.getString(R.string.detection_message_you_decide_whether_to_change_the_network_28))
        }

        return VpnClashReport(
            vpnActive = true,
            vpnOwnerUid = ownerUid,
            ownerPackageName = ownerPackageName,
            severity = VpnConflictSeverity.WARNING,
            recommendation = recommendation,
            checkedAtMillis = nowMillis,
        )
    }

    private fun resolveOwnerPackageName(ownerUid: Int?): String? {
        if (ownerUid == null) return null
        return try {
            context.packageManager.getPackagesForUid(ownerUid)?.singleOrNull()
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun neutral(
        reason: String,
        nowMillis: Long,
    ): VpnClashReport {
        return VpnClashReport(
            vpnActive = false,
            vpnOwnerUid = null,
            ownerPackageName = null,
            severity = VpnConflictSeverity.NONE,
            recommendation = reason,
            checkedAtMillis = nowMillis,
        )
    }
}

internal fun visibleVpnOwnerUid(capabilities: NetworkCapabilities): Int? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
    return visibleVpnOwnerUid(
        vpnActive = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
        readOwnerUid = { capabilities.ownerUid },
    )
}

internal fun visibleVpnOwnerUid(
    vpnActive: Boolean,
    readOwnerUid: () -> Int,
): Int? {
    if (!vpnActive) return null
    return try {
        readOwnerUid().takeIf { it >= 0 }
    } catch (_: RuntimeException) {
        null
    }
}
