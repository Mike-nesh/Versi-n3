package com.thapp.gamebooster.privileged.adb

import android.content.Context
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.StringRes
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class NativePairResult(
    val statusCode: Int,
    val guid: String?,
) {
    val isSuccess: Boolean get() = statusCode == NativeAdbCore.ERR_OK && !guid.isNullOrBlank()
}

data class NativeConnectResult(
    val statusCode: Int,
    val generation: Long,
) {
    val isSuccess: Boolean get() = statusCode == NativeAdbCore.ERR_OK && generation > 0L
}

data class NativeVerifyResult(
    val statusCode: Int,
    val verified: Boolean,
)

data class NativeShellResult(
    val statusCode: Int,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
) {
    val isTransportOk: Boolean get() = statusCode == NativeAdbCore.ERR_OK
    val isSuccess: Boolean get() = isTransportOk && exitCode == 0
    val timedOut: Boolean get() = statusCode == NativeAdbCore.ERR_TIMEOUT
}

data class NativeDaemonDeployResult(
    val statusCode: Int,
    val statusOrReason: String,
) {
    val isSuccess: Boolean get() = statusCode == NativeAdbCore.ERR_OK
}

enum class NativeDaemonOwner {
    ABSENT,
    SHELL,
    ROOT,
    ACCESS_DENIED,
    UNVERIFIED,
}

data class NativeDaemonProbeResult(
    val owner: NativeDaemonOwner,
    val status: String,
)

@Singleton
class NativeAdbCore @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val handleLock = Any()
    @Volatile private var handle: Long = 0L

    fun isAvailable(): Boolean = isLibraryLoaded && ensureHandle() != 0L

    internal fun getString(@StringRes resId: Int, vararg formatArgs: Any): String =
        if (formatArgs.isEmpty()) context.getString(resId)
        else context.getString(resId, *formatArgs)

    fun hasSavedPairing(): Boolean {
        val h = ensureHandle()
        return h != 0L && nativeHasSavedPairing(h)
    }

    fun canAutoReconnect(): Boolean {
        val h = ensureHandle()
        return h != 0L && nativeCanAutoReconnect(h, System.currentTimeMillis(), currentBootCount())
    }

    fun connectionBlocker(): Int {
        val h = ensureHandle()
        if (h == 0L) return BLOCKER_NO_PAIRING
        return nativeConnectionBlocker(h, System.currentTimeMillis(), currentBootCount())
    }

    fun lastVerifiedPort(): Int? {
        val h = ensureHandle()
        if (h == 0L) return null
        return nativeLastVerifiedPort(h).takeIf { it in MIN_ADB_PORT..MAX_ADB_PORT }
    }

    fun isConnected(): Boolean {
        val h = ensureHandle()
        return h != 0L && nativeIsConnected(h)
    }

    fun activePort(): Int? {
        val h = ensureHandle()
        if (h == 0L) return null
        return nativeActivePort(h).takeIf { it in MIN_ADB_PORT..MAX_ADB_PORT }
    }

    fun activeGeneration(): Long {
        val h = ensureHandle()
        return if (h == 0L) 0L else nativeActiveGeneration(h)
    }

    fun activeIsTls(): Boolean {
        val h = ensureHandle()
        return h != 0L && nativeActiveIsTls(h)
    }

    suspend fun pair(port: Int, sixDigitCode: CharArray): NativePairResult = withContext(Dispatchers.IO) {
        val codeBytes = ByteArray(sixDigitCode.size)
        try {
            if (port !in MIN_ADB_PORT..MAX_ADB_PORT ||
                sixDigitCode.size != PAIRING_CODE_LEN ||
                sixDigitCode.any { it !in '0'..'9' }
            ) {
                return@withContext NativePairResult(ERR_INVALID_INPUT, null)
            }
            for (i in sixDigitCode.indices) {
                codeBytes[i] = sixDigitCode[i].code.toByte()
            }
            val h = ensureHandle()
            if (h == 0L) {
                return@withContext NativePairResult(ERR_VAULT_CRYPTO, null)
            }
            val outErr = IntArray(1) { ERR_INVALID_INPUT }
            val guidBytes = nativePair(
                h,
                port,
                codeBytes,
                System.currentTimeMillis(),
                currentBootCount(),
                outErr,
            )
            val guid = guidBytes?.takeIf { it.isNotEmpty() }?.decodeToString()
            NativePairResult(outErr[0], guid)
        } finally {
            codeBytes.fill(0)
            sixDigitCode.fill('\u0000')
        }
    }

    suspend fun connectTls(port: Int): NativeConnectResult = withContext(Dispatchers.IO) {
        if (port !in MIN_ADB_PORT..MAX_ADB_PORT) {
            return@withContext NativeConnectResult(ERR_INVALID_INPUT, 0L)
        }
        val h = ensureHandle()
        if (h == 0L) {
            return@withContext NativeConnectResult(ERR_VAULT_CRYPTO, 0L)
        }
        val outGen = LongArray(1)
        val status = nativeConnectTls(h, port, System.currentTimeMillis(), currentBootCount(), outGen)
        NativeConnectResult(status, outGen[0])
    }

    suspend fun connectLegacy(port: Int): NativeConnectResult = withContext(Dispatchers.IO) {
        if (port !in MIN_ADB_PORT..MAX_ADB_PORT) {
            return@withContext NativeConnectResult(ERR_INVALID_INPUT, 0L)
        }
        val h = ensureHandle()
        if (h == 0L) {
            return@withContext NativeConnectResult(ERR_VAULT_CRYPTO, 0L)
        }
        val outGen = LongArray(1)
        val status = nativeConnectLegacy(h, port, outGen)
        NativeConnectResult(status, outGen[0])
    }

    suspend fun verifyConnection(): NativeVerifyResult = withContext(Dispatchers.IO) {
        val h = ensureHandle()
        if (h == 0L) {
            return@withContext NativeVerifyResult(ERR_STREAM_CLOSED, false)
        }
        val outVerified = BooleanArray(1)
        val status = nativeVerifyConnection(h, outVerified)
        NativeVerifyResult(status, status == ERR_OK && outVerified[0])
    }

    suspend fun execShell(
        command: String,
        timeoutMillis: Long = 5_000L,
        maxOutputBytes: Int = 16_384,
    ): NativeShellResult = withContext(Dispatchers.IO) {
        if (command.isEmpty() || command.length > MAX_SHELL_CMD_LEN ||
            timeoutMillis !in MIN_SHELL_TIMEOUT_MS..MAX_SHELL_TIMEOUT_MS ||
            maxOutputBytes !in MIN_OUTPUT_BYTES..MAX_OUTPUT_BYTES
        ) {
            return@withContext NativeShellResult(ERR_INVALID_INPUT, -1, "", "invalid-shell-args")
        }
        val h = ensureHandle()
        if (h == 0L) {
            return@withContext NativeShellResult(ERR_STREAM_CLOSED, -1, "", "native-adb-unavailable")
        }
        val outCodes = IntArray(2) { ERR_INVALID_INPUT }
        val pair = nativeExecShell(
            h,
            command.encodeToByteArray(),
            timeoutMillis,
            maxOutputBytes,
            outCodes,
        )
        val status = outCodes[0]
        val exitCode = outCodes[1]
        if (status != ERR_OK || pair == null || pair.size != 2) {
            return@withContext NativeShellResult(status, exitCode, "", "")
        }
        NativeShellResult(
            statusCode = ERR_OK,
            exitCode = exitCode,
            stdout = pair[0].decodeToString(),
            stderr = pair[1].decodeToString(),
        )
    }

    suspend fun deployAndStartDaemon(
        localPath: String,
        abi: String,
        sha256: String,
        inNativeLibDir: Boolean,
        clientUid: Int,
    ): NativeDaemonDeployResult = withContext(Dispatchers.IO) {
        val h = ensureHandle()
        if (h == 0L) {
            return@withContext NativeDaemonDeployResult(ERR_STREAM_CLOSED, "Native ADB core unavailable.")
        }
        val outErr = IntArray(1) { ERR_INVALID_INPUT }
        val bytes = nativeDeployDaemon(
            h,
            localPath.encodeToByteArray(),
            abi.encodeToByteArray(),
            sha256.encodeToByteArray(),
            inNativeLibDir,
            clientUid,
            outErr,
        )
        val text = bytes?.decodeToString().orEmpty()
        NativeDaemonDeployResult(outErr[0], text)
    }

    suspend fun probeDaemon(clientUid: Int): NativeDaemonProbeResult = withContext(Dispatchers.IO) {
        val h = ensureHandle()
        if (h == 0L) {
            return@withContext NativeDaemonProbeResult(NativeDaemonOwner.UNVERIFIED, "")
        }
        val outState = IntArray(1) { 4 }
        val bytes = nativeProbeDaemon(h, clientUid, outState)
        val owner = when (outState[0]) {
            0 -> NativeDaemonOwner.ABSENT
            1 -> NativeDaemonOwner.SHELL
            2 -> NativeDaemonOwner.ROOT
            3 -> NativeDaemonOwner.ACCESS_DENIED
            else -> NativeDaemonOwner.UNVERIFIED
        }
        NativeDaemonProbeResult(owner, bytes?.decodeToString().orEmpty())
    }

    fun disconnect() {
        val h = handle
        if (h != 0L) {
            nativeDisconnect(h)
        }
    }

    private fun ensureHandle(): Long {
        val existing = handle
        if (existing != 0L) return existing
        if (!isLibraryLoaded) return 0L
        return synchronized(handleLock) {
            if (handle != 0L) return@synchronized handle
            val dir = File(context.noBackupFilesDir, VAULT_DIR_NAME)
            if (!dir.isDirectory && !dir.mkdirs()) return@synchronized 0L
            val vaultFile = File(dir, VAULT_FILE_NAME)
            val kek = runCatching { loadOrCreateVaultKek(File(dir, KEK_FILE_NAME)) }.getOrNull()
                ?: return@synchronized 0L
            try {
                val outErr = IntArray(1) { ERR_INVALID_INPUT }
                val opened = nativeOpenEngine(
                    vaultFile.absolutePath.encodeToByteArray(),
                    kek,
                    outErr,
                )
                if (opened != 0L && outErr[0] == ERR_OK) {
                    handle = opened
                }
                handle
            } finally {
                kek.fill(0)
            }
        }
    }

    private fun loadOrCreateVaultKek(kekFile: File): ByteArray {
        if (kekFile.isFile) {
            val raw = kekFile.readBytes()
            if (raw.size <= KEK_IV_LEN + GCM_TAG_BYTES) {
                throw GeneralSecurityException("Corrupt wrapped vault KEK")
            }
            val iv = raw.copyOfRange(0, KEK_IV_LEN)
            val ct = raw.copyOfRange(KEK_IV_LEN, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keystoreWrappingKey(), GCMParameterSpec(128, iv))
            cipher.updateAAD(KEK_AAD)
            val unwrapped = cipher.doFinal(ct)
            if (unwrapped.size != VAULT_KEK_LEN) {
                unwrapped.fill(0)
                throw GeneralSecurityException("Unexpected unwrapped vault KEK size")
            }
            return unwrapped
        }

        val fresh = ByteArray(VAULT_KEK_LEN)
        SecureRandom().nextBytes(fresh)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keystoreWrappingKey())
        cipher.updateAAD(KEK_AAD)
        val encrypted = cipher.doFinal(fresh)
        val iv = cipher.iv
        if (iv == null || iv.size != KEK_IV_LEN) {
            fresh.fill(0)
            throw GeneralSecurityException("Invalid AES-GCM IV generated by Keystore")
        }

        val tmp = File(kekFile.parentFile, ".kek.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(iv)
                out.write(encrypted)
                out.fd.sync()
            }
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(kekFile)) {
                throw GeneralSecurityException("Atomic vault KEK persistence failed")
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        return fresh
    }

    private fun keystoreWrappingKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEYSTORE_KEK_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_KEK_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(false)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }
            .generateKey()
    }

    private fun currentBootCount(): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    companion object {
        const val ERR_OK = 0
        const val ERR_INVALID_INPUT = -1
        const val ERR_VAULT_IO = -2
        const val ERR_VAULT_CRYPTO = -3
        const val ERR_VAULT_CORRUPT = -4
        const val ERR_PAIRING_REQUIRED = -5
        const val ERR_ENROLLMENT_EXPIRED = -6
        const val ERR_SERVER_IDENTITY_CHANGED = -7
        const val ERR_RATE_LIMITED = -8
        const val ERR_SPAKE2_FAILED = -9
        const val ERR_TLS_HANDSHAKE = -10
        const val ERR_TLS_EXPORTER = -11
        const val ERR_PROTOCOL = -12
        const val ERR_CHECKSUM = -13
        const val ERR_AUTH_REJECTED = -14
        const val ERR_STREAM_LIMIT = -15
        const val ERR_STREAM_CLOSED = -16
        const val ERR_TIMEOUT = -17
        const val ERR_CONNECT_REFUSED = -18
        const val ERR_IO = -19
        const val ERR_OUTPUT_LIMIT = -20
        const val ERR_SYNC_REJECTED = -21
        const val ERR_DAEMON = -22

        const val BLOCKER_NONE = 0
        const val BLOCKER_NO_PAIRING = 1
        const val BLOCKER_ENROLLMENT_EXPIRED = 2

        private const val MIN_ADB_PORT = 1_024
        private const val MAX_ADB_PORT = 65_535
        private const val PAIRING_CODE_LEN = 6
        private const val MAX_SHELL_CMD_LEN = 2_000
        private const val MIN_SHELL_TIMEOUT_MS = 250L
        private const val MAX_SHELL_TIMEOUT_MS = 120_000L
        private const val MIN_OUTPUT_BYTES = 128
        private const val MAX_OUTPUT_BYTES = 262_144

        private const val VAULT_DIR_NAME = "gb_adb_rust_vault_v1"
        private const val VAULT_FILE_NAME = "identity.vault"
        private const val KEK_FILE_NAME = "kek.wrapped"
        private const val KEYSTORE_KEK_ALIAS = "gb_adb_rust_vault_kek_v1"
        private const val VAULT_KEK_LEN = 32
        private const val KEK_IV_LEN = 12
        private const val GCM_TAG_BYTES = 16
        private val KEK_AAD = "com.thapp.gamebooster/adb-rust-kek-v1".encodeToByteArray()

        @JvmField
        val isLibraryLoaded: Boolean = runCatching {
            System.loadLibrary("gb_vpn_core")
            true
        }.getOrDefault(false)

        @JvmStatic
        external fun nativeOpenEngine(
            vaultPath: ByteArray,
            kek: ByteArray,
            outError: IntArray,
        ): Long

        @JvmStatic
        external fun nativeDestroyEngine(handle: Long)

        @JvmStatic
        external fun nativeHasSavedPairing(handle: Long): Boolean

        @JvmStatic
        external fun nativeCanAutoReconnect(
            handle: Long,
            nowWallMs: Long,
            bootCount: Int,
        ): Boolean

        @JvmStatic
        external fun nativeConnectionBlocker(
            handle: Long,
            nowWallMs: Long,
            bootCount: Int,
        ): Int

        @JvmStatic
        external fun nativeLastVerifiedPort(handle: Long): Int

        @JvmStatic
        external fun nativeIsConnected(handle: Long): Boolean

        @JvmStatic
        external fun nativeActivePort(handle: Long): Int

        @JvmStatic
        external fun nativeActiveGeneration(handle: Long): Long

        @JvmStatic
        external fun nativeActiveIsTls(handle: Long): Boolean

        @JvmStatic
        external fun nativePair(
            handle: Long,
            port: Int,
            codeAscii: ByteArray,
            nowWallMs: Long,
            bootCount: Int,
            outError: IntArray,
        ): ByteArray?

        @JvmStatic
        external fun nativeConnectTls(
            handle: Long,
            port: Int,
            nowWallMs: Long,
            bootCount: Int,
            outGeneration: LongArray,
        ): Int

        @JvmStatic
        external fun nativeConnectLegacy(
            handle: Long,
            port: Int,
            outGeneration: LongArray,
        ): Int

        @JvmStatic
        external fun nativeVerifyConnection(
            handle: Long,
            outVerified: BooleanArray,
        ): Int

        @JvmStatic
        external fun nativeExecShell(
            handle: Long,
            commandUtf8: ByteArray,
            timeoutMs: Long,
            maxOutputBytes: Int,
            outCodes: IntArray,
        ): Array<ByteArray>?

        @JvmStatic
        external fun nativeDeployDaemon(
            handle: Long,
            localPathUtf8: ByteArray,
            abiUtf8: ByteArray,
            sha256Utf8: ByteArray,
            inNativeLibDir: Boolean,
            clientUid: Int,
            outError: IntArray,
        ): ByteArray?

        @JvmStatic
        external fun nativeProbeDaemon(
            handle: Long,
            clientUid: Int,
            outState: IntArray,
        ): ByteArray?

        @JvmStatic
        external fun nativeDisconnect(handle: Long)
    }
}
