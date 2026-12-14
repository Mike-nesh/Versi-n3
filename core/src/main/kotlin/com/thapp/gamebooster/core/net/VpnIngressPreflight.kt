package com.thapp.gamebooster.core.net

import java.nio.ByteBuffer

object VpnIngressPreflight {
    enum class Result {
        TCP,
        UDP,
        TOO_BIG,
        FRAGMENT,
        IPV6_EXTENSION,
        UNSUPPORTED_PROTOCOL,
        MALFORMED,
    }

    fun inspectIngressPacket(packet: ByteBuffer, size: Int, effectiveMtu: Int): Result {
        if (size !in 20..1500 || effectiveMtu !in 1280..1500 ||
            packet.limit() < size || packet.position() != 0)
            return Result.MALFORMED
        val version = byte(packet, 0) ushr 4
        val protocol: Int
        val ipHeaderBytes: Int
        val transportBytes: Int
        when (version) {
            4 -> {
                val ihl = (byte(packet, 0) and 0xf) * 4
                if (ihl !in 20..60 || size < ihl ||

                    (byte(packet, 0) and 0xff) ushr 4 != 4)
                    return Result.MALFORMED
                val total = word(packet, 2)
                if (total < ihl || total != size)
                    return Result.MALFORMED
                val fragments = word(packet, 6)
                if ((fragments and 0x3fff) != 0)
                    return Result.FRAGMENT
                protocol = byte(packet, 9)
                ipHeaderBytes = ihl
                transportBytes = total - ihl
            }
            6 -> {
                if (size < 40) return Result.MALFORMED
                val payload = word(packet, 4)
                if (payload == 0 || payload + 40 != size)
                    return Result.MALFORMED
                protocol = byte(packet, 6)
                ipHeaderBytes = 40
                transportBytes = payload
                if (protocol == 44) return Result.FRAGMENT
                if (protocol in IPV6_EXTENSION_HEADERS)
                    return Result.IPV6_EXTENSION
            }
            else -> return Result.MALFORMED
        }
        val minTransport = when (protocol) {
            6 -> 20
            17 -> 8
            else -> 0
        }
        if (minTransport == 0) return Result.UNSUPPORTED_PROTOCOL
        if (transportBytes < minTransport ||
            size < ipHeaderBytes + minTransport)
            return Result.MALFORMED
        if (size > effectiveMtu) return Result.TOO_BIG
        return if (protocol == 6) Result.TCP else Result.UDP
    }

    private fun byte(packet: ByteBuffer, at: Int) =
        packet.get(at).toInt() and 255

    private fun word(packet: ByteBuffer, at: Int) =
        (byte(packet, at) shl 8) or byte(packet, at + 1)

    private val IPV6_EXTENSION_HEADERS = setOf(0, 43, 50, 51, 60, 135, 139, 140)
}
