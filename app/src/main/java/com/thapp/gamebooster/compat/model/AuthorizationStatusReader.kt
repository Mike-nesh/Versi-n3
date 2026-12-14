package com.thapp.gamebooster.compat.model

import com.thapp.gamebooster.domain.models.compat.AuthorizationState

interface AuthorizationStatusReader {
    fun currentState(): AuthorizationState

    suspend fun refresh(probeRoot: Boolean = true): AuthorizationState
}
