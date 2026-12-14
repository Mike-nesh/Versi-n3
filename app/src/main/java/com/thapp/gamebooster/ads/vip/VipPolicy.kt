package com.thapp.gamebooster.ads.vip

import com.thapp.gamebooster.R

import com.thapp.gamebooster.presentation.AppStrings
import javax.inject.Inject
import javax.inject.Singleton

data class VipPolicyConfig(
    val rewardIncrementMillis: Long = VipPolicy.REWARD_INCREMENT_MILLIS,
    val maxStackedMillis: Long = VipPolicy.MAX_STACKED_MILLIS,
    val minCooldownBetweenAdsMillis: Long = VipPolicy.MIN_COOLDOWN_BETWEEN_ADS_MILLIS,
    val maxAdsPerDay: Int = VipPolicy.MAX_ADS_PER_DAY,
    val requireTrustedClockForGrant: Boolean = true,
)

sealed interface VipGrantEvaluation {
    data class Allowed(
        val newExpiresAtMillis: Long,
        val addedMillis: Long,
        val cappedAtMax: Boolean,
        val updatedAdsWatchedToday: Int,
        val currentDayIndex: Long,
    ) : VipGrantEvaluation

    data class DeniedMaxReached(
        val currentRemainingMillis: Long,
        val reason: String,
    ) : VipGrantEvaluation

    data class DeniedCooldownActive(
        val remainingCooldownMillis: Long,
        val reason: String,
    ) : VipGrantEvaluation

    data class DeniedDailyLimitReached(
        val maxAdsPerDay: Int,
        val reason: String,
    ) : VipGrantEvaluation

    data class DeniedUntrustedClock(
        val reason: String,
    ) : VipGrantEvaluation

    data class DeniedGameSessionActive(
        val reason: String,
    ) : VipGrantEvaluation

    data class DeniedPendingReward(
        val reason: String,
    ) : VipGrantEvaluation
}

@Singleton
class VipPolicy @Inject constructor(private val strings: AppStrings) {

    val config = VipPolicyConfig()

    fun evaluateGrant(
        currentExpiresAtMillis: Long,
        trustedNowMillis: Long,
        isClockTrusted: Boolean,
        isGameSessionActive: Boolean,
        lastAdGrantedAtMillis: Long = 0L,
        adsWatchedInWindow: Int = 0,
        windowDayIndex: Long = 0L,
    ): VipGrantEvaluation {
        if (isGameSessionActive) {
            return VipGrantEvaluation.DeniedGameSessionActive(
                reason = strings.get(R.string.policy_message_a_game_session_is_active_ads_stay_paused_during_gamepla_0),
            )
        }

        if (config.requireTrustedClockForGrant && !isClockTrusted) {
            return VipGrantEvaluation.DeniedUntrustedClock(
                reason = strings.get(R.string.policy_message_could_not_verify_the_reward_service_time_connect_to_the_2),
            )
        }

        if (lastAdGrantedAtMillis > 0L && trustedNowMillis >= lastAdGrantedAtMillis) {
            val elapsedSinceLastAd = trustedNowMillis - lastAdGrantedAtMillis
            if (elapsedSinceLastAd < config.minCooldownBetweenAdsMillis) {
                val remainingMillis = config.minCooldownBetweenAdsMillis - elapsedSinceLastAd
                val remainingSeconds = ((remainingMillis + 999L) / 1000L).coerceAtLeast(1L)
                return VipGrantEvaluation.DeniedCooldownActive(
                    remainingCooldownMillis = remainingMillis,
                    reason = strings.get(R.string
                        .policy_message_wait_1_s_s_before_requesting_another_rewarded_ad_at_lea_3, remainingSeconds),
                )
            }
        }

        val currentDayIndex = trustedNowMillis / MILLIS_PER_DAY
        val effectiveAdsToday = if (currentDayIndex == windowDayIndex) adsWatchedInWindow else 0

        if (effectiveAdsToday >= config.maxAdsPerDay) {
            return VipGrantEvaluation.DeniedDailyLimitReached(
                maxAdsPerDay = config.maxAdsPerDay,
                reason = strings.get(R.string
                    .policy_message_daily_limit_reached_1_s_rewards_or_pending_attempts_4, config.maxAdsPerDay),
            )
        }

        val effectiveBase = maxOf(currentExpiresAtMillis, trustedNowMillis)
        val currentRemaining = (effectiveBase - trustedNowMillis).coerceAtLeast(0L)

        if (currentRemaining > config.maxStackedMillis - config.rewardIncrementMillis) {
            return VipGrantEvaluation.DeniedMaxReached(
                currentRemainingMillis = currentRemaining,
                reason = strings.get(R.string.gb3_vip_cap_reached),
            )
        }

        val candidateExpiration = effectiveBase + config.rewardIncrementMillis
        val finalExpiration = candidateExpiration
        val added = (finalExpiration - effectiveBase).coerceAtLeast(0L)

        return VipGrantEvaluation.Allowed(
            newExpiresAtMillis = finalExpiration,
            addedMillis = added,
            cappedAtMax = false,
            updatedAdsWatchedToday = effectiveAdsToday + 1,
            currentDayIndex = currentDayIndex,
        )
    }

    companion object {
        const val REWARD_INCREMENT_MILLIS = 2L * 60L * 60L * 1000L
        const val MAX_STACKED_MILLIS = 24L * 60L * 60L * 1000L
        const val MIN_COOLDOWN_BETWEEN_ADS_MILLIS = 30L * 1000L
        const val MAX_ADS_PER_DAY = 12
        const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
    }
}
