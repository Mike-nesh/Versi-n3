package com.thapp.gamebooster.privileged

import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.domain.models.PreferredPrivilegeChannel
import com.thapp.gamebooster.domain.models.PrivilegeAvailability
import com.thapp.gamebooster.domain.models.PrivilegeChannel
import com.thapp.gamebooster.domain.policies.ChannelFallbackPolicy

object AuthorizationChannelPolicy {
    enum class PreferredChannel {
        AUTO,
        NORMAL,
        SHELL_LEGACY,
        SHELL_TLS,
        ROOT,
    }

    data class Channels(
        val rootAvailable: Boolean,
        val shellLegacyVerified: Boolean = false,
        val shellTlsVerified: Boolean = false,
    )

    fun fromStoredValue(
        value: String?,
        legacyShellSupported: Boolean = false,
    ): PreferredChannel = when (value) {
        null -> PreferredChannel.AUTO
        "ADB_WIRELESS" -> if (legacyShellSupported) {
            PreferredChannel.SHELL_LEGACY
        } else {
            PreferredChannel.SHELL_TLS
        }
        "SHIZUKU", "SHIZUKU_ADB", "SHIZUKU_ROOT" -> PreferredChannel.AUTO
        else -> runCatching { PreferredChannel.valueOf(value) }
            .getOrDefault(PreferredChannel.AUTO)
    }

    fun migrateStoredMode(
        value: String?,
        legacyShellSupported: Boolean,
    ): AuthorizationMode {
        if (value == null) return AuthorizationMode.NORMAL
        if (value in LEGACY_SHELL_MODES) {
            return if (legacyShellSupported) AuthorizationMode.SHELL_LEGACY
            else AuthorizationMode.SHELL_TLS
        }
        return runCatching { AuthorizationMode.valueOf(value) }
            .getOrDefault(AuthorizationMode.NORMAL)
    }

    fun resolveAuthorizationMode(preferred: PreferredChannel, channels: Channels): AuthorizationMode {
        val domainPreference = when (preferred) {
            PreferredChannel.AUTO -> PreferredPrivilegeChannel.AUTO
            PreferredChannel.NORMAL -> PreferredPrivilegeChannel.NORMAL
            PreferredChannel.SHELL_LEGACY -> PreferredPrivilegeChannel.SHELL_LEGACY
            PreferredChannel.SHELL_TLS -> PreferredPrivilegeChannel.SHELL_TLS
            PreferredChannel.ROOT -> PreferredPrivilegeChannel.ROOT
        }
        val availability = PrivilegeAvailability(
            rootAuthorized = channels.rootAvailable,
            adbLegacyConnected = channels.shellLegacyVerified,
            adbTlsPaired = channels.shellTlsVerified,
            adbTlsConnected = channels.shellTlsVerified,
        )
        return when (ChannelFallbackPolicy.resolveFallbackChannel(domainPreference, availability)) {
            PrivilegeChannel.NORMAL -> AuthorizationMode.NORMAL
            PrivilegeChannel.SHELL_LEGACY -> AuthorizationMode.SHELL_LEGACY
            PrivilegeChannel.SHELL_TLS -> AuthorizationMode.SHELL_TLS
            PrivilegeChannel.ROOT -> AuthorizationMode.ROOT_DIRECT
        }
    }

    fun fromMode(mode: AuthorizationMode): PreferredChannel = when (mode) {
        AuthorizationMode.NORMAL -> PreferredChannel.NORMAL
        AuthorizationMode.SHELL_LEGACY -> PreferredChannel.SHELL_LEGACY
        AuthorizationMode.SHELL_TLS -> PreferredChannel.SHELL_TLS
        AuthorizationMode.ROOT_DIRECT -> PreferredChannel.ROOT
        AuthorizationMode.UNAVAILABLE -> PreferredChannel.AUTO
    }

    private val LEGACY_SHELL_MODES = setOf(
        "ADB_WIRELESS",
        "SHIZUKU",
        "SHIZUKU_ADB",
        "SHIZUKU_ROOT",
    )
}
