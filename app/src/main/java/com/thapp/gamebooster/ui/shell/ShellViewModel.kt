package com.thapp.gamebooster.ui.shell

import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.ads.vip.VipManager
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.mvi.MviViewModel
import com.thapp.gamebooster.legal.LegalConsentRepository
import com.thapp.gamebooster.privileged.AuthorizationManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@HiltViewModel
class ShellViewModel @Inject constructor(
    authorization: AuthorizationManager,
    private val vip: VipManager,
    private val legalConsent: LegalConsentRepository,
) : MviViewModel<ShellContract.State, ShellContract.Intent, ShellContract.Effect>(
    initialState = ShellContract.State(
        mode = authorization.currentState().mode.toShellMode(),
        vipActive = vip.vipState.value.isUnlocked,
        legalState = legalConsent.state.value,
    ),
) {

    init {
        viewModelScope.launch {
            legalConsent.state.collect { legal -> setState { copy(legalState = legal) } }
        }
        viewModelScope.launch {
            authorization.state.collect { auth -> setState { copy(mode = auth.mode.toShellMode()) } }
        }
        viewModelScope.launch {
            vip.awaitInitialRestore()
            vip.vipState.collect { state -> setState { copy(vipActive = state.isUnlocked) } }
        }
        viewModelScope.launch {
            uiSubscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { visible ->
                while (visible) {
                    vip.refreshFromMemoryClock()
                    delay(VIP_REFRESH_INTERVAL_MS)
                }
            }
        }
    }

    override fun onIntent(intent: ShellContract.Intent) {
        when (intent) {
            ShellContract.Intent.RefreshVip -> vip.refreshFromMemoryClock()
            ShellContract.Intent.AcceptLegalTerms -> legalConsent.acceptCurrentVersion()
        }
    }

    private companion object {
        const val VIP_REFRESH_INTERVAL_MS = 30_000L
    }
}

private fun AuthorizationMode.toShellMode(): ShellContract.Mode = when (this) {
    AuthorizationMode.ROOT_DIRECT -> ShellContract.Mode.ROOT
    AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS -> ShellContract.Mode.ADB
    AuthorizationMode.NORMAL, AuthorizationMode.UNAVAILABLE -> ShellContract.Mode.NORMAL
}
