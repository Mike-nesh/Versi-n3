package com.thapp.gamebooster.infrastructure.adb_wireless

import android.os.Build
import android.util.Log
import com.thapp.gamebooster.privileged.R
import com.thapp.gamebooster.privileged.adb.hasChangedAdbServerIdentity
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex

sealed interface AdbPairingState {
    data object Unpaired : AdbPairingState
    data object Pairing : AdbPairingState
    data object Connecting : AdbPairingState
    data object PairedAwaitingConnection : AdbPairingState
    data class Connected(
        val port: Int,
        val transport: AdbConnectionTransport = AdbConnectionTransport.TLS,
    ) : AdbPairingState
    data class Failure(val reason: String) : AdbPairingState
    data class AuthorizationRevoked(val reason: String) : AdbPairingState
    data class Unsupported(val reason: String) : AdbPairingState
}

enum class AdbConnectionTransport {
    LEGACY_RSA,
    TLS,
}

internal fun stateAfterProcessRestart(savedIdentity: Boolean): AdbPairingState =
    if (savedIdentity) AdbPairingState.PairedAwaitingConnection
    else AdbPairingState.Unpaired

@Singleton
class RemoteInputPairingService @Inject constructor(
    private val handshake: AdbTls13Handshake,
    private val vault: AdbKeyStoreVault,
) {
    private val operationMutex = Mutex()

    private val state = MutableStateFlow<AdbPairingState>(
        stateAfterProcessRestart(!vault.pairedGuid().isNullOrBlank()),
    )
    val pairingState = state.asStateFlow()

    fun hasSavedPairing(): Boolean = !vault.pairedGuid().isNullOrBlank()

    fun canAutomaticallyReconnect(): Boolean =
        hasSavedPairing() &&
            (vault.pinnedServerFingerprint() != null || vault.isInitialEnrollmentWindowOpen())

    fun lastVerifiedPort(): Int? = vault.lastVerifiedConnectionPort()

    fun markWirelessUnavailable() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val current = state.value
        val isLiveTls = current is AdbPairingState.Connected &&
            current.transport == AdbConnectionTransport.TLS
        if (isLiveTls || current == AdbPairingState.Connecting) {
            state.value = stateAfterProcessRestart(hasSavedPairing())
        }
    }

    suspend fun pairExplicitly(pairingPort: Int, oneTimeCode: CharArray): Boolean {
        if (!operationMutex.tryLock()) {
            oneTimeCode.fill('\u0000')
            error("An ADB operation is already in progress")
        }
        return try {
            pairExplicitlyLocked(pairingPort, oneTimeCode)
        } finally {
            oneTimeCode.fill('\u0000')
            operationMutex.unlock()
        }
    }

    private suspend fun pairExplicitlyLocked(pairingPort: Int, oneTimeCode: CharArray): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            oneTimeCode.fill('\u0000')
            state.value = AdbPairingState.Unsupported(
                vault.getString(R.string.adb_pairing_requires_android_11),
            )
            return false
        }
        state.value = AdbPairingState.Pairing
        return try {
            if (handshake.pairWithCode(pairingPort, oneTimeCode)) {
                state.value = AdbPairingState.PairedAwaitingConnection
                true
            } else {
                state.value = AdbPairingState.Failure(
                    vault.getString(R.string.adb_pairing_rejected),
                )
                false
            }
        } catch (cancelled: CancellationException) {
            state.value = stateAfterProcessRestart(hasSavedPairing())
            throw cancelled
        } catch (error: Exception) {

            val explanation = when (error) {
                is ConnectException ->
                    vault.getString(R.string.adb_pairing_error_port_closed)
                is SocketTimeoutException ->
                    vault.getString(R.string.adb_pairing_error_timeout)
                is SSLHandshakeException ->
                    vault.getString(R.string.adb_pairing_error_tls_handshake)
                is EOFException ->
                    vault.getString(R.string.adb_pairing_error_eof)
                is IOException -> if (
                    error.message?.contains("SPAKE2") == true ||
                    error.message?.contains("decrypt", ignoreCase = true) == true
                ) {
                    vault.getString(R.string.adb_pairing_error_code_mismatch)
                } else {
                    vault.getString(
                        R.string.adb_pairing_error_exchange_failed,
                        error.javaClass.simpleName,
                    )
                }
                is IllegalStateException -> if (
                    error.message?.contains("rate-limited") == true
                ) {
                    vault.getString(R.string.adb_pairing_error_rate_limited)
                } else {
                    vault.getString(R.string.adb_pairing_error_identity_prep)
                }
                else -> vault.getString(
                    R.string.adb_pairing_error_generic,
                    error.javaClass.simpleName,
                )
            }

            Log.w("GameBoosterAdbPairing", "Native pairing failed: ${error.javaClass.simpleName}")
            state.value = AdbPairingState.Failure(explanation)
            false
        } finally {
            oneTimeCode.fill('\u0000')
        }
    }

    suspend fun connectExplicitly(connectPort: Int): Boolean {
        if (!operationMutex.tryLock()) return false
        return try {
            connectExplicitlyLocked(connectPort)
        } finally {
            operationMutex.unlock()
        }
    }

    private suspend fun connectExplicitlyLocked(connectPort: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            state.value = AdbPairingState.Unsupported(
                vault.getString(R.string.adb_connect_requires_android_11),
            )
            return false
        }
        handshake.connectionBlocker()?.let { reason ->
            state.value = AdbPairingState.Failure(reason)
            return false
        }
        if (state.value !is AdbPairingState.Connected) {
            state.value = AdbPairingState.Connecting
        }
        return try {
            val verified = handshake.verifiedShellConnection(connectPort)
            if (verified) {

                vault.rememberVerifiedConnectionPort(connectPort)
            }
            state.value = if (verified) {
                AdbPairingState.Connected(connectPort, AdbConnectionTransport.TLS)
            } else {
                AdbPairingState.Failure(
                    vault.getString(R.string.adb_connect_shell_uid_unconfirmed),
                )
            }
            verified
        } catch (cancelled: CancellationException) {
            state.value = stateAfterProcessRestart(hasSavedPairing())
            throw cancelled
        } catch (error: Exception) {
            val explanation = when (error) {
                is ConnectException ->
                    vault.getString(R.string.adb_connect_error_port_closed)
                is SocketTimeoutException ->
                    vault.getString(R.string.adb_connect_error_timeout)
                is SSLHandshakeException -> if (error.hasChangedAdbServerIdentity()) {
                    vault.getString(R.string.adb_connect_error_server_identity_changed)
                } else {
                    vault.getString(R.string.adb_connect_error_tls_rejected)
                }
                is SecurityException ->
                    vault.getString(R.string.adb_connect_error_security)
                else ->
                    vault.getString(R.string.adb_connect_error_generic)
            }
            state.value = if (
                error is SecurityException ||
                (error is SSLHandshakeException && error.hasChangedAdbServerIdentity())
            ) {
                AdbPairingState.AuthorizationRevoked(explanation)
            } else {
                AdbPairingState.Failure(explanation)
            }
            false
        }
    }

    suspend fun connectLegacyExplicitly(connectPort: Int): Boolean {
        if (!operationMutex.tryLock()) return false
        return try {
            connectLegacyExplicitlyLocked(connectPort)
        } finally {
            operationMutex.unlock()
        }
    }

    private suspend fun connectLegacyExplicitlyLocked(connectPort: Int): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            state.value = AdbPairingState.Unsupported(
                vault.getString(R.string.adb_legacy_only_android_7_10),
            )
            return false
        }
        require(connectPort in MIN_ADB_PORT..MAX_ADB_PORT)
        if (state.value !is AdbPairingState.Connected) {
            state.value = AdbPairingState.Connecting
        }
        return try {
            val verified = handshake.verifiedLegacyShellConnection(connectPort)
            state.value = if (verified) {
                AdbPairingState.Connected(connectPort, AdbConnectionTransport.LEGACY_RSA)
            } else {
                AdbPairingState.Failure(
                    vault.getString(R.string.adb_legacy_shell_uid_unconfirmed),
                )
            }
            verified
        } catch (cancelled: CancellationException) {
            state.value = stateAfterProcessRestart(hasSavedPairing())
            throw cancelled
        } catch (error: Exception) {
            val reason = when (error) {
                is ConnectException ->
                    vault.getString(R.string.adb_legacy_error_port_unavailable)
                is SocketTimeoutException ->
                    vault.getString(R.string.adb_legacy_error_timeout)
                is SecurityException ->
                    vault.getString(R.string.adb_legacy_error_rsa_denied)
                else -> vault.getString(
                    R.string.adb_legacy_error_generic,
                    error.javaClass.simpleName,
                )
            }
            state.value = if (error is SecurityException) {
                AdbPairingState.AuthorizationRevoked(reason)
            } else {
                AdbPairingState.Failure(reason)
            }
            false
        }
    }

    fun invalidateVerifiedConnection(
        expectedPort: Int,
        reason: String,
        authorizationRevoked: Boolean = false,
    ) {
        val current = state.value as? AdbPairingState.Connected ?: return
        if (current.port != expectedPort) return
        state.compareAndSet(
            current,
            if (authorizationRevoked) {
                AdbPairingState.AuthorizationRevoked(reason.take(MAX_REASON_LENGTH))
            } else {
                AdbPairingState.Failure(reason.take(MAX_REASON_LENGTH))
            },
        )
    }

    suspend fun recheckExistingConnection(): Boolean {
        if (state.value !is AdbPairingState.Connected) return false
        if (!operationMutex.tryLock()) return true
        return try {
            recheckExistingConnectionLocked()
        } finally {
            operationMutex.unlock()
        }
    }

    private suspend fun recheckExistingConnectionLocked(): Boolean {
        val current = state.value as? AdbPairingState.Connected ?: return false
        return try {
            val verified = if (current.transport == AdbConnectionTransport.TLS) {
                handshake.verifiedShellConnection(current.port)
            } else {
                handshake.verifiedLegacyShellConnection(current.port)
            }
            if (!verified) {
                invalidateVerifiedConnection(
                    current.port,
                    vault.getString(R.string.adb_recheck_shell_uid_lost),
                    authorizationRevoked = true,
                )
            }
            verified
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val revoked = error is SecurityException ||
                (error is SSLHandshakeException && error.hasChangedAdbServerIdentity())
            invalidateVerifiedConnection(
                current.port,
                if (revoked) vault.getString(R.string.adb_recheck_identity_changed)
                else vault.getString(R.string.adb_recheck_channel_lost),
                authorizationRevoked = revoked,
            )
            false
        }
    }

    fun disconnect() {
        state.value = AdbPairingState.Unpaired
    }

    fun isOperationInProgress(): Boolean =
        operationMutex.isLocked ||
            state.value is AdbPairingState.Pairing ||
            state.value is AdbPairingState.Connecting

    private companion object {
        const val MIN_ADB_PORT = 1_024
        const val MAX_ADB_PORT = 65_535
        const val MAX_REASON_LENGTH = 180
    }
}
