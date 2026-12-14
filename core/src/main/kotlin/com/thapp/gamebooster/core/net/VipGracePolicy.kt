package com.thapp.gamebooster.core.net

enum class VipTunnelDecision { KEEP_ACTIVE, GRACE_UNTIL_SESSION_END, STOP }

fun vipTunnelDecision(
    verifiedVipNow: Boolean,
    gameSessionActive: Boolean,
): VipTunnelDecision = when {
    verifiedVipNow -> VipTunnelDecision.KEEP_ACTIVE
    gameSessionActive -> VipTunnelDecision.GRACE_UNTIL_SESSION_END
    else -> VipTunnelDecision.STOP
}
