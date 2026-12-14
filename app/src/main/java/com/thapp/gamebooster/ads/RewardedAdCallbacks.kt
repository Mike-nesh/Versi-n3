package com.thapp.gamebooster.ads

import com.thapp.gamebooster.R

import android.app.Activity
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

internal data class LoadedAd(val ad: RewardedAd? = null, val error: String? = null)

internal suspend fun RewardedAdController.loadNativeAd(activity: Activity, unitId: String): LoadedAd =
    suspendCancellableCoroutine { continuation ->
        val completed = AtomicBoolean(false)
        fun finish(value: LoadedAd) {
            if (completed.compareAndSet(false, true) && continuation.isActive) continuation.resume(value)
        }
        adMobSdkBridge.initializeSdk { initialized ->
            if (!continuation.isActive) return@initializeSdk
            if (!initialized || !canPresent(activity)) {
                finish(LoadedAd(error = activity.getString(R.string
                    .rewards_message_admob_could_not_initialize_or_consent_changed_21)))
                return@initializeSdk
            }
            runCatching {
                RewardedAd.load(activity, unitId, AdRequest.Builder().build(), object : RewardedAdLoadCallback() {
                    override fun onAdLoaded(ad: RewardedAd) { finish(LoadedAd(ad)) }
                    override fun onAdFailedToLoad(error: LoadAdError) {
                        finish(LoadedAd(error = activity.getString(R.string.rewards_message_1_s_code_2_s_22,
                            error.message, (error.code).toString())))
                    }
                })
            }.onFailure { finish(LoadedAd(error = it.message ?: activity.getString(R.string
                .rewards_message_could_not_load_the_admob_ad_23))) }
        }
    }

internal suspend fun RewardedAdController.presentAd(activity: Activity, ad: RewardedAd, notRewarded: suspend (
    ) -> Unit, earned: () -> Unit): RawAdOutcome =
    suspendCancellableCoroutine { continuation ->
        val completed = AtomicBoolean(false)
        val rewardEarned = AtomicBoolean(false)
        fun finish(outcome: RawAdOutcome) {
            if (completed.compareAndSet(false, true)) {
                mutableLoadState.value = AdLoadState.IDLE
                if (outcome !is RawAdOutcome.Earned) rewardScope.launch { runCatching { notRewarded() } }
                if (continuation.isActive) continuation.resume(outcome)
            }
        }
        mutableLoadState.value = AdLoadState.SHOWING
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                finish(if (rewardEarned.get()) RawAdOutcome.Earned else RawAdOutcome.Dismissed)
            }
            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                finish(if (rewardEarned.get()) RawAdOutcome.Earned else RawAdOutcome.Failed(error.message))
            }
        }
        runCatching {
            ad.show(activity) {
                if (rewardEarned.compareAndSet(false, true)) earned()
            }
        }.onFailure { finish(if (rewardEarned.get()) RawAdOutcome.Earned else RawAdOutcome.Failed(it.message ?:
            activity.getString(R.string.rewards_message_could_not_show_the_ad_24))) }
    }

internal sealed interface RawAdOutcome {
    data object Earned : RawAdOutcome
    data object Dismissed : RawAdOutcome
    data class Failed(val reason: String) : RawAdOutcome
}
