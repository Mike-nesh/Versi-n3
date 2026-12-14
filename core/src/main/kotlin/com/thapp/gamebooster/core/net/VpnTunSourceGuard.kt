package com.thapp.gamebooster.core.net

import java.nio.ByteBuffer

class VpnTunSourceGuard(
    expectedV4: ByteArray,
    expectedV6: ByteArray,
) {
    private val ipv4 = expectedV4.copyOf()
    private val ipv6 = expectedV6.copyOf()

    init {
        require(ipv4.size == 4 && ipv6.size == 16)
        require(ipv4.any { it.toInt() != 0 })
        require(ipv6.any { it.toInt() != 0 })
    }

    fun acceptsTunPacket(packet: ByteBuffer, length: Int): Boolean {
        if (packet.position() != 0 || length < 20 ||
            length > packet.limit()) return false
        return when ((packet.get(0).toInt() ushr 4) and 15) {
            4 -> {
                if (length < 20) return false
                for (i in 0..3) {
                    if (packet.get(12 + i) != ipv4[i]) return false
                }
                true
            }
            6 -> {
                if (length < 40) return false
                for (i in 0..15) {
                    if (packet.get(8 + i) != ipv6[i]) return false
                }
                true
            }
            else -> false
        }
    }
}
