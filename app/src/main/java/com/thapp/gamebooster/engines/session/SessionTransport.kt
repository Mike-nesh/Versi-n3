package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.command.TuningSpec
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbConnectionTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingState
import com.thapp.gamebooster.privileged.command.CommandParser
import com.thapp.gamebooster.privileged.command.CommandResult
import com.thapp.gamebooster.privileged.command.ExecutionChannel
import com.thapp.gamebooster.privileged.command.RecoveryCommands
import com.thapp.gamebooster.privileged.command.SettingKey
import com.thapp.gamebooster.privileged.command.SettingValue
import com.thapp.gamebooster.privileged.command.SystemCommand

internal suspend fun SessionTuningEngine.command(text: String, rootOnly: Boolean): CommandResult =
    executeTyped(
        requireNotNull(CommandParser.parse(text)) {
            context.getString(R.string.remaining_message_unsupported_or_retired_command_1_s_48, text)
        },
        rootOnly,
    )

internal suspend fun SessionTuningEngine.executeTyped(
    command: SystemCommand, rootOnly: Boolean,
): CommandResult {
    check(channel != AuthorizationMode.NORMAL) {
        context.getString(R.string.remaining_message_no_privileged_channel_is_selected_or_registered_49)
    }
    check(!rootOnly || channel == AuthorizationMode.ROOT_DIRECT) {
        context.getString(R.string.remaining_message_the_original_root_channel_is_required_50)
    }

    if (command is SystemCommand.ApplyValue) compatibility.beforeWrite(command, channel)
    return when (channel) {
        AuthorizationMode.ROOT_DIRECT -> root.execute(command, 2500L)
        AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS -> {
            check(!command.requiresRoot) {
                context.getString(R.string.session_adb_kernel_requires_root)
            }
            val connected = adbPairing.pairingState.value as? AdbPairingState.Connected
                ?: error(context.getString(R.string.session_adb_shell_not_verified))
            val channel = if (connected.transport == AdbConnectionTransport.LEGACY_RSA) {
                ExecutionChannel.SHELL_LEGACY
            } else {
                ExecutionChannel.SHELL_TLS
            }
            adbTunnel.execute(command, 2500L, channel)
        }
        AuthorizationMode.NORMAL -> error("Normal execution channel cannot run privileged commands.")
        AuthorizationMode.UNAVAILABLE -> error("Execution channel is unavailable.")
    }
}

internal fun SessionTuningEngine.createTransport(): TuningTransport = object : TuningTransport {
    override suspend fun read(key: String): String? {
        val result = executeTyped(SystemCommand.ReadValue(SettingKey.of(key)), TuningSpec.isRoot(key))
        TuningCommandFailure.check(
            context, result,
            context.getString(R.string.remaining_message_could_not_read_1_s_51, key),
        )
        if (TuningSpec.processScoreKey.matches(key) && result.stdout.trim() == TuningSpec.PROCESS_ENDED) {
            throw com.thapp.gamebooster.core.command.RecordedProcessEnded()
        }
        return TuningSpec.extractNodeValue(key, result.stdout)
    }

    override suspend fun write(key: String, value: String): Boolean {
        val command = SystemCommand.ApplyValue(SettingValue.of(SettingKey.of(key), value))
        return applyThroughShellBridge(command, key, value) { read(it) } ||
            writeTyped(command, key, value)
    }

    override suspend fun restore(entry: TuningEntry): Boolean {
        check(store.load().contains(entry)) {
            context.getString(R.string.remaining_message_snapshot_has_not_been_recorded_52)
        }
        return writeTyped(RecoveryCommands.entry(entry), entry.key, entry.before)
    }

    private suspend fun writeTyped(command: SystemCommand, key: String, value: String): Boolean {
        val result = executeTyped(command, TuningSpec.isRoot(key))
        TuningCommandFailure.check(
            context, result,
            context.getString(R.string.remaining_message_could_not_write_1_s_53, key),
        )
        if (key.startsWith("radio:")) {
            kotlinx.coroutines.delay(1500)
            repeat(12) {
                if (read(key) == value) {
                    kotlinx.coroutines.delay(250)
                    if (read(key) == value) return true
                }
                kotlinx.coroutines.delay(250)
            }
            return false
        }
        return true
    }
}
