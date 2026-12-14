package com.thapp.gamebooster.ui.vip

import com.thapp.gamebooster.ads.PrivacyConsentStatus
import com.thapp.gamebooster.ads.vip.VipState
import com.thapp.gamebooster.core.mvi.UiEffect
import com.thapp.gamebooster.core.mvi.UiIntent
import com.thapp.gamebooster.core.mvi.UiState

object VipContract {

    data class State(
        val vipState: VipState = VipState.Initial,
        val consentStatus: PrivacyConsentStatus = PrivacyConsentStatus.UNKNOWN,
        val showPrivacyOptionsSheet: Boolean = false,
        val isAdLoadingOrShowing: Boolean = false,
        val isGameSessionActive: Boolean = false,
        val dnsBlockDetectedHost: String? = null,
        val feedbackMessage: String? = null,
    ) : UiState {

        val canShowWatchAdButton: Boolean
            get() = !isGameSessionActive &&
                    vipState.canWatchMoreAdsToday &&
                    vipState.cooldownRemainingSeconds <= 0
    }

    sealed interface Intent : UiIntent {
        data object Refresh : Intent
        data object WatchRewardedAdForTwoHours : Intent
        data object WatchRewardedAdPausingPrivateDns : Intent
        data object TogglePrivacyOptions : Intent
        data object ReviewPrivacyOptions : Intent
        data object EnableRewardedAds : Intent
        data object RevokePrivacyConsent : Intent
    }

    sealed interface Effect : UiEffect
}
