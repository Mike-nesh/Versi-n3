package com.thapp.gamebooster.engines.authorization

import android.os.Build
import com.thapp.gamebooster.R
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbConnectionTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelOrchestrator
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelState
import com.thapp.gamebooster.infrastructure.adb_wireless.RemoteInputPairingService
import com.thapp.gamebooster.privileged.adb.NativeAdbCore
import javax.inject.Inject
import kotlinx.coroutines.CancellationException

private const val IDENTITY_TIMEOUT_MS = 5_000L

sealed interface AdbShellConnectionResult {
    data class Verified(
        val port: Int,
        val transport: AdbConnectionTransport,
        val tunnelStarted: Boolean,
        val tunnelState: AdbTunnelState,
    ) : AdbShellConnectionResult

    data class Failed(val reason: String) : AdbShellConnectionResult
}

internal fun hasExactShellIdentity(output: String): Boolean =
    Regex("""^uid=2000(?:\([^\r\n)]*\))?(?:\s|$)""").containsMatchIn(output.trim())

class AdbShellConnectionUseCase @Inject constructor(
    private val pairing: RemoteInputPairingService,
    private val nativeAdb: NativeAdbCore,
    private val tunnel: AdbTunnelOrchestrator,
) {
    suspend operator fun invoke(port: Int): AdbShellConnectionResult {
        require(port in 1024..65535)
        val liveTunnel = tunnel.verifyActiveTunnel()
        val existing = pairing.pairingState.value as? AdbPairingState.Connected
        if (liveTunnel != null && existing != null && existing.port == port) {
            verifyShellIdentity(port)?.let { return AdbShellConnectionResult.Failed(it) }
            return AdbShellConnectionResult.Verified(
                port = existing.port,
                transport = existing.transport,
                tunnelStarted = true,
                tunnelState = liveTunnel,
            )
        }
        val legacy = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
        val connected = if (legacy) {
            pairing.connectLegacyExplicitly(port)
        } else {
            pairing.connectExplicitly(port)
        }
        if (!connected) {
            val reason = when (val state = pairing.pairingState.value) {
                is AdbPairingState.Failure -> state.reason
                is AdbPairingState.AuthorizationRevoked -> state.reason
                is AdbPairingState.Unsupported -> state.reason
                else -> tunnel.getString(R.string.adb_usecase_not_authorized)
            }
            return AdbShellConnectionResult.Failed(reason)
        }

        verifyShellIdentity(port)?.let { return AdbShellConnectionResult.Failed(it) }

        val active = when (val state = pairing.pairingState.value) {
            is AdbPairingState.Connected -> state
            is AdbPairingState.AuthorizationRevoked -> return AdbShellConnectionResult.Failed(
                tunnel.getString(R.string.adb_usecase_permission_revoked),
            )
            else -> return AdbShellConnectionResult.Failed(
                tunnel.getString(R.string.adb_usecase_no_longer_verified),
            )
        }

        val started = tunnel.connectAfterVerifiedPairing(port)
        return AdbShellConnectionResult.Verified(
            port = port,
            transport = active.transport,
            tunnelStarted = started,
            tunnelState = tunnel.state.value,
        )
    }

    private suspend fun verifyShellIdentity(port: Int): String? = try {
        val result = nativeAdb.execShell("id", IDENTITY_TIMEOUT_MS, 1024)
        when {
            result.isSuccess && hasExactShellIdentity(result.stdout) -> null
            result.timedOut -> {
                val msg = tunnel.getString(R.string.adb_usecase_channel_interrupted)
                pairing.invalidateVerifiedConnection(port, msg)
                msg
            }
            result.statusCode == NativeAdbCore.ERR_AUTH_REJECTED ||
                result.statusCode == NativeAdbCore.ERR_SERVER_IDENTITY_CHANGED -> {
                val msg = tunnel.getString(R.string.adb_usecase_shell_identity_denied)
                pairing.invalidateVerifiedConnection(port, msg, authorizationRevoked = true)
                msg
            }
            !result.isTransportOk -> {
                val msg = tunnel.getString(R.string.adb_usecase_channel_interrupted)
                pairing.invalidateVerifiedConnection(port, msg)
                msg
            }
            else -> {
                pairing.invalidateVerifiedConnection(
                    port,
                    tunnel.getString(R.string.adb_usecase_uid_not_confirmed_reason),
                    authorizationRevoked = true,
                )
                tunnel.getString(R.string.adb_usecase_uid_not_confirmed)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        val reason = tunnel.getString(R.string.adb_usecase_verification_failed, error.javaClass.simpleName)
        pairing.invalidateVerifiedConnection(port, reason)
        reason
    }
}
