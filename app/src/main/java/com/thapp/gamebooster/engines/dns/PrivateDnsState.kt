package com.thapp.gamebooster.engines.dns

import android.content.Context
import com.thapp.gamebooster.R

import com.thapp.gamebooster.core.shell.ShellOutput

enum class PrivateDnsMode(val rawValue: String) {
    OFF("off"),
    OPPORTUNISTIC("opportunistic"),
    HOSTNAME("hostname"),
    UNKNOWN("unknown");

    companion object {
        fun fromRaw(value: String?): PrivateDnsMode {
            return entries.firstOrNull { mode -> mode.rawValue == value } ?: UNKNOWN
        }
    }
}

data class PrivateDnsState(
    val mode: PrivateDnsMode,
    val specifier: String?,
    val isValidated: Boolean?,
    val rawModeValue: String?,
    val rawSpecifierValue: String?,
    val readable: Boolean,
    val reason: String,
) {
    fun displaySpecifier(context: Context): String = specifier?.takeIf { value -> value.isNotBlank() } ?:
        context.getString(R.string.models_message_unspecified_61)

    fun describe(context: Context): String = when (mode) {
            PrivateDnsMode.OFF -> context.getString(R.string.models_message_private_dns_off_62)
            PrivateDnsMode.OPPORTUNISTIC -> context.getString(R.string
                .models_message_opportunistic_private_dns_automatic_dot_63)
            PrivateDnsMode.HOSTNAME -> context.getString(R.string
                .models_message_private_dns_active_with_hostname_1_s_64, displaySpecifier(context))
            PrivateDnsMode.UNKNOWN -> context.getString(R.string.models_message_private_dns_mode_unknown_unreadable_65)
        }
}

data class PrivateDnsPlan(
    val previous: PrivateDnsState,
    val targetMode: PrivateDnsMode,
    val targetSpecifier: String?,
    val applyCommands: List<String>,
    val restoreCommands: List<String>,
)

sealed interface PrivateDnsApplyResult {
    data class Applied(val plan: PrivateDnsPlan, val verified: PrivateDnsState) : PrivateDnsApplyResult
    data class VerificationFailed(val plan: PrivateDnsPlan, val observed: PrivateDnsState?) : PrivateDnsApplyResult
    data class CommandFailed(val plan: PrivateDnsPlan, val output: ShellOutput) : PrivateDnsApplyResult
    data class Rejected(val reason: String) : PrivateDnsApplyResult
    data class ShellUnavailable(val reason: String) : PrivateDnsApplyResult
}
