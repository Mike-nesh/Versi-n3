package com.thapp.gamebooster.engines.vpn.relay

import android.net.Network
import android.net.VpnService
import com.thapp.gamebooster.core.net.UnderlayMtuEpoch
import java.net.DatagramSocket
import java.net.Socket

class VerifiedUnderlaySocketBinder(
    private val vpn: VpnService,
    private val network: Network,
    private val underlayEpoch: UnderlayMtuEpoch,
    private val expectedGeneration: Long,
) {
    init { require(expectedGeneration >= 0L) }

    @Volatile var lastTcpProtectionFailure: String? = null
        private set

    fun protectTcp(socket: Socket): Boolean {

        if (socket.isClosed || socket.isConnected || !epochStillVerified()) {
            lastTcpProtectionFailure = "precondition_or_epoch"
            runCatching { socket.close() }
            return false
        }
        return try {
            if (!vpn.protect(socket)) {
                lastTcpProtectionFailure = "vpn_protect_denied"
                socket.close()
                false
            } else {
                try {
                    network.bindSocket(socket)
                } catch (error: Exception) {
                    lastTcpProtectionFailure =
                        "network_bind_" + error.javaClass.simpleName
                    throw error
                }
                if (epochStillVerified()) {
                    lastTcpProtectionFailure = null
                    true
                } else {
                    lastTcpProtectionFailure = "epoch_revoked_after_binding"
                    socket.close()
                    false
                }
            }
        } catch (error: Exception) {
            if (lastTcpProtectionFailure == null)
                lastTcpProtectionFailure =
                    "socket_" + error.javaClass.simpleName
            runCatching { socket.close() }
            false
        }
    }

    fun protectUdp(socket: DatagramSocket): Boolean {
        if (socket.isClosed || socket.isConnected || !epochStillVerified()) {
            runCatching { socket.close() }
            return false
        }
        return try {
            if (!vpn.protect(socket)) {
                socket.close()
                false
            } else {
                network.bindSocket(socket)
                if (epochStillVerified()) true
                else {
                    socket.close()
                    false
                }
            }
        } catch (_: Exception) {
            runCatching { socket.close() }
            false
        }
    }

    private fun epochStillVerified(): Boolean {
        val current = underlayEpoch.readUnderlayMtuState()
        return current.validated &&
            current.generation == expectedGeneration &&
            current.networkHandle == network.networkHandle &&
            current.effectiveTunMtu != null
    }
}
