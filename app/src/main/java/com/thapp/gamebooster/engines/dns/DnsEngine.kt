package com.thapp.gamebooster.engines.dns

import android.content.Context
import android.provider.Settings
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.shell.ShellRunner
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DnsEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun readState(): PrivateDnsState {
        val resolver = context.contentResolver

        val readings = try {
            Settings.Global.getString(resolver, KEY_PRIVATE_DNS_MODE) to
                Settings.Global.getString(resolver, KEY_PRIVATE_DNS_SPECIFIER)
        } catch (_: Exception) {
            return PrivateDnsState(
                PrivateDnsMode.UNKNOWN,
                null,
                null,
                null,
                null,
                false,
                context.getString(
                    R.string.actions_message_could_not_read_the_complete_private_dns_state_settings_33,
                ),
            )
        }
        val (rawMode, rawSpecifier) = readings

        if (rawMode == null && rawSpecifier == null) {
            return PrivateDnsState(
                mode = PrivateDnsMode.UNKNOWN,
                specifier = null,
                isValidated = null,
                rawModeValue = null,
                rawSpecifierValue = null,
                readable = false,
                reason = context.getString(
                    R.string.actions_message_could_not_read_settings_global_1_s_34,
                    KEY_PRIVATE_DNS_MODE,
                ),
            )
        }

        val mode = PrivateDnsMode.fromRaw(rawMode)
        val normalizedSpecifier = PrivateDnsTarget.normalizeObservedSpecifier(rawSpecifier)

        return PrivateDnsState(
            mode = mode,
            specifier = normalizedSpecifier,
            isValidated = null,
            rawModeValue = rawMode,
            rawSpecifierValue = rawSpecifier,
            readable = true,
            reason = context.getString(R.string.actions_message_read_from_settings_global_35),
        )
    }

    fun plan(
        targetMode: PrivateDnsMode,
        targetSpecifier: String?,
    ): PrivateDnsApplyResult {
        val previous = readState()

        if (!previous.readable || previous.mode == PrivateDnsMode.UNKNOWN) {
            return PrivateDnsApplyResult.ShellUnavailable(previous.reason)
        }

        if (targetMode == PrivateDnsMode.UNKNOWN) {
            return PrivateDnsApplyResult.Rejected(
                context.getString(R.string.actions_message_the_unknown_mode_is_not_a_valid_target_36),
            )
        }

        val trimmedSpecifier = PrivateDnsTarget.specifier(targetMode, targetSpecifier)

        if (targetMode == PrivateDnsMode.HOSTNAME) {
            if (trimmedSpecifier.isNullOrBlank() || !PrivateDnsTarget.isValidHostname(trimmedSpecifier)) {
                return PrivateDnsApplyResult.Rejected(
                    context.getString(
                        R.string.actions_message_enter_a_fully_qualified_domain_name_for_private_dns_suc_37,
                    ),
                )
            }
        }

        val previousSpecifier = PrivateDnsTarget.normalizeObservedSpecifier(previous.rawSpecifierValue)
        if (previousSpecifier != null && !PrivateDnsTarget.isValidHostname(previousSpecifier)) {
            return PrivateDnsApplyResult.Rejected(
                context.getString(
                    R.string.actions_message_the_previous_hostname_cannot_be_safely_restored_42,
                ),
            )
        }

        val applyCommands = buildList {
            when (targetMode) {
                PrivateDnsMode.HOSTNAME -> {
                    add("settings put global $KEY_PRIVATE_DNS_SPECIFIER $trimmedSpecifier")
                }

                PrivateDnsMode.OFF,
                PrivateDnsMode.OPPORTUNISTIC -> {
                    add("settings delete global $KEY_PRIVATE_DNS_SPECIFIER")
                }
            }
            add("settings put global $KEY_PRIVATE_DNS_MODE ${targetMode.rawValue}")
        }

        val restoreCommands = buildList {
            if (previousSpecifier == null) {
                add("settings delete global $KEY_PRIVATE_DNS_SPECIFIER")
            } else {
                add("settings put global $KEY_PRIVATE_DNS_SPECIFIER $previousSpecifier")
            }
            add("settings put global $KEY_PRIVATE_DNS_MODE ${previous.mode.rawValue}")
        }

        return PrivateDnsApplyResult.Applied(
            plan = PrivateDnsPlan(
                previous = previous,
                targetMode = targetMode,
                targetSpecifier = trimmedSpecifier,
                applyCommands = applyCommands,
                restoreCommands = restoreCommands,
            ),
            verified = previous,
        )
    }

    suspend fun applyPrivateDns(
        runner: ShellRunner?,
        plan: PrivateDnsPlan,
    ): PrivateDnsApplyResult {
        if (runner == null) {
            return PrivateDnsApplyResult.ShellUnavailable(
                context.getString(R.string.actions_message_root_is_required_to_modify_settings_global_45),
            )
        }

        for (command in plan.applyCommands) {
            val output = runner.run(command, COMMAND_TIMEOUT_MILLIS)
            if (!output.isSuccess) {
                return PrivateDnsApplyResult.CommandFailed(plan, output)
            }
        }

        val observed = readState()
        val matches = PrivateDnsTarget.matchesPrivateDnsTarget(observed, plan.targetMode, plan.targetSpecifier)

        return if (matches) {
            PrivateDnsApplyResult.Applied(plan, observed)
        } else {
            PrivateDnsApplyResult.VerificationFailed(plan, observed)
        }
    }

    suspend fun restore(
        runner: ShellRunner?,
        plan: PrivateDnsPlan,
    ): PrivateDnsApplyResult {
        if (runner == null) {
            return PrivateDnsApplyResult.ShellUnavailable(
                context.getString(R.string.actions_message_root_is_required_to_restore_settings_global_46),
            )
        }

        for (command in plan.restoreCommands) {
            val output = runner.run(command, COMMAND_TIMEOUT_MILLIS)
            if (!output.isSuccess) {
                return PrivateDnsApplyResult.CommandFailed(plan, output)
            }
        }

        val observed = readState()
        val expectedSpecifier = PrivateDnsTarget.normalizeObservedSpecifier(
            plan.previous.rawSpecifierValue,
        )
        val observedSpecifier = PrivateDnsTarget.normalizeObservedSpecifier(
            observed.rawSpecifierValue,
        )
        val restored = observed.readable &&
            observed.mode == plan.previous.mode &&
            observedSpecifier == expectedSpecifier

        return if (restored) {
            PrivateDnsApplyResult.Applied(plan, observed)
        } else {
            PrivateDnsApplyResult.VerificationFailed(plan, observed)
        }
    }

    private companion object {
        const val KEY_PRIVATE_DNS_MODE = "private_dns_mode"
        const val KEY_PRIVATE_DNS_SPECIFIER = "private_dns_specifier"
        const val COMMAND_TIMEOUT_MILLIS = 3000L
    }
}
