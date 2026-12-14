package com.thapp.gamebooster.infrastructure.adb_wireless

import com.thapp.gamebooster.privileged.ipc.DaemonFileChecks
import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.Properties
import javax.inject.Inject
import javax.inject.Singleton

data class VerifiedDaemonBinary(
    val file: File,
    val abi: String,
    val sha256: String,
    val bytes: Long,
    val inNativeLibDir: Boolean = false,
)

@Singleton
class VerifiedDaemonBundle @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val lock = Any()

    fun extractForDevice(): VerifiedDaemonBinary = synchronized(lock) {
        val abi = Build.SUPPORTED_ABIS.firstOrNull { it in SUPPORTED_ABIS }
            ?: throw UnsupportedOperationException(
                "No daemon binary matches the device ABIs.",
            )
        val properties = Properties().apply {
            context.assets.open("$BUNDLE_ROOT/manifest.properties").use { load(it) }
        }
        if (properties.getProperty("format") != "GBD1" ||
            properties.getProperty("minSdk") != "24") {
            throw SecurityException("Unrecognized native manifest.")
        }
        val expectedHash = properties.getProperty("sha256.$abi")
            ?.lowercase() ?: throw FileNotFoundException("Missing digest for ABI $abi")
        if (!expectedHash.matches(Regex("[0-9a-f]{64}"))) {
            throw SecurityException("Invalid digest for $abi")
        }
        val expectedSize = properties.getProperty("size.$abi")?.toLongOrNull()
            ?.takeIf { it in 1..MAX_BINARY_BYTES }
            ?: throw SecurityException("Invalid binary size for $abi")

        val nativeLibDir = context.applicationInfo.nativeLibraryDir?.takeIf { it.isNotBlank() }
        if (nativeLibDir != null) {
            val extracted = File(nativeLibDir, "libgb_masterd.so")
            val isRegular = runCatching {
                (Os.lstat(extracted.path).st_mode and OsConstants.S_IFMT) == OsConstants.S_IFREG
            }.getOrDefault(false)
            if (isRegular &&
                extracted.length() == expectedSize &&
                DaemonFileChecks.sha256(extracted) == expectedHash &&
                DaemonFileChecks.validElf(extracted, abi)
            ) {
                return@synchronized VerifiedDaemonBinary(
                    extracted, abi, expectedHash, expectedSize, inNativeLibDir = true,
                )
            }
        }

        val privateDirectory = File(context.noBackupFilesDir, "gb_verified_daemon")
        if (!privateDirectory.isDirectory && !privateDirectory.mkdirs()) {
            throw SecurityException("Could not create private daemon directory.")
        }
        val destination = File(privateDirectory,
            "gb_masterd_${abi}_${expectedHash.take(16)}")
        if (destination.isFile &&
            destination.length() == expectedSize &&
            DaemonFileChecks.sha256(destination) == expectedHash &&
            DaemonFileChecks.validElf(destination, abi)) {
            return@synchronized VerifiedDaemonBinary(
                destination, abi, expectedHash, expectedSize)
        }

        val pending = File.createTempFile(".daemon-", ".pending", privateDirectory)
        try {
            var bytes = 0L
            val digest = MessageDigest.getInstance("SHA-256")
            context.assets.open("$BUNDLE_ROOT/$abi/gb_masterd").use { input ->
                FileOutputStream(pending).use { output ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        bytes += count
                        if (bytes > MAX_BINARY_BYTES)
                            throw SecurityException("Daemon exceeds the allowed size limit.")
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            val actualHash = digest.digest().joinToString("") {
                "%02x".format(it.toInt() and 0xff)
            }
            if (bytes != expectedSize || actualHash != expectedHash ||
                !DaemonFileChecks.validElf(pending, abi)) {
                throw SecurityException("Daemon does not match the signed APK payload.")
            }
            if (destination.exists() && !destination.delete())
                throw SecurityException("Could not replace previous daemon binary.")
            if (!pending.renameTo(destination))
                throw SecurityException("Private daemon deployment was not atomic.")
            if (!destination.setReadable(false, false) ||
                !destination.setReadable(true, true) ||
                !destination.setWritable(true, true)) {
                destination.delete()
                throw SecurityException("Could not restrict daemon file permissions.")
            }
            VerifiedDaemonBinary(destination, abi, expectedHash, expectedSize)
        } finally {
            pending.delete()
        }
    }

    private companion object {
        const val BUNDLE_ROOT = "gamebooster-daemon-v2"
        const val MAX_BINARY_BYTES = 32L * 1024L * 1024L
        val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    }
}
