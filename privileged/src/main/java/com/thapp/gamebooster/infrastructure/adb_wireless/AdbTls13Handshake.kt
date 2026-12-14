package com.thapp.gamebooster.infrastructure.adb_wireless

import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.thapp.gamebooster.privileged.R
import com.thapp.gamebooster.privileged.adb.AdbClientEngine
import com.thapp.gamebooster.privileged.adb.AdbPairingProtocol
import com.thapp.gamebooster.privileged.adb.AdbShellV2
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class AdbTls13Handshake @Inject constructor(
    private val vault: AdbKeyStoreVault,
    private val engine: AdbClientEngine,
) {
    @Volatile private var lastAttempt = 0L
    private val identityOperation = Mutex()

    suspend fun pairWithCode(port: Int, code: CharArray): Boolean = try {
        identityOperation.withLock {
            withContext(Dispatchers.IO) { pairWithCodeLocked(port, code) }
        }
    } finally {

        code.fill('\u0000')
    }

    private fun pairWithCodeLocked(port: Int, code: CharArray): Boolean {

        vault.clearInitialEnrollmentWindow()
        require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        require(
            port in MIN_ADB_PORT..MAX_ADB_PORT &&
                code.size == PAIRING_CODE_LENGTH &&
                code.all { it in '0'..'9' },
        )
        val identity = vault.identity
        try {
            val now = SystemClock.elapsedRealtime()
            synchronized(this@AdbTls13Handshake) {
                check(lastAttempt == 0L || now - lastAttempt >= MIN_PAIR_INTERVAL_MS) {
                    "Pairing attempts are rate-limited"
                }
                lastAttempt = now
            }
            identity.beginExplicitPairingAttempt()
            vault.ensureReady()
            val guid = try {
                pairOnce(port, code)
            } catch (handshake: SSLHandshakeException) {

                if (identity.usingPortableCredential()) throw handshake
                identity.tryPortableIdentityForExplicitPairing()
                try {
                    pairOnce(port, code)
                } catch (retryFailure: Exception) {
                    retryFailure.addSuppressed(handshake)
                    throw retryFailure
                }
            }

            vault.completeKeyPairing(guid)
            return true
        } finally {
            identity.endExplicitPairingAttempt()
            code.fill('\u0000')
        }
    }

    private fun pairOnce(port: Int, code: CharArray): String {
        val socket = Socket()
        var ssl: SSLSocket? = null
        var phase = "TCP"
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.soTimeout = PAIRING_SO_TIMEOUT_MS
            socket.connect(InetSocketAddress("127.0.0.1", port), TCP_CONNECT_TIMEOUT_MS)
            phase = "TLS_SETUP"

            ssl = vault.identity.sslContext(null).socketFactory
                .createSocket(socket, "localhost", port, true) as SSLSocket
            ssl.enabledProtocols = arrayOf("TLSv1.3")
            ssl.tcpNoDelay = true
            ssl.soTimeout = PAIRING_SO_TIMEOUT_MS
            ssl.useClientMode = true
            phase = "TLS_HANDSHAKE"
            ssl.startHandshake()
            if (ssl.session.protocol != "TLSv1.3") {
                throw IOException("ADB pairing TLS 1.3 required")
            }
            phase = "TLS_EXPORTER"
            val exporter = vault.identity.exporter(ssl)
            phase = "SPAKE2_PEER_INFO"
            return AdbPairingProtocol.pair(
                ssl.inputStream,
                ssl.outputStream,
                code,
                exporter,
                vault.identity.publicKeyText(),
            )
        } catch (error: Exception) {

            Log.w(
                "GameBoosterAdbPairing",
                "Stage=$phase cause=${error.javaClass.simpleName}",
            )
            throw error
        } finally {
            runCatching { ssl?.close() }
            runCatching { socket.close() }
        }
    }

    suspend fun connectSession(port: Int): AdbClientEngine.Session =
        identityOperation.withLock {
            withContext(Dispatchers.IO) {
                require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                require(port in MIN_ADB_PORT..MAX_ADB_PORT)
                vault.ensureReady()
                check(!vault.pairedGuid().isNullOrBlank()) { "ADB pairing required" }
                val pin = vault.pinnedServerFingerprint()
                val enrolling = pin == null && vault.isInitialEnrollmentWindowOpen()
                if (pin == null && !enrolling) {
                    throw SecurityException("ADB STLS server has not been enrolled")
                }
                val ctx = vault.identity.sslContext(pin)
                val session = engine.connectPairedTls(port, ctx, pin)
                if (enrolling) {
                    try {
                        val proof = AdbShellV2.executeAdbShellV2Command(session, "id -u", SHELL_PROOF_TIMEOUT_MS)
                        if (proof.exitCode != 0 || proof.stdout.trim() != "2000") {
                            throw SecurityException("ADB server did not prove shell uid")
                        }
                        vault.pinVerifiedServer(
                            session.serverCertificateSha256
                                ?: throw SecurityException("Missing ADB server certificate"),
                        )
                    } catch (failure: Exception) {
                        session.close()
                        throw failure
                    }
                }
                session
            }
        }

    suspend fun verifiedShellConnection(port: Int): Boolean = withContext(Dispatchers.IO) {
        connectSession(port).use { session ->
            val result = AdbShellV2.executeAdbShellV2Command(session, "id -u", SHELL_PROOF_TIMEOUT_MS)
            result.exitCode == 0 && result.stdout.trim() == "2000"
        }
    }

    suspend fun verifiedLegacyShellConnection(port: Int): Boolean =
        identityOperation.withLock {
            withContext(Dispatchers.IO) {
                require(Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    "Legacy ADB RSA is limited to Android 7–10"
                }
                require(port in MIN_ADB_PORT..MAX_ADB_PORT)
                engine.connectLegacyLoopback(port, TCP_CONNECT_TIMEOUT_MS).use { session ->
                    val result = AdbShellV2.executeAdbShellV2Command(session, "id -u", SHELL_PROOF_TIMEOUT_MS)
                    result.exitCode == 0 && result.stdout.trim() == "2000"
                }
            }
        }

    fun connectionBlocker(): String? {
        if (vault.pairedGuid().isNullOrBlank()) {
            return vault.getString(R.string.adb_blocker_no_validated_pairing)
        }
        if (vault.pinnedServerFingerprint() == null && !vault.isInitialEnrollmentWindowOpen()) {
            return vault.getString(R.string.adb_blocker_enrollment_window_expired)
        }
        return null
    }

    private companion object {
        const val MIN_ADB_PORT = 1_024
        const val MAX_ADB_PORT = 65_535
        const val PAIRING_CODE_LENGTH = 6
        const val MIN_PAIR_INTERVAL_MS = 1_500L
        const val TCP_CONNECT_TIMEOUT_MS = 5_000
        const val PAIRING_SO_TIMEOUT_MS = 10_000
        const val SHELL_PROOF_TIMEOUT_MS = 5_000L
    }
}
