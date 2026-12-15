package com.thapp.gamebooster.infrastructure.adb_wireless

import android.os.Build
import android.util.Log
import com.thapp.gamebooster.privileged.R
import com.thapp.gamebooster.privileged.adb.NativeAdbCore
import javax.inject.Inject
import javax.inject.Singleton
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
    private val nativeAdb: NativeAdbCore,
) {
    private val operationMutex = Mutex()

    private val state = MutableStateFlow<AdbPairingState>(
        stateAfterProcessRestart(nativeAdb.hasSavedPairing()),
    )
    val pairingState = state.asStateFlow()

    fun hasSavedPairing(): Boolean = nativeAdb.hasSavedPairing()

    fun canAutomaticallyReconnect(): Boolean = nativeAdb.canAutoReconnect()

    fun lastVerifiedPort(): Int? = nativeAdb.lastVerifiedPort()

    fun markWirelessUnavailable() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val current = state.value
        val isLiveTls = current is AdbPairingState.Connected &&
            current.transport == AdbConnectionTransport.TLS
        if (isLiveTls || current == AdbPairingState.Connecting) {
            nativeAdb.disconnect()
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
                nativeAdb.getString(R.string.adb_pairing_requires_android_11),
            )
            return false
        }
        state.value = AdbPairingState.Pairing
        return try {
            val result = nativeAdb.pair(pairingPort, oneTimeCode)
            if (result.isSuccess) {
                state.value = AdbPairingState.PairedAwaitingConnection
                true
            } else {
                val explanation = mapPairingError(result.statusCode)
                Log.w("GameBoosterAdbPairing", "Native Rust pairing failed: code=${result.statusCode}")
                state.value = AdbPairingState.Failure(explanation)
                false
            }
        } catch (cancelled: CancellationException) {
            state.value = stateAfterProcessRestart(hasSavedPairing())
            throw cancelled
        } catch (error: Exception) {
            Log.w("GameBoosterAdbPairing", "Native Rust pairing exception: ${error.javaClass.simpleName}")
            state.value = AdbPairingState.Failure(
                nativeAdb.getString(R.string.adb_pairing_error_generic, error.javaClass.simpleName),
            )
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
                nativeAdb.getString(R.string.adb_connect_requires_android_11),
            )
            return false
        }
        connectionBlockerMessage()?.let { reason ->
            state.value = AdbPairingState.Failure(reason)
            return false
        }
        if (state.value !is AdbPairingState.Connected) {
            state.value = AdbPairingState.Connecting
        }
        return try {
            val result = nativeAdb.connectTls(connectPort)
            if (result.isSuccess) {
                state.value = AdbPairingState.Connected(connectPort, AdbConnectionTransport.TLS)
                true
            } else {
                val revoked = result.statusCode == NativeAdbCore.ERR_SERVER_IDENTITY_CHANGED ||
                    result.statusCode == NativeAdbCore.ERR_AUTH_REJECTED
                val explanation = mapTlsConnectError(result.statusCode)
                state.value = if (revoked) {
                    AdbPairingState.AuthorizationRevoked(explanation)
                } else {
                    AdbPairingState.Failure(explanation)
                }
                false
            }
        } catch (cancelled: CancellationException) {
            state.value = stateAfterProcessRestart(hasSavedPairing())
            throw cancelled
        } catch (_: Exception) {
            state.value = AdbPairingState.Failure(
                nativeAdb.getString(R.string.adb_connect_error_generic),
            )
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
                nativeAdb.getString(R.string.adb_legacy_only_android_7_10),
            )
            return false
        }
        require(connectPort in MIN_ADB_PORT..MAX_ADB_PORT)
        if (state.value !is AdbPairingState.Connected) {
            state.value = AdbPairingState.Connecting
        }
        return try {
            val result = nativeAdb.connectLegacy(connectPort)
            if (result.isSuccess) {
                state.value = AdbPairingState.Connected(connectPort, AdbConnectionTransport.LEGACY_RSA)
                true
            } else {
                val revoked = result.statusCode == NativeAdbCore.ERR_AUTH_REJECTED
                val reason = mapLegacyConnectError(result.statusCode)
                state.value = if (revoked) {
                    AdbPairingState.AuthorizationRevoked(reason)
                } else {
                    AdbPairingState.Failure(reason)
                }
                false
            }
        } catch (cancelled: CancellationException) {
            state.value = stateAfterProcessRestart(hasSavedPairing())
            throw cancelled
        } catch (error: Exception) {
            state.value = AdbPairingState.Failure(
                nativeAdb.getString(R.string.adb_legacy_error_generic, error.javaClass.simpleName),
            )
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
        nativeAdb.disconnect()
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
            val probe = nativeAdb.verifyConnection()
            if (probe.verified) return true

            val reconnected = if (current.transport == AdbConnectionTransport.TLS) {
                nativeAdb.connectTls(current.port)
            } else {
                nativeAdb.connectLegacy(current.port)
            }
            if (reconnected.isSuccess) {
                true
            } else {
                val revoked = reconnected.statusCode == NativeAdbCore.ERR_AUTH_REJECTED ||
                    reconnected.statusCode == NativeAdbCore.ERR_SERVER_IDENTITY_CHANGED
                invalidateVerifiedConnection(
                    current.port,
                    if (revoked) nativeAdb.getString(R.string.adb_recheck_identity_changed)
                    else nativeAdb.getString(R.string.adb_recheck_channel_lost),
                    authorizationRevoked = revoked,
                )
                false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            invalidateVerifiedConnection(
                current.port,
                nativeAdb.getString(R.string.adb_recheck_channel_lost),
                authorizationRevoked = false,
            )
            false
        }
    }

    fun disconnect() {
        nativeAdb.disconnect()
        state.value = stateAfterProcessRestart(hasSavedPairing())
    }

    fun isOperationInProgress(): Boolean =
        operationMutex.isLocked ||
            state.value is AdbPairingState.Pairing ||
            state.value is AdbPairingState.Connecting

    private fun connectionBlockerMessage(): String? = when (nativeAdb.connectionBlocker()) {
        NativeAdbCore.BLOCKER_NO_PAIRING ->
            nativeAdb.getString(R.string.adb_blocker_no_validated_pairing)
        NativeAdbCore.BLOCKER_ENROLLMENT_EXPIRED ->
            nativeAdb.getString(R.string.adb_blocker_enrollment_window_expired)
        else -> null
    }

    private fun mapPairingError(code: Int): String = when (code) {
        NativeAdbCore.ERR_CONNECT_REFUSED ->
            nativeAdb.getString(R.string.adb_pairing_error_port_closed)
        NativeAdbCore.ERR_TIMEOUT ->
            nativeAdb.getString(R.string.adb_pairing_error_timeout)
        NativeAdbCore.ERR_TLS_HANDSHAKE, NativeAdbCore.ERR_TLS_EXPORTER ->
            nativeAdb.getString(R.string.adb_pairing_error_tls_handshake)
        NativeAdbCore.ERR_STREAM_CLOSED ->
            nativeAdb.getString(R.string.adb_pairing_error_eof)
        NativeAdbCore.ERR_SPAKE2_FAILED ->
            nativeAdb.getString(R.string.adb_pairing_error_code_mismatch)
        NativeAdbCore.ERR_RATE_LIMITED ->
            nativeAdb.getString(R.string.adb_pairing_error_rate_limited)
        NativeAdbCore.ERR_VAULT_CRYPTO, NativeAdbCore.ERR_VAULT_IO, NativeAdbCore.ERR_VAULT_CORRUPT ->
            nativeAdb.getString(R.string.adb_pairing_error_identity_prep)
        NativeAdbCore.ERR_PROTOCOL, NativeAdbCore.ERR_IO ->
            nativeAdb.getString(R.string.adb_pairing_error_exchange_failed, "AdbNative($code)")
        else ->
            nativeAdb.getString(R.string.adb_pairing_rejected)
    }

    private fun mapTlsConnectError(code: Int): String = when (code) {
        NativeAdbCore.ERR_CONNECT_REFUSED ->
            nativeAdb.getString(R.string.adb_connect_error_port_closed)
        NativeAdbCore.ERR_TIMEOUT ->
            nativeAdb.getString(R.string.adb_connect_error_timeout)
        NativeAdbCore.ERR_SERVER_IDENTITY_CHANGED ->
            nativeAdb.getString(R.string.adb_connect_error_server_identity_changed)
        NativeAdbCore.ERR_TLS_HANDSHAKE ->
            nativeAdb.getString(R.string.adb_connect_error_tls_rejected)
        NativeAdbCore.ERR_AUTH_REJECTED ->
            nativeAdb.getString(R.string.adb_connect_shell_uid_unconfirmed)
        NativeAdbCore.ERR_PAIRING_REQUIRED ->
            nativeAdb.getString(R.string.adb_blocker_no_validated_pairing)
        NativeAdbCore.ERR_ENROLLMENT_EXPIRED ->
            nativeAdb.getString(R.string.adb_blocker_enrollment_window_expired)
        NativeAdbCore.ERR_VAULT_CRYPTO, NativeAdbCore.ERR_VAULT_CORRUPT ->
            nativeAdb.getString(R.string.adb_connect_error_security)
        else ->
            nativeAdb.getString(R.string.adb_connect_error_generic)
    }

    private fun mapLegacyConnectError(code: Int): String = when (code) {
        NativeAdbCore.ERR_CONNECT_REFUSED ->
            nativeAdb.getString(R.string.adb_legacy_error_port_unavailable)
        NativeAdbCore.ERR_TIMEOUT ->
            nativeAdb.getString(R.string.adb_legacy_error_timeout)
        NativeAdbCore.ERR_AUTH_REJECTED ->
            nativeAdb.getString(R.string.adb_legacy_error_rsa_denied)
        else ->
            nativeAdb.getString(R.string.adb_legacy_error_generic, "AdbNative($code)")
    }

    private companion object {
        const val MIN_ADB_PORT = 1_024
        const val MAX_ADB_PORT = 65_535
        const val MAX_REASON_LENGTH = 180
    }
}
