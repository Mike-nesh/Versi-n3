package com.thapp.gamebooster.infrastructure.system_apis

data class NetworkRouteSnapshot(
    val connected: Boolean,
    val wifi: Boolean,
    val cellular: Boolean,
    val validated: Boolean,
    val vpnActive: Boolean,
    val multipathPreference: Int?,
    val capturedAtMillis: Long,
)
