package com.thapp.gamebooster.ads

import android.app.Activity
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ads.backend.RewardTicket
import com.thapp.gamebooster.ads.network.AdsNetworkDetector
import com.thapp.gamebooster.ads.vip.VipGrantEvaluation
import com.thapp.gamebooster.ads.vip.VipManager
import com.thapp.gamebooster.ads.vip.VipState
import com.thapp.gamebooster.core.resource.BackgroundWorkGate
import com.thapp.gamebooster.core.session.GameSessionGate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex

sealed interface ClaimVipFromAdResult {
data class Success(val vipState: VipState, val message: String) : ClaimVipFromAdResult
data class Pending(val message: String) : ClaimVipFromAdResult
data class DnsBlocked(val dnsHost: String?, val message: String) : ClaimVipFromAdResult
data class Failed(val reason: String) : ClaimVipFromAdResult
}

sealed interface LanguageAdResult {
data object Rewarded : LanguageAdResult
data object ClosedWithoutReward : LanguageAdResult
data object NoAdsOrConnection : LanguageAdResult
data object ConsentMissing : LanguageAdResult
data object BlockedByGameSession : LanguageAdResult
data object Failed : LanguageAdResult
}

data class AdsManagerState(
val sdkAvailable: Boolean,
val consentStatus: PrivacyConsentStatus,
val isShowingAd: Boolean,
val isGameSessionActive: Boolean,
val lastOutcomeMessage: String?,
)

@Singleton
class AdsManager @Inject constructor(
@param:dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
private val consentManager: ConsentManager,
private val rewardedAdController: RewardedAdController,
private val resources: BackgroundWorkGate,
private val vipManager: VipManager,
private val adsNetworkDetector: AdsNetworkDetector,
private val gameSessionManager: GameSessionGate,
) {
private val claimMutex = Mutex()
val activeAdUnitId: String get() = rewardedAdController.adUnitId
private val mutableState = MutableStateFlow(
AdsManagerState(
sdkAvailable = false,
consentStatus = PrivacyConsentStatus.UNKNOWN,
isShowingAd = false,
isGameSessionActive = false,
lastOutcomeMessage = null,
),
)
val state: StateFlow<AdsManagerState> = mutableState.asStateFlow()

suspend fun canAttemptLanguageRewardedAd(): Boolean =
    rewardedAdController.isMobileAdsSdkAvailable &&
        consentManager.canRequestAds &&
        gameSessionManager.isSessionIdle() &&
        adsNetworkDetector.inspectAdsNetwork().hasInternetConnection

fun onOptimizationOrGameStarted() {
    rewardedAdController.releaseCachedAds()
    mutableState.value = AdsManagerState(
        sdkAvailable = rewardedAdController.isMobileAdsSdkAvailable && vipManager.isBackendConfigured,
        consentStatus = consentManager.consentStatus.value,
        isShowingAd = false,
        isGameSessionActive = true,
        lastOutcomeMessage = mutableState.value.lastOutcomeMessage,
    )
}

suspend fun showPrivacyOptions() {
    consentManager.showPrivacyOptions(rewardedAdController.currentActivity())
    update(false, null)
}

suspend fun initializeAdsSdk(activity: Activity) {
    rewardedAdController.attachActivity(activity)
    consentManager.requestAndShowConsentIfRequired(activity)
    vipManager.refreshOnVipScreenOpened()
    update(false, null)
    if (resources.isBackgroundWorkAllowed() && consentManager.canRequestAds && gameSessionManager.isSessionIdle()) {
        rewardedAdController.preloadAd()
    }
}

suspend fun showRewardedAd(
    activity: Activity,
    adUnitId: String = activeAdUnitId,
    temporarilyPausePrivateDnsIfNeeded: Boolean = false,
): ClaimVipFromAdResult {
    rewardedAdController.attachActivity(activity)
    return watchAdAndGrantVip(temporarilyPausePrivateDnsIfNeeded, activity, adUnitId)
}

suspend fun watchAdAndGrantVip(
    temporarilyPausePrivateDnsIfNeeded: Boolean = false,
    activity: Activity? = null,
    customAdUnitId: String = activeAdUnitId,
): ClaimVipFromAdResult {
    if (!claimMutex.tryLock()) return ClaimVipFromAdResult.Failed(context.getString(R.string
        .rewards_message_an_ad_request_is_already_in_progress_0))
    var ticket: RewardTicket? = null
    return try {
        if (!gameSessionManager.isSessionIdle()) {
            return ClaimVipFromAdResult.Failed(context.getString(R.string
                .rewards_message_ads_are_disabled_during_a_game_1))
        }
        if (temporarilyPausePrivateDnsIfNeeded) {
            return ClaimVipFromAdResult.Failed(
                context.getString(R.string.rewards_message_check_dns_or_blocking_software_in_your_phone_settings_a_2),
            )
        }

        run {
            when (val check = vipManager.preflightCheckBeforeAd()) {
                is VipGrantEvaluation.Allowed -> Unit
                is VipGrantEvaluation.DeniedCooldownActive -> return ClaimVipFromAdResult.Failed(check.reason)
                is VipGrantEvaluation.DeniedDailyLimitReached -> return ClaimVipFromAdResult.Failed(check.reason)
                is VipGrantEvaluation.DeniedGameSessionActive -> return ClaimVipFromAdResult.Failed(check.reason)
                is VipGrantEvaluation.DeniedMaxReached -> return ClaimVipFromAdResult.Failed(check.reason)
                is VipGrantEvaluation.DeniedPendingReward -> return ClaimVipFromAdResult.Pending(check.reason)
                is VipGrantEvaluation.DeniedUntrustedClock -> return ClaimVipFromAdResult.Failed(check.reason)
            }
        }
        update(true, context.getString(R.string.rewards_message_loading_ad_3))
        var confirmed = false
        val outcome = rewardedAdController.showRewardedAd(
            activity = activity,
            targetAdUnitId = customAdUnitId,
            prepareReward = { vipManager.prepareReward().also { ticket = it } },
            beforePresent = { ticket?.let { vipManager.markPresenting(it) } },
            onPresentationClosed = { ticket?.let { vipManager.closePresentation(it) } },
            onUserEarnedReward = { ticket?.let { confirmed = vipManager.awaitReward(it) } },
        )
        val result = when (outcome) {
            is RewardedAdOutcome.OnUserEarnedReward -> when {
                confirmed -> ClaimVipFromAdResult.Success(
                    vipManager.refreshFromMemoryClock(),
                    context.getString(R.string.gb3_vip_reward_confirmed),
                )
                else -> ClaimVipFromAdResult.Pending(
                    context.getString(R.string
                        .rewards_message_confirmation_pending_tap_refresh_later_you_do_not_need_6),
                )
            }
            is RewardedAdOutcome.DismissedAwaitingConfirmation -> ClaimVipFromAdResult.Pending(
                context.getString(R.string.rewards_message_confirmation_pending_tap_refresh_later_you_do_not_need_6),
            )
            is RewardedAdOutcome.ClosedWithoutReward -> ClaimVipFromAdResult.Failed(outcome.reason)
            is RewardedAdOutcome.NoAdsAvailable -> {
                val diagnostic = adsNetworkDetector.inspectAdsNetwork()
                if (outcome.dnsBlocked) {
                    ClaimVipFromAdResult.DnsBlocked(
                        diagnostic.currentPrivateDnsSpecifier,
                        outcome.reason,
                    )
                } else {
                    ClaimVipFromAdResult.Failed(outcome.reason)
                }
            }
            is RewardedAdOutcome.Failed -> ClaimVipFromAdResult.Failed(outcome.reason)
            is RewardedAdOutcome.BlockedByActiveGameSession -> ClaimVipFromAdResult.Failed(outcome.reason)
            is RewardedAdOutcome.ConsentMissing -> ClaimVipFromAdResult.Failed(outcome.reason)
        }
        update(
            showing = false,
            message = when (result) {
                is ClaimVipFromAdResult.Success -> result.message
                is ClaimVipFromAdResult.Pending -> result.message
                is ClaimVipFromAdResult.DnsBlocked -> result.message
                is ClaimVipFromAdResult.Failed -> result.reason
            },
        )
        result
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        val reason = error.message ?: context.getString(R.string
            .rewards_message_could_not_process_the_ad_try_again_from_vip_8)
        update(false, reason)
        ClaimVipFromAdResult.Failed(reason)
    } finally {
        update(false, mutableState.value.lastOutcomeMessage)
        claimMutex.unlock()
    }
}

suspend fun watchAdForLanguageChange(activity: Activity? = null): LanguageAdResult {
    if (!claimMutex.tryLock()) return LanguageAdResult.Failed
    return try {
        if (!gameSessionManager.isSessionIdle()) return LanguageAdResult.BlockedByGameSession
        update(true, null)
        val outcome = rewardedAdController.showRewardedAd(
            activity = activity,
            requireServerTicket = false,
            prepareReward = { null },
            beforePresent = {},
            onPresentationClosed = {},
            onUserEarnedReward = {},
        )
        when (outcome) {
            is RewardedAdOutcome.OnUserEarnedReward -> LanguageAdResult.Rewarded
            is RewardedAdOutcome.ClosedWithoutReward -> LanguageAdResult.ClosedWithoutReward
            is RewardedAdOutcome.NoAdsAvailable -> LanguageAdResult.NoAdsOrConnection
            is RewardedAdOutcome.ConsentMissing -> LanguageAdResult.ConsentMissing
            is RewardedAdOutcome.BlockedByActiveGameSession -> LanguageAdResult.BlockedByGameSession
            is RewardedAdOutcome.DismissedAwaitingConfirmation,
            is RewardedAdOutcome.Failed,
            -> LanguageAdResult.Failed
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        LanguageAdResult.Failed
    } finally {
        update(false, mutableState.value.lastOutcomeMessage)
        claimMutex.unlock()
    }
}

private fun update(showing: Boolean, message: String?) {
    mutableState.value = AdsManagerState(
        sdkAvailable = rewardedAdController.isMobileAdsSdkAvailable && vipManager.isBackendConfigured,
        consentStatus = consentManager.consentStatus.value,
        isShowingAd = showing,
        isGameSessionActive = !gameSessionManager.isSessionIdle(),
        lastOutcomeMessage = message,
    )
}
}
