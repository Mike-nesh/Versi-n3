package com.thapp.gamebooster.ads.vip

import com.thapp.gamebooster.core.util.toReadableDuration

enum class VipStatus {
    INACTIVE,
    ACTIVE,
    EXPIRED,
}

data class VipState(
    val status: VipStatus,
    val expiresAtMillis: Long,
    val remainingMillis: Long,
    val totalAdsWatched: Int,
    val adsWatchedToday: Int = 0,
    val maxAdsPerDay: Int = VipPolicy.MAX_ADS_PER_DAY,
    val cooldownRemainingSeconds: Int = 0,
    val isClockTrusted: Boolean,
    val statusMessage: String,
) {
    val isUnlocked: Boolean
        get() = status == VipStatus.ACTIVE && remainingMillis > 0L

    val remainingFormatted: String
        get() = if (remainingMillis > 0L) {
            remainingMillis.toReadableDuration()
        } else {
            "0s"
        }

    val progressFraction: Float
        get() = (remainingMillis.toFloat() / VipPolicy.MAX_STACKED_MILLIS.toFloat())
            .coerceIn(0f, 1f)

    val canWatchMoreAdsToday: Boolean
        get() = adsWatchedToday < maxAdsPerDay &&
                remainingMillis <= VipPolicy.MAX_STACKED_MILLIS - VipPolicy.REWARD_INCREMENT_MILLIS

    companion object {
        val Initial = VipState(
            status = VipStatus.INACTIVE,
            expiresAtMillis = 0L,
            remainingMillis = 0L,
            totalAdsWatched = 0,
            adsWatchedToday = 0,
            maxAdsPerDay = VipPolicy.MAX_ADS_PER_DAY,
            cooldownRemainingSeconds = 0,
            isClockTrusted = false,
            statusMessage = "",
        )
    }
}
