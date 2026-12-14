package com.thapp.gamebooster.infrastructure.adb_wireless

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import androidx.annotation.StringRes
import com.thapp.gamebooster.privileged.adb.AdbTlsIdentity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AdbKeyStoreVault @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    val identity: AdbTlsIdentity by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AdbTlsIdentity(context)
    }
    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    internal fun getString(@StringRes resId: Int, vararg formatArgs: Any): String =
        context.getStringOrFormat(resId, *formatArgs)

    fun ensureReady() {
        identity.certificate()
    }

    fun pairedGuid(): String? = prefs.getString(KEY_PAIRED_GUID, null)

    fun lastVerifiedConnectionPort(): Int? = prefs.getInt(KEY_LAST_VERIFIED_PORT, -1)
        .takeIf {
            it in MIN_ADB_PORT..MAX_ADB_PORT &&
                !pairedGuid().isNullOrBlank() &&
                pinnedServerFingerprint() != null
        }

    @Synchronized
    fun rememberVerifiedConnectionPort(port: Int) {
        require(port in MIN_ADB_PORT..MAX_ADB_PORT)
        check(!pairedGuid().isNullOrBlank() && pinnedServerFingerprint() != null) {
            "Cannot cache a port before authenticated TLS and shell identity"
        }
        check(prefs.edit().putInt(KEY_LAST_VERIFIED_PORT, port).commit()) {
            "Unable to save verified ADB connection port"
        }
    }

    fun pinnedServerFingerprint(): ByteArray? {
        val encoded = prefs.getString(KEY_SERVER_SHA256, null) ?: return null
        return runCatching { Base64.decode(encoded, Base64.NO_WRAP) }
            .getOrNull()?.takeIf { it.size == SHA256_BYTES }
    }

    @Synchronized
    fun clearInitialEnrollmentWindow(): Boolean = prefs.edit()
        .remove(KEY_ENROLL_ISSUED_ELAPSED)
        .remove(KEY_ENROLL_ISSUED_WALL)
        .remove(KEY_ENROLL_BOOT_COUNT)
        .commit()

    @Synchronized
    fun isInitialEnrollmentWindowOpen(): Boolean {
        if (pairedGuid().isNullOrBlank() || pinnedServerFingerprint() != null) return false
        val issuedElapsed = prefs.getLong(KEY_ENROLL_ISSUED_ELAPSED, -1L)
        val issuedWall = prefs.getLong(KEY_ENROLL_ISSUED_WALL, -1L)
        if (issuedElapsed < 0L || issuedWall <= 0L) return false

        val storedBoot = prefs.getInt(KEY_ENROLL_BOOT_COUNT, -1)
        val currentBoot = currentBootCount()
        if (storedBoot >= 0 && currentBoot >= 0 && storedBoot != currentBoot) {
            clearInitialEnrollmentWindow()
            return false
        }

        val elapsedDelta = SystemClock.elapsedRealtime() - issuedElapsed
        val wallDelta = System.currentTimeMillis() - issuedWall
        val valid = elapsedDelta in 0L until INITIAL_ENROLLMENT_WINDOW_MS &&
            wallDelta in -MAX_BACKWARD_WALL_SKEW_MS until INITIAL_ENROLLMENT_WINDOW_MS
        if (!valid) clearInitialEnrollmentWindow()
        return valid
    }

    @Synchronized
    fun completeKeyPairing(guid: String) {
        require(
            guid.length in MIN_GUID_LEN..MAX_GUID_LEN && guid.all {
                it.isLetterOrDigit() || it == '_' || it == '-' || it == '.'
            },
        )

        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val bootCount = currentBootCount()
        check(
            prefs.edit()
                .putString(KEY_PAIRED_GUID, guid)
                .putBoolean(KEY_PORTABLE_IDENTITY, identity.usingPortableCredential())
                .remove(KEY_SERVER_SHA256)
                .remove(KEY_LAST_VERIFIED_PORT)
                .putLong(KEY_ENROLL_ISSUED_ELAPSED, nowElapsed)
                .putLong(KEY_ENROLL_ISSUED_WALL, nowWall)
                .putInt(KEY_ENROLL_BOOT_COUNT, bootCount)
                .commit(),
        ) { "Unable to persist verified ADB pairing" }
    }

    @Synchronized
    fun pinVerifiedServer(fingerprint: ByteArray) {
        require(fingerprint.size == SHA256_BYTES)
        check(!pairedGuid().isNullOrEmpty()) { "ADB pairing must succeed first" }
        val current = pinnedServerFingerprint()
        if (current != null) {
            check(MessageDigest.isEqual(current, fingerprint)) {
                "ADB server pin mismatch"
            }
            clearInitialEnrollmentWindow()
            return
        }
        check(
            prefs.edit()
                .putString(
                    KEY_SERVER_SHA256,
                    Base64.encodeToString(fingerprint, Base64.NO_WRAP),
                )
                .remove(KEY_ENROLL_ISSUED_ELAPSED)
                .remove(KEY_ENROLL_ISSUED_WALL)
                .remove(KEY_ENROLL_BOOT_COUNT)
                .commit(),
        ) { "Unable to persist ADB server pin" }
    }

    private fun currentBootCount(): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    private companion object {
        const val PREFS_NAME = "gb_native_adb_tls_v1"
        const val KEY_PAIRED_GUID = "paired_guid"
        const val KEY_PORTABLE_IDENTITY = "portable_tls_identity"
        const val KEY_SERVER_SHA256 = "server_sha256"
        const val KEY_LAST_VERIFIED_PORT = "last_verified_port"
        const val KEY_ENROLL_ISSUED_ELAPSED = "enroll_issued_elapsed_ms"
        const val KEY_ENROLL_ISSUED_WALL = "enroll_issued_wall_ms"
        const val KEY_ENROLL_BOOT_COUNT = "enroll_boot_count"
        const val MIN_ADB_PORT = 1_024
        const val MAX_ADB_PORT = 65_535
        const val SHA256_BYTES = 32
        const val MIN_GUID_LEN = 8
        const val MAX_GUID_LEN = 128
        const val INITIAL_ENROLLMENT_WINDOW_MS = 120_000L
        const val MAX_BACKWARD_WALL_SKEW_MS = 5_000L
    }
}

fun Context.getStringOrFormat(@StringRes resId: Int, vararg formatArgs: Any): String =
    if (formatArgs.isEmpty()) getString(resId) else getString(resId, *formatArgs)
