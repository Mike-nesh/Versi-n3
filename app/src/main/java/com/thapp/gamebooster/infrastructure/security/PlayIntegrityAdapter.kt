package com.thapp.gamebooster.infrastructure.security

import com.thapp.gamebooster.ads.bridge.PlayIntegritySdkBridge
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PlayIntegrityAdapter @Inject constructor(
    private val sdk: PlayIntegritySdkBridge,
) {
    suspend fun requestToken(requestHash: String): String =
        sdk.requestToken(requestHash)
}
