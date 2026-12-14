package com.thapp.gamebooster.privileged

import com.thapp.gamebooster.compat.model.AuthorizationStatusReader
import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import javax.inject.Inject

class AuthorizationStateProvider @Inject constructor(
    private val authorizationManager: AuthorizationManager,
) : AuthorizationStatusReader {

    override fun currentState(): AuthorizationState = authorizationManager.currentState()

    override suspend fun refresh(probeRoot: Boolean): AuthorizationState =
        authorizationManager.refresh(probeRoot)

    fun preferredChannel(): AuthorizationChannelPolicy.PreferredChannel =
        authorizationManager.preferredChannel()

    fun selectPreferredChannel(channel: AuthorizationChannelPolicy.PreferredChannel) {
        authorizationManager.selectPreferredChannel(channel)
    }

    fun recordExplicitRootVerification(verified: Boolean) {
        authorizationManager.recordExplicitRootVerification(verified)
    }
}
