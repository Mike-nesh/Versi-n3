package com.thapp.gamebooster.core.net

import java.net.InetAddress
import java.nio.ByteBuffer

object UdpPacketCodec {
    const val MAX_PACKET_BYTES = 1500
    private const val UDP = 17

    class View {
        var version: Int = 0
            private set
        var sourceHigh: Long = 0
            private set
        var sourceLow: Long = 0
            private set
        var destinationHigh: Long = 0
            private set
        var destinationLow: Long = 0
            private set
        var sourcePort: Int = 0
            private set
        var destinationPort: Int = 0
            private set
        var payloadOffset: Int = 0
            private set
        var payloadLength: Int = 0
            private set
        var udpLength: Int = 0
            private set

        fun parse(packet: ByteBuffer, length: Int): Boolean {
            version = 0
            if (length !in 28..UdpPacketCodec.MAX_PACKET_BYTES || length > packet.limit()) return false
            val family = (u8(packet, 0) ushr 4) and 15
            val udpOffset: Int
            val ipPayloadBytes: Int
            if (family == 4) {
                val headerLength = (u8(packet, 0) and 15) * 4
                if (headerLength !in 20..60 ||
                    length < headerLength + 8 ||
                    u8(packet, 9) != UdpPacketCodec.UDP) return false
                val totalBytes = u16(packet, 2)
                if (totalBytes < headerLength + 8 || totalBytes != length ||
                    totalBytes > UdpPacketCodec.MAX_PACKET_BYTES) return false

                if (checksum(packet, 0, headerLength, 0L) != 0)
                    return false

                if ((u16(packet, 6) and 0x3fff) != 0) return false
                val destination = u32(packet, 16)
                if (invalidV4Destination(destination)) return false
                sourceHigh = 0
                sourceLow = u32(packet, 12)
                destinationHigh = 0
                destinationLow = destination
                udpOffset = headerLength
                ipPayloadBytes = totalBytes - headerLength
            } else if (family == 6) {
                if (length < 48 || u8(packet, 6) != UdpPacketCodec.UDP) return false
                val payloadBytes = u16(packet, 4)
                if (payloadBytes < 8 || 40 + payloadBytes != length ||
                    40 + payloadBytes > UdpPacketCodec.MAX_PACKET_BYTES) return false
                if (invalidV6Destination(packet, 24)) return false
                sourceHigh = u64(packet, 8)
                sourceLow = u64(packet, 16)
                destinationHigh = u64(packet, 24)
                destinationLow = u64(packet, 32)
                udpOffset = 40
                ipPayloadBytes = payloadBytes
            } else return false

            if (ipPayloadBytes < 8) return false
            val udpBytes = u16(packet, udpOffset + 4)
            if (udpBytes < 8 || udpBytes != ipPayloadBytes) return false
            val srcPort = u16(packet, udpOffset)
            val dstPort = u16(packet, udpOffset + 2)
            if (srcPort == 0 || dstPort == 0) return false

            val storedChecksum = u16(packet, udpOffset + 6)

            if (family == 6 && storedChecksum == 0) return false
            if (storedChecksum != 0) {
                val seed = if (family == 4)
                    sumWords(packet, 12, 8, UdpPacketCodec.UDP.toLong() + udpBytes)
                else
                    sumWords(packet, 8, 32, UdpPacketCodec.UDP.toLong() + udpBytes)
                if (checksum(packet, udpOffset, udpBytes, seed) != 0) return false
            }
            version = family
            sourcePort = srcPort
            destinationPort = dstPort
            payloadOffset = udpOffset + 8
            payloadLength = udpBytes - 8
            udpLength = udpBytes
            return true
        }
    }

    class FlowKey {
        var version: Int = 0
            private set
        var sourceHigh: Long = 0
            private set
        var sourceLow: Long = 0
            private set
        var destinationHigh: Long = 0
            private set
        var destinationLow: Long = 0
            private set
        var sourcePort: Int = 0
            private set
        var destinationPort: Int = 0
            private set

        fun from(view: View): FlowKey {
            require(view.version == 4 || view.version == 6)
            version = view.version
            sourceHigh = view.sourceHigh
            sourceLow = view.sourceLow
            destinationHigh = view.destinationHigh
            destinationLow = view.destinationLow
            sourcePort = view.sourcePort
            destinationPort = view.destinationPort
            return this
        }

        fun frozen(): FlowKey = FlowKey().also {
            it.version = version
            it.sourceHigh = sourceHigh
            it.sourceLow = sourceLow
            it.destinationHigh = destinationHigh
            it.destinationLow = destinationLow
            it.sourcePort = sourcePort
            it.destinationPort = destinationPort
        }

        fun remoteAddress(): InetAddress {
            require(version == 4 || version == 6)
            val bytes = ByteArray(if (version == 4) 4 else 16)
            if (version == 4) {
                UdpPacketCodec.storeWord(bytes, 0, destinationLow, 4)
            } else {
                UdpPacketCodec.storeWord(bytes, 0, destinationHigh, 8)
                UdpPacketCodec.storeWord(bytes, 8, destinationLow, 8)
            }
            return InetAddress.getByAddress(bytes)
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is FlowKey) return false
            return version == other.version &&
                sourceHigh == other.sourceHigh &&
                sourceLow == other.sourceLow &&
                destinationHigh == other.destinationHigh &&
                destinationLow == other.destinationLow &&
                sourcePort == other.sourcePort &&
                destinationPort == other.destinationPort
        }

        override fun hashCode(): Int {
            var hash = version
            hash = 31 * hash + sourceHigh.hashCode()
            hash = 31 * hash + sourceLow.hashCode()
            hash = 31 * hash + destinationHigh.hashCode()
            hash = 31 * hash + destinationLow.hashCode()
            hash = 31 * hash + sourcePort
            hash = 31 * hash + destinationPort
            return hash
        }
    }

    fun encodeReply(
        flow: FlowKey,
        payload: ByteBuffer,
        destination: ByteBuffer,
        mtu: Int = MAX_PACKET_BYTES,
    ): Int {
        if (flow.version != 4 && flow.version != 6) return 0
        if (mtu !in 1280..MAX_PACKET_BYTES) return 0
        val payloadLength = payload.remaining()
        val header = if (flow.version == 4) 20 else 40
        val resultLength = header + 8 + payloadLength
        if (resultLength > mtu || resultLength > destination.capacity() ||
            payloadLength < 0) return 0

        destination.clear()
        if (flow.version == 4) {
            destination.put(0, 0x45.toByte())
            destination.put(1, 0)
            put16(destination, 2, resultLength)
            put16(destination, 4, 0)
            put16(destination, 6, 0x4000)
            destination.put(8, 64)
            destination.put(9, UDP.toByte())
            put16(destination, 10, 0)
            put32(destination, 12, flow.destinationLow)
            put32(destination, 16, flow.sourceLow)
            put16(destination, 10, checksum(destination, 0, 20, 0))
        } else {
            destination.put(0, 0x60.toByte())
            destination.put(1, 0)
            destination.put(2, 0)
            destination.put(3, 0)
            put16(destination, 4, 8 + payloadLength)
            destination.put(6, UDP.toByte())
            destination.put(7, 64)
            put64(destination, 8, flow.destinationHigh)
            put64(destination, 16, flow.destinationLow)
            put64(destination, 24, flow.sourceHigh)
            put64(destination, 32, flow.sourceLow)
        }

        put16(destination, header, flow.destinationPort)
        put16(destination, header + 2, flow.sourcePort)
        put16(destination, header + 4, 8 + payloadLength)
        put16(destination, header + 6, 0)
        val offset = payload.position()
        for (i in 0 until payloadLength) {
            destination.put(header + 8 + i, payload.get(offset + i))
        }
        val pseudo = if (flow.version == 4)
            sumWords(destination, 12, 8, UDP.toLong() + 8 + payloadLength)
        else
            sumWords(destination, 8, 32, UDP.toLong() + 8 + payloadLength)
        val computed = checksum(destination, header, 8 + payloadLength, pseudo)
        put16(destination, header + 6, if (computed == 0) 0xffff else computed)
        destination.position(0)
        destination.limit(resultLength)
        return resultLength
    }

    private fun storeWord(out: ByteArray, at: Int, number: Long, count: Int) {
        for (i in 0 until count) {
            out[at + i] = (number ushr ((count - 1 - i) * 8)).toByte()
        }
    }
}
