package com.thapp.gamebooster.engines.authorization

import android.os.Build
import com.thapp.gamebooster.R
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbConnectionTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbLocalTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelOrchestrator
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelState
import com.thapp.gamebooster.infrastructure.adb_wireless.RemoteInputPairingService
import com.thapp.gamebooster.privileged.command.SystemCommand
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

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
    private val transport: AdbLocalTransport,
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
        val result = transport.executeReadOnly(port, SystemCommand.Identity, IDENTITY_TIMEOUT_MS)
        if (result.exitCode == 0 && hasExactShellIdentity(result.output)) {
            null
        } else {
            pairing.invalidateVerifiedConnection(
                port,
                tunnel.getString(R.string.adb_usecase_uid_not_confirmed_reason),
                authorizationRevoked = true,
            )
            tunnel.getString(R.string.adb_usecase_uid_not_confirmed)
        }
    } catch (_: TimeoutCancellationException) {
        pairing.invalidateVerifiedConnection(port, tunnel.getString(R.string.adb_usecase_channel_interrupted))
        tunnel.getString(R.string.adb_usecase_channel_interrupted)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SecurityException) {
        pairing.invalidateVerifiedConnection(
            port,
            tunnel.getString(R.string.adb_usecase_shell_identity_denied),
            authorizationRevoked = true,
        )
        tunnel.getString(R.string.adb_usecase_shell_identity_denied)
    } catch (_: IOException) {
        pairing.invalidateVerifiedConnection(port, tunnel.getString(R.string.adb_usecase_channel_interrupted))
        tunnel.getString(R.string.adb_usecase_channel_interrupted)
    } catch (error: Exception) {
        val reason = tunnel.getString(R.string.adb_usecase_verification_failed, error.javaClass.simpleName)
        pairing.invalidateVerifiedConnection(port, reason)
        reason
    }
}
