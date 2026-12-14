package com.thapp.gamebooster.engines.authorization

import com.thapp.gamebooster.privileged.root.RootEngine
import com.thapp.gamebooster.privileged.root.RootEngineState
import com.thapp.gamebooster.privileged.root.RootProbeResult
import com.thapp.gamebooster.privileged.AuthorizationStateProvider
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

class RootAuthorizationUseCase @Inject constructor(
    private val rootEngine: RootEngine,
    private val authorizationStateProvider: AuthorizationStateProvider,
) {
    val state: StateFlow<RootEngineState> = rootEngine.state

    suspend fun verify(): RootProbeResult = rootEngine.verifyAuthorization().also {
        authorizationStateProvider.recordExplicitRootVerification(it.available && it.uid == 0)
    }

    suspend fun release() = try {
        rootEngine.releaseSession()
    } finally {
        authorizationStateProvider.recordExplicitRootVerification(false)
    }
}
