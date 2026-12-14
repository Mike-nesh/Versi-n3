package com.thapp.gamebooster.engines.vpn.policy

import android.content.Context
import com.thapp.gamebooster.engines.vpn.relay.UnderlayConnectivityMonitor
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class HybridCertificationState(
    val certified: Boolean,
    val verifierReady: Boolean,
    val underlayReady: Boolean,
)

@Singleton
class HybridVpnRuntimeCertification @Inject constructor(
    @ApplicationContext private val context: Context,
    private val forwardingVerifier: VpnForwardingPolicyVerifier,
) {
    fun evaluateHybridCertification(): HybridCertificationState {
        val verifierReady = forwardingVerifier.verifyRuntimeCapability()
        val underlayReady = UnderlayConnectivityMonitor.hasValidatedPhysicalUnderlay(context)
        return HybridCertificationState(
            certified = verifierReady && underlayReady,
            verifierReady = verifierReady,
            underlayReady = underlayReady,
        )
    }
}
