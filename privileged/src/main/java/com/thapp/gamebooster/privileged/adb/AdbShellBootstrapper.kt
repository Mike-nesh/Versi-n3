package com.thapp.gamebooster.privileged.adb

import android.os.Build
import com.thapp.gamebooster.core.shell.AdbShellHandoffProtocol
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTls13Handshake
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@Singleton
class AdbShellBootstrapper @Inject constructor(
    private val nativeAdb: AdbClientEngine,
    private val tls: AdbTls13Handshake,
) {
    suspend fun launch(
        port: Int,
        installedApkPath: String,
        appUid: Int,
        generation: Long,
        oneTimeToken: String,
    ): Boolean = withContext(Dispatchers.IO) {
        require(port in 1024..65535)
        val canonicalApk = java.io.File(installedApkPath).canonicalPath
        val allowedPrefix = listOf("/data/app/", "/mnt/expand/", "/system/", "/product/", "/vendor/", "/system_ext/")
            .any { canonicalApk.startsWith(it) }
        require(
            canonicalApk == installedApkPath &&
                allowedPrefix &&
                canonicalApk.endsWith(".apk") &&
                !canonicalApk.contains("..") &&
                canonicalApk.matches(Regex("/[A-Za-z0-9_./=+~@-]+")),
        )
        require(appUid in
            AdbShellHandoffProtocol.MIN_APP_UID..AdbShellHandoffProtocol.MAX_APP_UID &&
            generation > 0L)
        require(AdbShellHandoffProtocol.acceptsToken(oneTimeToken))
        withTimeout(12_000L) {
            val session = if (Build.VERSION.SDK_INT >= 30)
                tls.connectSession(port)
            else nativeAdb.connectLegacyLoopback(port, 5_000)
            session.use { adb ->
                val identity = AdbShellV2.executeAdbShellV2Command(adb, "id -u", 5_000L)
                if (identity.exitCode != 0 || identity.stdout.trim() != "2000")
                    return@use false
                val command = "CLASSPATH='$installedApkPath' " +
                    "/system/bin/app_process /system/bin " +
                    "com.thapp.gamebooster.privileged.shell.AdbShellServer " +
                    "$appUid $generation $oneTimeToken " +
                    "</dev/null >/dev/null 2>&1 &"
                AdbShellV2.executeAdbShellV2Command(adb, command, 7_000L).exitCode == 0
            }
        }
    }
}
