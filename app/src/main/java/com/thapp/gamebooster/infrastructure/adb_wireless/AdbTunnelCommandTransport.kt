package com.thapp.gamebooster.infrastructure.adb_wireless

import android.content.Context
import android.os.SystemClock
import com.thapp.gamebooster.R
import com.thapp.gamebooster.infrastructure.adb_wireless.handoff.AdbShellBridgeRegistry
import com.thapp.gamebooster.privileged.adb.IAdbPrivilegedService
import com.thapp.gamebooster.privileged.command.CommandResult
import com.thapp.gamebooster.privileged.command.CommandWire
import com.thapp.gamebooster.privileged.command.ExecutionChannel
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.privileged.security.GameIntegrityGuard
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Singleton
class AdbTunnelCommandTransport @Inject constructor(
    @ApplicationContext private val context: Context,
    private val integrityGuard: GameIntegrityGuard,
) {
    @Volatile private var capabilityGeneration = -1L
    @Volatile private var capabilitySupported = false

    fun isConnected(): Boolean {
        val bridge = AdbShellBridgeRegistry.service.value ?: return false
        return runCatching { bridge.asBinder().isBinderAlive }.getOrDefault(false)
    }

    suspend fun isTunnelTransportOperational(): Boolean = withContext(Dispatchers.IO) {
        val bridge = bridgeOrNull() ?: return@withContext false
        supportsTyped(bridge)
    }

    @Suppress("TooGenericExceptionCaught")
    suspend fun execute(
        command: SystemCommand,
        timeoutMillis: Long,
        channel: ExecutionChannel,
    ): CommandResult = withContext(Dispatchers.IO) {
        require(timeoutMillis in 1L..MAX_TIMEOUT_MILLIS)
        require(channel in setOf(ExecutionChannel.SHELL_LEGACY, ExecutionChannel.SHELL_TLS))
        val started = SystemClock.elapsedRealtime()
        integrityGuard.evaluateTargeting(command, context.packageName)?.let {
            return@withContext failure(command, channel, started, it.reason(context))
        }
        val bridge = bridgeOrNull()
            ?: return@withContext failure(
                command, channel, started,
                context.getString(R.string.detection_adb_tunnel_not_connected),
            )
        try {
            if (!supportsTyped(bridge)) {
                return@withContext failure(
                    command, channel, started,
                    context.getString(R.string.detection_adb_tunnel_no_typed_exec),
                )
            }
            val generation = bridge.sessionGeneration
            val response = withTimeoutOrNull(timeoutMillis + BINDER_GRACE_MILLIS) {
                bridge.executeTyped(CommandWire.encode(command), timeoutMillis, generation)
            } ?: return@withContext failure(
                command, channel, started,
                context.getString(R.string.detection_adb_tunnel_timeout),
                timedOut = true,
            )
            if (!isCurrentGeneration(generation)) {
                return@withContext failure(
                    command, channel, started,
                    context.getString(R.string.detection_adb_tunnel_not_connected),
                )
            }
            val decoded = CommandWire.decodeResult(response)
            CommandResult(
                command,
                command.description,
                decoded.exitCode,
                decoded.stdout,
                decoded.stderr,
                decoded.timedOut,
                SystemClock.elapsedRealtime() - started,
                channel,
                null,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure(
                command, channel, started,
                context.getString(
                    R.string.detection_adb_tunnel_unavailable,
                    error.javaClass.simpleName,
                    (error.message ?: context.getString(R.string.detection_adb_tunnel_no_detail))
                        .take(MAX_DETAIL_CHARS),
                ),
            )
        }
    }

    internal fun isTargetingBlocked(command: SystemCommand): Boolean =
        integrityGuard.evaluateTargeting(command, context.packageName) != null

    internal fun bridgeOrNull(): IAdbPrivilegedService? {
        val bridge = AdbShellBridgeRegistry.service.value ?: return null
        return bridge.takeIf { runCatching { it.asBinder().isBinderAlive }.getOrDefault(false) }
    }

    private fun isCurrentGeneration(generation: Long): Boolean =
        AdbShellBridgeRegistry.pendingGeneration() == generation &&
            AdbShellBridgeRegistry.activeGeneration() == generation

    private fun supportsTyped(bridge: IAdbPrivilegedService): Boolean {
        val generation = runCatching { bridge.sessionGeneration }.getOrDefault(-1L)
        if (generation > 0L && generation == capabilityGeneration) return capabilitySupported

        val supported = runCatching { bridge.isSupported(TYPED_CAPABILITY) }.getOrNull()
            ?: return false
        if (generation > 0L) {
            capabilityGeneration = generation
            capabilitySupported = supported
        }
        return supported
    }

    private fun failure(
        command: SystemCommand,
        channel: ExecutionChannel,
        started: Long,
        reason: String,
        timedOut: Boolean = false,
    ): CommandResult = CommandResult(
        command,
        command.description,
        -1,
        "",
        reason,
        timedOut,
        SystemClock.elapsedRealtime() - started,
        channel,
        if (timedOut) null else reason,
    )

    private companion object {
        const val TYPED_CAPABILITY = "typed-exec-v1"
        const val BINDER_GRACE_MILLIS = 3_000L
        const val MAX_TIMEOUT_MILLIS = 30_000L
        const val MAX_DETAIL_CHARS = 240
    }
}
