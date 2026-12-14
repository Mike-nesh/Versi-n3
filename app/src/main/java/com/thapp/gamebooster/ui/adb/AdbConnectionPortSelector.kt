package com.thapp.gamebooster.ui.adb

import com.thapp.gamebooster.infrastructure.adb_wireless.AdbDiscoveredService
import java.net.NetworkInterface
import java.util.Collections
import java.util.Locale

internal fun selectOwnAdbConnectPort(
    services: List<AdbDiscoveredService>,
    ownAddresses: Set<String>,
): Int? {
    val localAddresses = ownAddresses.map { it.substringBefore('%').lowercase(Locale.ROOT) }.toSet()
    return services.asReversed().firstOrNull { entry ->
        !entry.pairing &&
            entry.port in 1024..65535 &&
            entry.hostAddress?.substringBefore('%')?.lowercase(Locale.ROOT) in localAddresses
    }?.port
}

internal fun localDeviceIpAddresses(): Set<String> {
    val loopback = setOf("127.0.0.1", "::1")
    return runCatching {
        val allInterfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching loopback
        buildSet {
            addAll(loopback)
            Collections.list(allInterfaces).forEach { network ->
                Collections.list(network.inetAddresses).forEach { address ->
                    address.hostAddress?.let { add(it.substringBefore('%')) }
                }
            }
        }
    }.getOrDefault(loopback)
}
