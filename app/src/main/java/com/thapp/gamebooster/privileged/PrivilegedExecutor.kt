package com.thapp.gamebooster.privileged

import android.content.Context
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.core.shell.ShellOutput
import com.thapp.gamebooster.core.shell.ShellRunner
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbConnectionTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelCommandTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.RemoteInputPairingService
import com.thapp.gamebooster.infrastructure.root.RootCatalogWhitelist
import com.thapp.gamebooster.privileged.security.GameIntegrityGuard
import com.thapp.gamebooster.privileged.security.GameIntegrityVerdict
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.privileged.command.CommandParser
import com.thapp.gamebooster.privileged.command.CommandResult
import com.thapp.gamebooster.privileged.command.ExecutionChannel
import com.thapp.gamebooster.privileged.root.RootEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

@Singleton
class PrivilegedExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val authorizationStateProvider: AuthorizationStateProvider,
    private val gameIntegrityGuard: GameIntegrityGuard,
    private val adbTunnel: AdbTunnelCommandTransport,
    private val adbPairing: RemoteInputPairingService,
    private val rootEngine: RootEngine,
    private val dispatcherProvider: DispatcherProvider,
    private val compatibility: com.thapp.gamebooster.compat.engine.OperationCompatibilityGate,
) : ShellRunner {

    suspend fun execute(
        commandId: SystemCommand,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    ): CommandResult = withContext(dispatcherProvider.io) {
        val rendered = commandId.description
        val integrityDecision = gameIntegrityGuard.evaluateTargeting(commandId, context.packageName)
            ?: gameIntegrityGuard.evaluateCommandIntegrity(rendered)
        if (integrityDecision.verdict == GameIntegrityVerdict.BLOCKED) {
            return@withContext noChannel(
                commandId, rendered, integrityDecision.reason(context),
            )
        }
        if (authorizationStateProvider.preferredChannel() ==
            AuthorizationChannelPolicy.PreferredChannel.ROOT &&
            rootEngine.cachedVerifiedAuthorization() == null
        ) {
            val rootEvidence = rootEngine.verifyAuthorization()
            authorizationStateProvider.recordExplicitRootVerification(
                rootEvidence.available && rootEvidence.uid == 0,
            )
        }
        val authState = authorizationStateProvider.refresh()

        if (commandId.requiresRoot &&
            (authState.mode != AuthorizationMode.ROOT_DIRECT || !authState.isRootAvailable)
        ) {
            return@withContext noChannel(
                commandId, rendered,
                context.getString(R.string.detection_message_select_direct_root_access_to_apply_this_setting_1),
            )
        }
        if (commandId is SystemCommand.ApplyValue) {
            try {
                compatibility.beforeWrite(commandId, authState.mode)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                return@withContext noChannel(commandId, rendered, error.message.orEmpty())
            }
        }
        if (commandId.requiresRoot) {
            return@withContext rootEngine.execute(commandId, timeoutMillis)
        }

        when {
            authState.mode == AuthorizationMode.ROOT_DIRECT && authState.isRootAvailable ->
                rootWithReadOnlyFallback(commandId, timeoutMillis)

            authState.mode in setOf(AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS) &&
                authState.isShellAvailable ->
                wirelessTyped(commandId, timeoutMillis)

            else -> noChannel(
                commandId, rendered,
                context.getString(R.string.detection_exec_channel_unavailable),
            )
        }
    }

    private suspend fun rootWithReadOnlyFallback(
        command: SystemCommand,
        timeoutMillis: Long,
    ): CommandResult {
        val rootResult = rootEngine.execute(command, timeoutMillis)
        if (rootResult.isSuccess ||
            (rootResult.failureReason == null && !rootResult.timedOut) ||
            command.isMutation ||
            command.requiresRoot ||
            !RootCatalogWhitelist.canRead(command) ||
            authorizationStateProvider.preferredChannel() !=
                AuthorizationChannelPolicy.PreferredChannel.AUTO ||
            adbPairing.pairingState.value !is AdbPairingState.Connected
        ) return rootResult

        val fallback = wirelessTyped(command, timeoutMillis)
        return if (fallback.isSuccess) fallback else rootResult
    }

    private suspend fun wirelessTyped(
        command: SystemCommand,
        timeoutMillis: Long,
    ): CommandResult {
        val connection = adbPairing.pairingState.value as? AdbPairingState.Connected
            ?: return noChannel(
                command,
                command.description,
                context.getString(R.string.detection_exec_adb_tls_disconnected),
            )
        val channel = if (connection.transport == AdbConnectionTransport.LEGACY_RSA) {
            ExecutionChannel.SHELL_LEGACY
        } else {
            ExecutionChannel.SHELL_TLS
        }
        return adbTunnel.execute(command, timeoutMillis.coerceIn(250L, 10_000L), channel)
    }

    private fun noChannel(
        commandId: SystemCommand,
        renderedCommand: String,
        reason: String,
    ): CommandResult = CommandResult(
        commandId, renderedCommand, -1, "", "", false, 0L,
        ExecutionChannel.NONE, reason,
    )

    override suspend fun run(command: String, timeoutMillis: Long): ShellOutput {
        val typed = CommandParser.parse(command)
            ?: return ShellOutput(
                -1, "",
                context.getString(R.string.detection_message_this_command_is_outside_the_allowed_catalog_6),
                false,
            )
        return output(execute(typed, timeoutMillis))
    }

    private fun output(result: CommandResult) = ShellOutput(
        result.exitCode, result.stdout,
        result.stderr.ifBlank { result.failureReason.orEmpty() }, result.timedOut,
    )

    private companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 5000L
    }
}
