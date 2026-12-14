package com.thapp.gamebooster.domain.models

data class PrivilegeAvailability(
    val rootAuthorized: Boolean,
    val adbLegacyConnected: Boolean,
    val adbTlsPaired: Boolean,
    val adbTlsConnected: Boolean,
) {
    val adbLegacyReady: Boolean get() = adbLegacyConnected
    val adbTlsReady: Boolean get() = adbTlsPaired && adbTlsConnected
}
