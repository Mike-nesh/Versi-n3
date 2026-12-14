package com.thapp.gamebooster.engines.vpn.relay

import android.net.LinkProperties
import android.os.Build
import com.thapp.gamebooster.core.net.PathMtuPolicy
import java.net.NetworkInterface

internal object PhysicalUnderlayMtu {
    fun read(properties: LinkProperties): Int? {
        val platform = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            properties.mtu else 0
        if (platform != 0) {

            return platform.takeIf {
                it in PathMtuPolicy.IPV6_MIN_MTU..
                    PathMtuPolicy.MAX_REASONABLE_UNDERLAY_MTU
            }
        }

        val name = properties.interfaceName?.takeIf {
            it.isNotBlank() && it.length <= 64 &&
                it.all { ch ->
                    ch.isLetterOrDigit() || ch == '_' ||
                        ch == '-' || ch == '.' || ch == ':'
                }
        } ?: return null

        return runCatching {
            NetworkInterface.getByName(name)?.mtu
        }.getOrNull()?.takeIf {
            it in PathMtuPolicy.IPV6_MIN_MTU..
                PathMtuPolicy.MAX_REASONABLE_UNDERLAY_MTU
        }
    }
}
