package com.thapp.gamebooster.infrastructure.adb_wireless

import javax.inject.Inject
import javax.inject.Singleton

data class AdbDiscoveredService(
    val instance: String,
    val port: Int,
    val pairing: Boolean,
    val hostAddress: String?,
)

@Singleton
class MdnsAdbDiscovery @Inject constructor(
    private val delegate: AdbMdnsDiscoveryManager,
) {
    val services = delegate.services

    fun start(): Boolean = delegate.start(CLIENT_ID)

    fun stop() = delegate.stop(CLIENT_ID)

    private companion object {
        const val CLIENT_ID = "ui_setup"
    }
}
