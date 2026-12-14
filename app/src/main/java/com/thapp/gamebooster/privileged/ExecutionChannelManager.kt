package com.thapp.gamebooster.privileged

import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbConnectionTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelCommandTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.RemoteInputPairingService
import com.thapp.gamebooster.privileged.root.RootEngine
import com.thapp.gamebooster.privileged.root.RootProbeResult
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

@Singleton
class ExecutionChannelManager @Inject constructor(
    private val rootEngine: RootEngine,
    private val pairing: RemoteInputPairingService,
    private val tunnel: AdbTunnelCommandTransport,
) {
    data class Resolution(
        val mode: AuthorizationMode,
        val rootEvidence: RootProbeResult?,
        val shellPort: Int?,
        val shellTransport: AdbConnectionTransport?,
    ) {
        val rootReady: Boolean
            get() = rootEvidence?.available == true && rootEvidence.uid == 0

        val shellReady: Boolean
            get() = shellPort != null && shellTransport != null
    }

    suspend fun resolveExecutionChannel(
        preferred: AuthorizationChannelPolicy.PreferredChannel,
        probeRoot: Boolean,
        autoRootPreviouslyAuthorized: Boolean,
    ): Resolution {
        val connection = pairing.pairingState.value as? AdbPairingState.Connected
        val tunnelReady = connection != null && tunnel.isTunnelTransportOperational()
        val shellPort = connection?.port?.takeIf { tunnelReady && it in 1024..65535 }
        val shellTransport = connection?.transport?.takeIf { shellPort != null }
        val legacyReady = shellTransport == AdbConnectionTransport.LEGACY_RSA
        val tlsReady = shellTransport == AdbConnectionTransport.TLS

        val rootResult = when (preferred) {
            AuthorizationChannelPolicy.PreferredChannel.ROOT ->
                rootEvidence(shouldProbe = probeRoot && autoRootPreviouslyAuthorized)
            AuthorizationChannelPolicy.PreferredChannel.AUTO ->
                rootEvidence(shouldProbe = probeRoot && autoRootPreviouslyAuthorized)
            else -> null
        }
        val ready = rootResult?.available == true && rootResult.uid == 0
        val mode = AuthorizationChannelPolicy.resolveAuthorizationMode(
            preferred,
            AuthorizationChannelPolicy.Channels(
                rootAvailable = ready,
                shellLegacyVerified = legacyReady,
                shellTlsVerified = tlsReady,
            ),
        )
        return Resolution(mode, rootResult, shellPort, shellTransport)
    }

    private suspend fun rootEvidence(shouldProbe: Boolean): RootProbeResult? {
        if (!shouldProbe) return rootEngine.cachedVerifiedAuthorization()
        return try {

            rootEngine.probe(forceRefresh = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {

            null
        }
    }
}
