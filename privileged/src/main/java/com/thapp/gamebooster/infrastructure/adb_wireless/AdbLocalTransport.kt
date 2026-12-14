package com.thapp.gamebooster.infrastructure.adb_wireless

import android.os.Build
import com.thapp.gamebooster.infrastructure.root.RootCatalogWhitelist
import com.thapp.gamebooster.privileged.adb.AdbClientEngine
import com.thapp.gamebooster.privileged.adb.AdbShellV2
import com.thapp.gamebooster.privileged.command.CommandArguments
import com.thapp.gamebooster.privileged.command.SystemCommand
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

data class AdbReadResult(val exitCode: Int, val output: String)

@Singleton
class AdbLocalTransport @Inject constructor(
    private val engine: AdbClientEngine,
    private val tls: AdbTls13Handshake,
) {
    suspend fun executeReadOnly(
        port: Int,
        command: SystemCommand,
        timeoutMillis: Long = 3000L,
    ): AdbReadResult = withContext(Dispatchers.IO) {
        require(port in 1024..65535 && timeoutMillis in 250L..10000L)
        require(RootCatalogWhitelist.canRead(command) &&
            !command.isMutation && !command.requiresRoot) {
            "ADB supports typed, read-only commands on this transport"
        }
        val safeCommand = CommandArguments.of(command).joinToString(" ") { part ->
            "'" + part.replace("'", "'\\''") + "'"
        }
        withTimeout(timeoutMillis) {
            val session = if (Build.VERSION.SDK_INT >= 30)
                tls.connectSession(port)
            else engine.connectLegacyLoopback(port, timeoutMillis.toInt())
            session.use { adb ->
                val result = AdbShellV2.executeAdbShellV2Command(adb, safeCommand, timeoutMillis)
                AdbReadResult(result.exitCode,
                    (result.stdout + result.stderr).take(16_384))
            }
        }
    }
}
