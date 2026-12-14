package com.thapp.gamebooster.domain.policies

import com.thapp.gamebooster.domain.models.PreferredPrivilegeChannel
import com.thapp.gamebooster.domain.models.PrivilegeAvailability
import com.thapp.gamebooster.domain.models.PrivilegeChannel

object ChannelFallbackPolicy {
    fun resolveFallbackChannel(
        preference: PreferredPrivilegeChannel,
        available: PrivilegeAvailability,
    ): PrivilegeChannel = when (preference) {
        PreferredPrivilegeChannel.NORMAL -> PrivilegeChannel.NORMAL
        PreferredPrivilegeChannel.ROOT ->
            if (available.rootAuthorized) PrivilegeChannel.ROOT else PrivilegeChannel.NORMAL
        PreferredPrivilegeChannel.SHELL_LEGACY ->
            if (available.adbLegacyReady) PrivilegeChannel.SHELL_LEGACY else PrivilegeChannel.NORMAL
        PreferredPrivilegeChannel.SHELL_TLS ->
            if (available.adbTlsReady) PrivilegeChannel.SHELL_TLS else PrivilegeChannel.NORMAL
        PreferredPrivilegeChannel.AUTO -> when {
            available.rootAuthorized -> PrivilegeChannel.ROOT
            available.adbTlsReady -> PrivilegeChannel.SHELL_TLS
            available.adbLegacyReady -> PrivilegeChannel.SHELL_LEGACY
            else -> PrivilegeChannel.NORMAL
        }
    }
}
