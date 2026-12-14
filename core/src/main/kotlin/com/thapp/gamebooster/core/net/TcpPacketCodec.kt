package com.thapp.gamebooster.core.net

import java.net.InetAddress
import java.nio.ByteBuffer

object TcpPacketCodec {
    const val MAX_PACKET_BYTES = 1500
    const val SYN = 0x02
    const val ACK = 0x10
    const val FIN = 0x01
    const val RST = 0x04
    const val PSH = 0x08
    const val TCP = 6
    private const val MASK = 0xffff_ffffL

    fun maskSequenceNumber(value: Long): Long = value and MASK
    fun increment(value: Long, amount: Int): Long = (value + amount.toLong()) and MASK

    fun afterOrEqual(a: Long, b: Long): Boolean =
        ((a - b) and MASK) < 0x8000_0000L

    class View {
        var version = 0
            private set
        var sourceHigh = 0L
            private set
        var sourceLow = 0L
            private set
        var destinationHigh = 0L
            private set
        var destinationLow = 0L
            private set
        var sourcePort = 0
            private set
        var destinationPort = 0
            private set
        var seq = 0L
            private set
        var ack = 0L
            private set
        var flags = 0
            private set
        var window = 0
            private set
        var payloadOffset = 0
            private set
        var payloadLength = 0
            private set
        var headerLength = 0
            private set
        var mss = 0
            private set

        fun parse(packet: ByteBuffer, length: Int): Boolean {
            version = 0
            if (length !in 40..TcpPacketCodec.MAX_PACKET_BYTES || length > packet.limit()) return false
            val family = u8(packet, 0) ushr 4
            val tcpAt: Int
            val tcpBytes: Int
            if (family == 4) {
                val ihl = (u8(packet, 0) and 15) * 4
                if (ihl !in 20..60 || length < ihl + 20 ||
                    u8(packet, 9) != TcpPacketCodec.TCP) return false
                val total = u16(packet, 2)
                if (total < ihl + 20 || total != length ||
                    (u16(packet, 6) and 0x3fff) != 0 ||
                    checksum(packet, 0, ihl, 0) != 0) return false
                val dst = u32(packet, 16)
                if (invalidV4Destination(dst)) return false
                sourceHigh = 0L
                sourceLow = u32(packet, 12)
                destinationHigh = 0L
                destinationLow = dst
                tcpAt = ihl
                tcpBytes = total - ihl
            } else if (family == 6) {
                if (length < 60 || u8(packet, 6) != TcpPacketCodec.TCP) return false
                val size = u16(packet, 4)
                if (size < 20 || 40 + size != length ||
                    invalidV6Destination(packet, 24)) return false
                sourceHigh = u64(packet, 8)
                sourceLow = u64(packet, 16)
                destinationHigh = u64(packet, 24)
                destinationLow = u64(packet, 32)
                tcpAt = 40
                tcpBytes = size
            } else return false

            val thl = ((u8(packet, tcpAt + 12) ushr 4) and 15) * 4
            if (thl !in 20..60 || thl > tcpBytes) return false
            if ((u8(packet, tcpAt + 12) and 0x0e) != 0) return false
            val sport = u16(packet, tcpAt)
            val dport = u16(packet, tcpAt + 2)
            if (sport == 0 || dport == 0) return false
            val tcpFlags = u8(packet, tcpAt + 13)
            if ((tcpFlags and TcpPacketCodec.SYN) != 0 &&
                (tcpFlags and (TcpPacketCodec.FIN or TcpPacketCodec.RST)) != 0)
                return false
            val pseudo = if (family == 4)
                sumWords(packet, 12, 8, TcpPacketCodec.TCP.toLong() + tcpBytes)
            else sumWords(packet, 8, 32, TcpPacketCodec.TCP.toLong() + tcpBytes)
            if (checksum(packet, tcpAt, tcpBytes, pseudo) != 0) return false

            var observedMss = 0
            if ((tcpFlags and TcpPacketCodec.SYN) != 0 && thl > 20) {
                var cursor = tcpAt + 20
                val end = tcpAt + thl
                while (cursor < end) {
                    val kind = u8(packet, cursor)
                    if (kind == 0) break
                    if (kind == 1) { cursor++; continue }
                    if (cursor + 2 > end) return false
                    val optionSize = u8(packet, cursor + 1)
                    if (optionSize < 2 || cursor + optionSize > end) return false
                    if (kind == 2 && optionSize == 4) {
                        observedMss = u16(packet, cursor + 2)
                        if (observedMss < 536) return false
                    }
                    cursor += optionSize
                }
            }

            version = family
            sourcePort = sport
            destinationPort = dport
            seq = u32(packet, tcpAt + 4)
            ack = u32(packet, tcpAt + 8)
            flags = tcpFlags
            window = u16(packet, tcpAt + 14)
            payloadOffset = tcpAt + thl
            payloadLength = tcpBytes - thl
            headerLength = thl
            mss = observedMss
            return true
        }
    }

    data class FlowKey(
        val version: Int,
        val sourceHigh: Long,
        val sourceLow: Long,
        val destinationHigh: Long,
        val destinationLow: Long,
        val sourcePort: Int,
        val destinationPort: Int,
    ) {
        fun remoteAddress(): InetAddress {
            require(version == 4 || version == 6)
            val result = ByteArray(if (version == 4) 4 else 16)
            if (version == 4) TcpPacketCodec.writeArray(result, 0, destinationLow, 4)
            else {
                TcpPacketCodec.writeArray(result, 0, destinationHigh, 8)
                TcpPacketCodec.writeArray(result, 8, destinationLow, 8)
            }
            return InetAddress.getByAddress(result)
        }
    }

    fun keyOf(view: View): FlowKey {
        require(view.version == 4 || view.version == 6)
        return FlowKey(view.version, view.sourceHigh, view.sourceLow,
            view.destinationHigh, view.destinationLow,
            view.sourcePort, view.destinationPort)
    }

    fun reply(
        key: FlowKey,
        seq: Long,
        ack: Long,
        flags: Int,
        advertisedWindow: Int,
        payload: ByteBuffer,
        destination: ByteBuffer,
        mtu: Int = MAX_PACKET_BYTES,
        synMss: Int = 0,
    ): Int {
        if (key.version != 4 && key.version != 6) return 0
        if (seq !in 0..MASK || ack !in 0..MASK ||
            (flags and 0xff) != flags || advertisedWindow !in 0..65535 ||
            mtu !in 1280..MAX_PACKET_BYTES) return 0
        if (((flags and SYN) != 0) && ((flags and (FIN or RST)) != 0))
            return 0
        val options = if ((flags and SYN) != 0) 4 else 0
        if (options > 0 && synMss !in 536..1460) return 0
        val ipHeader = if (key.version == 4) 20 else 40
        val tcpHeader = 20 + options
        val payloadSize = payload.remaining()
        if (payloadSize < 0 || payloadSize > mtu - ipHeader - tcpHeader)
            return 0
        val total = ipHeader + tcpHeader + payloadSize
        if (total > destination.capacity()) return 0

        destination.clear()
        if (key.version == 4) {
            destination.put(0, 0x45.toByte())
            destination.put(1, 0)
            put16(destination, 2, total)
            put16(destination, 4, 0)
            put16(destination, 6, 0x4000)
            destination.put(8, 64)
            destination.put(9, TCP.toByte())
            put16(destination, 10, 0)
            put32(destination, 12, key.destinationLow)
            put32(destination, 16, key.sourceLow)
            put16(destination, 10, checksum(destination, 0, 20, 0))
        } else {
            destination.put(0, 0x60.toByte())
            destination.put(1, 0)
            destination.put(2, 0)
            destination.put(3, 0)
            put16(destination, 4, tcpHeader + payloadSize)
            destination.put(6, TCP.toByte())
            destination.put(7, 64)
            put64(destination, 8, key.destinationHigh)
            put64(destination, 16, key.destinationLow)
            put64(destination, 24, key.sourceHigh)
            put64(destination, 32, key.sourceLow)
        }
        val at = ipHeader
        put16(destination, at, key.destinationPort)
        put16(destination, at + 2, key.sourcePort)
        put32(destination, at + 4, seq)
        put32(destination, at + 8, ack)
        destination.put(at + 12, ((tcpHeader / 4) shl 4).toByte())
        destination.put(at + 13, flags.toByte())
        put16(destination, at + 14, advertisedWindow)
        put16(destination, at + 16, 0)
        put16(destination, at + 18, 0)
        if (options != 0) {
            destination.put(at + 20, 2)
            destination.put(at + 21, 4)
            put16(destination, at + 22, synMss)
        }
        val start = payload.position()
        for (i in 0 until payloadSize) {
            destination.put(at + tcpHeader + i, payload.get(start + i))
        }
        val pseudo = if (key.version == 4)
            sumWords(destination, 12, 8, TCP.toLong() + tcpHeader + payloadSize)
        else sumWords(destination, 8, 32, TCP.toLong() + tcpHeader + payloadSize)
        put16(destination, at + 16,
            checksum(destination, at, tcpHeader + payloadSize, pseudo))
        destination.position(0)
        destination.limit(total)
        return total
    }

    private fun writeArray(a: ByteArray, i: Int, n: Long, count: Int) {
        for (j in 0 until count)
            a[i + j] = (n ushr ((count - 1 - j) * 8)).toByte()
    }
}
