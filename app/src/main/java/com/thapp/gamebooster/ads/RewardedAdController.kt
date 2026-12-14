package com.thapp.gamebooster.ads

import com.thapp.gamebooster.R

import android.app.Activity
import com.google.android.gms.ads.rewarded.ServerSideVerificationOptions
import com.thapp.gamebooster.ads.backend.RewardTicket
import com.google.android.gms.ads.rewarded.RewardedAd
import com.thapp.gamebooster.ads.bridge.AdMobSdkBridge
import com.thapp.gamebooster.ads.network.AdsNetworkDetector
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.core.session.GameSessionGate
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class AdLoadState { IDLE, LOADING, READY, SHOWING, NO_ADS_AVAILABLE }

sealed interface RewardedAdOutcome {
    data class OnUserEarnedReward(val adUnitId: String, val rewardAmountHours: Int) : RewardedAdOutcome
    data object DismissedAwaitingConfirmation : RewardedAdOutcome
    data class ClosedWithoutReward(val reason: String) : RewardedAdOutcome
    data class NoAdsAvailable(val reason: String, val dnsBlocked: Boolean) : RewardedAdOutcome
    data class Failed(val reason: String) : RewardedAdOutcome
    data class BlockedByActiveGameSession(val reason: String) : RewardedAdOutcome
    data class ConsentMissing(val reason: String) : RewardedAdOutcome
}

@Singleton
class RewardedAdController @Inject constructor(
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    internal val adMobSdkBridge: AdMobSdkBridge,
    internal val consentManager: ConsentManager,
    internal val adsNetworkDetector: AdsNetworkDetector,
    internal val gameSessionManager: GameSessionGate,
    internal val dispatcherProvider: DispatcherProvider,
) {
    internal val mutableLoadState = MutableStateFlow(AdLoadState.IDLE)
    val adUnitId: String = adMobSdkBridge.defaultAdUnitId
    internal val adMutex = Mutex()

    internal val rewardScope = CoroutineScope(SupervisorJob() + dispatcherProvider.io)
    @Volatile internal var foregroundActivityRef: WeakReference<Activity>? = null
    @Volatile internal var cachedRewardedAd: RewardedAd? = null
    internal var cachedAdUnitId: String? = null
    internal var cachedAtMillis = 0L
    val isMobileAdsSdkAvailable: Boolean get() = adMobSdkBridge.isSdkAvailable && adMobSdkBridge.isConfigured

    fun currentActivity(): Activity? = foregroundActivityRef?.get()

    fun attachActivity(activity: Activity) { foregroundActivityRef = WeakReference(activity) }
    fun detachActivity(activity: Activity) {
        if (foregroundActivityRef?.get() === activity) foregroundActivityRef = null
    }

    suspend fun preloadAd(): Boolean = withContext(dispatcherProvider.main) {
        if (!adMutex.tryLock()) return@withContext false
        try {
            val activity = foregroundActivityRef?.get() ?: return@withContext false
            if (!canPresent(activity) || !adMobSdkBridge.isConfigured) return@withContext false
            if (cachedRewardedAd != null && cachedAdUnitId == adUnitId && android.os.SystemClock
                .elapsedRealtime() - cachedAtMillis in 0L..AD_CACHE_EXPIRY_MILLIS) return@withContext true
            mutableLoadState.value = AdLoadState.LOADING
            val loaded = withTimeoutOrNull(AD_LOAD_TIMEOUT_MILLIS) { loadNativeAd(activity, adUnitId) }
            cachedAtMillis = android.os.SystemClock.elapsedRealtime()
            cachedRewardedAd = loaded?.ad
            cachedAdUnitId = if (loaded?.ad != null) adUnitId else null
            mutableLoadState.value = if (loaded?.ad != null) AdLoadState.READY else AdLoadState.NO_ADS_AVAILABLE
            loaded?.ad != null
        } finally {
            if (mutableLoadState.value == AdLoadState.LOADING) mutableLoadState.value = AdLoadState.IDLE
            adMutex.unlock()
        }
    }

    suspend fun showRewardedAd(
        activity: Activity? = foregroundActivityRef?.get(),
        targetAdUnitId: String = adUnitId,
        requireServerTicket: Boolean = true,
        prepareReward: suspend () -> RewardTicket?,
        onPresentationClosed: suspend () -> Unit,
        beforePresent: suspend () -> Unit,
        onUserEarnedReward: suspend () -> Unit,
    ): RewardedAdOutcome = withContext(dispatcherProvider.main) {
        if (!adMutex.tryLock()) {
            if (mutableLoadState.value != AdLoadState.LOADING) return@withContext RewardedAdOutcome.Failed(
                context.getString(R.string.rewards_message_an_ad_is_already_in_progress_10))
            mutableLoadState.value = AdLoadState.LOADING

            adMutex.lock()
        }
        try {

            if (mutableLoadState.value == AdLoadState.SHOWING) {
                return@withContext RewardedAdOutcome.Failed(context.getString(R.string
                    .rewards_message_the_previous_ad_is_still_visible_11))
            }
            if (!gameSessionManager.isSessionIdle()) {
                return@withContext RewardedAdOutcome.BlockedByActiveGameSession(context.getString(R.string
                    .rewards_message_ads_are_disabled_during_a_game_12))
            }
            val host = activity ?: foregroundActivityRef?.get()
            if (host == null || host.isFinishing || host.isDestroyed) {
                return@withContext RewardedAdOutcome.Failed(context.getString(R.string
                    .rewards_message_no_active_window_is_available_to_show_the_ad_13))
            }
            consentManager.requestAndShowConsentIfRequired(host)
            if (!consentManager.canRequestAds) {
                return@withContext RewardedAdOutcome.ConsentMissing(context.getString(R.string
                    .rewards_message_the_privacy_sdk_does_not_yet_allow_ad_requests_14))
            }
            if (!adMobSdkBridge.isConfigured || !adMobSdkBridge.isAllowedAdUnit(targetAdUnitId)) {
                return@withContext RewardedAdOutcome.Failed(context.getString(R.string
                    .rewards_message_no_valid_admob_unit_was_configured_for_this_version_15))
            }
            mutableLoadState.value = AdLoadState.LOADING
            val cached = cachedRewardedAd.takeIf { cachedAdUnitId == targetAdUnitId && android.os.SystemClock
                .elapsedRealtime() - cachedAtMillis in 0L..AD_CACHE_EXPIRY_MILLIS }
            cachedRewardedAd = null
            cachedAdUnitId = null

            val loaded = if (cached != null) LoadedAd(cached) else
                withTimeoutOrNull(AD_LOAD_TIMEOUT_MILLIS) { loadNativeAd(host, targetAdUnitId) }
            val ad = loaded?.ad ?: return@withContext RewardedAdOutcome.NoAdsAvailable(
                loaded?.error ?: context.getString(R.string.rewards_message_the_ad_load_timed_out_16), false,
            )
            if (!canPresent(host)) return@withContext RewardedAdOutcome.Failed(context.getString(R.string
                .rewards_message_window_session_or_privacy_settings_changed_while_loadin_17))
            val ticket = if (requireServerTicket) prepareReward() else null
            if (requireServerTicket && ticket == null) {
                return@withContext RewardedAdOutcome.Failed(
                    context.getString(R.string.rewards_message_the_reward_was_not_authorized_18),
                )
            }
            if (ticket != null) {
                ad.setServerSideVerificationOptions(ServerSideVerificationOptions.Builder()
                    .setUserId(ticket.userId).setCustomData(ticket.intentId).build())
            }
            if (!canPresent(host)) return@withContext RewardedAdOutcome.Failed(context.getString(R.string
                .rewards_message_the_window_or_game_session_changed_before_the_ad_could_19))
            beforePresent()
            if (!canPresent(host)) {
                onPresentationClosed()
                return@withContext RewardedAdOutcome.Failed(context.getString(R.string
                    .rewards_message_the_window_changed_before_the_ad_could_appear_20))
            }
            val rewardCompleted = CompletableDeferred<Result<Unit>>()
            val outcome = presentAd(host, ad, onPresentationClosed) {
                rewardScope.launch {
                    rewardCompleted.complete(runCatching { kotlinx.coroutines.withTimeout(
                        REWARD_CALLBACK_TIMEOUT_MILLIS) {
                        onUserEarnedReward() } })
                }
            }
            when (outcome) {
                RawAdOutcome.Earned -> {
                    val confirmation = withTimeoutOrNull(REWARD_CONFIRMATION_TIMEOUT_MILLIS) { rewardCompleted.await() }
                    if (confirmation == null || confirmation.isFailure) RewardedAdOutcome.DismissedAwaitingConfirmation
                    else RewardedAdOutcome.OnUserEarnedReward(targetAdUnitId, REWARD_HOURS_GRANTED_PER_AD)
                }
                RawAdOutcome.Dismissed -> RewardedAdOutcome.ClosedWithoutReward(
                    context.getString(R.string.gb3_vip_ad_closed_without_reward),
                )
                is RawAdOutcome.Failed -> RewardedAdOutcome.Failed(outcome.reason)
            }
        } finally {

            if (mutableLoadState.value != AdLoadState.SHOWING) mutableLoadState.value = AdLoadState.IDLE
            adMutex.unlock()
        }
    }

    fun releaseCachedAds() {
        cachedRewardedAd?.fullScreenContentCallback = null
        cachedRewardedAd = null
        cachedAdUnitId = null
        cachedAtMillis = 0L
        if (mutableLoadState.value != AdLoadState.SHOWING) {
            mutableLoadState.value = AdLoadState.IDLE
        }
    }

    internal fun canPresent(activity: Activity): Boolean = !activity.isFinishing && !activity.isDestroyed &&
        consentManager.canRequestAds && gameSessionManager.isSessionIdle() &&
        mutableLoadState.value != AdLoadState.SHOWING

    companion object {
        private const val AD_LOAD_TIMEOUT_MILLIS = 30_000L

        private const val AD_CACHE_EXPIRY_MILLIS = 3_000_000L
        private const val REWARD_CALLBACK_TIMEOUT_MILLIS = 45_000L
        private const val REWARD_CONFIRMATION_TIMEOUT_MILLIS = 46_000L
        private const val REWARD_HOURS_GRANTED_PER_AD = 2
    }
}
