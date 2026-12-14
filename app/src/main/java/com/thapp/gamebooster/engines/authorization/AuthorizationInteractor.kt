package com.thapp.gamebooster.engines.authorization

import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.privileged.AuthorizationChannelPolicy
import com.thapp.gamebooster.privileged.AuthorizationStateProvider
import javax.inject.Inject

class AuthorizationInteractor @Inject constructor(
    private val provider: AuthorizationStateProvider,
) {
    suspend fun refresh(probeRoot: Boolean = true) = provider.refresh(probeRoot)

    fun selectMode(mode: AuthorizationMode) =
        provider.selectPreferredChannel(AuthorizationChannelPolicy.fromMode(mode))

    suspend fun authorizeMode(mode: AuthorizationMode): com.thapp.gamebooster.domain.models.compat.AuthorizationState {
        val previous = provider.preferredChannel()
        var accepted = false
        try {
            selectMode(mode)
            val current = provider.refresh(mode == AuthorizationMode.ROOT_DIRECT)
            accepted = when (mode) {
                AuthorizationMode.ROOT_DIRECT -> current.isRootAvailable
                AuthorizationMode.SHELL_LEGACY -> current.isShellLegacyAvailable
                AuthorizationMode.SHELL_TLS -> current.isShellTlsAvailable
                AuthorizationMode.NORMAL -> true
                else -> false
            }
            return current
        } finally {
            if (!accepted) provider.selectPreferredChannel(previous)
        }
    }
}
