package com.thapp.gamebooster.ui.vip

import com.thapp.gamebooster.R

import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.ads.AdsManager
import com.thapp.gamebooster.ads.ClaimVipFromAdResult
import com.thapp.gamebooster.ads.ConsentManager
import com.thapp.gamebooster.ads.vip.VipManager
import com.thapp.gamebooster.core.mvi.MviViewModel
import com.thapp.gamebooster.session.GameSessionManager
import com.thapp.gamebooster.session.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@HiltViewModel
class VipViewModel @Inject constructor(
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val vipManager: VipManager,
    private val adsManager: AdsManager,
    private val consentManager: ConsentManager,
    private val gameSessionManager: GameSessionManager,
) : MviViewModel<VipContract.State, VipContract.Intent, VipContract.Effect>(
    initialState = VipContract.State(),
) {

    init {
        observeFlows()
        startTicker()
        refreshAll()
    }

    override fun onIntent(intent: VipContract.Intent) {
        when (intent) {
            VipContract.Intent.Refresh -> refreshAll()
            VipContract.Intent.WatchRewardedAdForTwoHours -> claimVip(pauseDns = false)
            VipContract.Intent.WatchRewardedAdPausingPrivateDns -> claimVip(pauseDns = true)
            VipContract.Intent.TogglePrivacyOptions -> {
                setState { copy(showPrivacyOptionsSheet = !showPrivacyOptionsSheet) }
            }
            VipContract.Intent.ReviewPrivacyOptions -> {
                viewModelScope.launch {
                    try {
                        adsManager.showPrivacyOptions()
                        setState { copy(showPrivacyOptionsSheet = false, feedbackMessage = context.getString(R
                            .string.screens_message_privacy_options_reviewed_to_request_ads_again_choose_en_11)) }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
                    } catch (error: Exception) {
                        setState { copy(feedbackMessage = context.getString(R.string
                            .screens_message_could_not_save_preferences_1_s_12, error.message)) }
                    }
                }
            }
            VipContract.Intent.EnableRewardedAds -> {
                viewModelScope.launch {
                    try {
                        consentManager.grantConsent()
                        setState { copy(showPrivacyOptionsSheet = false,
                            feedbackMessage = context.getString(R.string
                                .screens_message_voluntary_ads_enabled_complete_the_privacy_form_when_re_13)) }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
                    } catch (error: Exception) {
                        setState { copy(feedbackMessage = context.getString(R.string
                            .screens_message_could_not_enable_ads_1_s_14, error.message)) }
                    }
                }
            }
            VipContract.Intent.RevokePrivacyConsent -> {
                viewModelScope.launch {
                    try {
                        consentManager.revokeConsent()
                        setState { copy(showPrivacyOptionsSheet = false, feedbackMessage = context.getString(R
                            .string.screens_message_ads_disabled_and_preference_saved_15)) }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
                    } catch (error: Exception) {
                        setState { copy(feedbackMessage = context.getString(R.string
                            .screens_message_ads_disabled_for_this_session_could_not_save_the_prefer_16,
                            error.message)) }
                    }
                }
            }
        }
    }

    private fun observeFlows() {
        viewModelScope.launch {
            vipManager.vipState.collectLatest { state ->
                setState { copy(vipState = state) }
            }
        }
        viewModelScope.launch {
            consentManager.consentStatus.collectLatest { consent ->
                setState { copy(consentStatus = consent) }
            }
        }
        viewModelScope.launch {
            gameSessionManager.sessionState.collectLatest { session ->
                setState { copy(isGameSessionActive = session !is SessionState.Idle) }
            }
        }
    }

    private fun startTicker() {
        viewModelScope.launch {
            val tickerScope = this
            uiSubscriptionCount.collectLatest { subscribers ->
                if (subscribers > 0) while (tickerScope.isActive) {
                    vipManager.refreshFromMemoryClock()
                    delay(1000L)
                }
            }
        }
    }

    private fun refreshAll() {
        viewModelScope.launch {
            val vipState = vipManager.refreshOnVipScreenOpened()
            setState { copy(vipState = vipState) }
        }
    }

    private fun claimVip(pauseDns: Boolean) {
        if (currentState.isAdLoadingOrShowing) return

        setState {
            copy(
                isAdLoadingOrShowing = true,
                dnsBlockDetectedHost = null,
                feedbackMessage = context.getString(R.string.screens_message_checking_rewards_and_requesting_an_ad_17),
            )
        }

        viewModelScope.launch {
            try {
                when (val result = adsManager.watchAdAndGrantVip(temporarilyPausePrivateDnsIfNeeded = pauseDns)) {
                    is ClaimVipFromAdResult.Success -> {
                        setState {
                            copy(
                                isAdLoadingOrShowing = false,
                                vipState = result.vipState,
                                dnsBlockDetectedHost = null,
                                feedbackMessage = result.message,
                            )
                        }
                    }

                    is ClaimVipFromAdResult.Pending -> {
                        setState { copy(isAdLoadingOrShowing = false, feedbackMessage = result.message) }
                    }
                    is ClaimVipFromAdResult.DnsBlocked -> {
                        setState {
                            copy(
                                isAdLoadingOrShowing = false,
                                dnsBlockDetectedHost = result.dnsHost ?: context.getString(R.string
                                    .screens_message_private_dns_active_18),
                                feedbackMessage = result.message,
                            )
                        }
                    }

                    is ClaimVipFromAdResult.Failed -> {
                        setState {
                            copy(
                                isAdLoadingOrShowing = false,
                                feedbackMessage = result.reason,
                            )
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("VipViewModel", "VIP reward request failed; refresh needed", error)
                setState { copy(feedbackMessage = context.getString(R.string
                    .screens_message_could_not_complete_the_request_tap_refresh_to_check_for_19)) }
            } finally {
                setState { copy(isAdLoadingOrShowing = false) }
            }
        }
    }
}
