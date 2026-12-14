package com.thapp.gamebooster.core.net

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

object DnsWireCodec {
    const val MAX_MESSAGE_BYTES = 1232

    const val MAX_PASSTHROUGH_MESSAGE_BYTES = 1452
    const val MAX_ANSWERS = 16
    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    private const val HEADER_BYTES = 12

    data class Question(
        val transactionId: Int,
        val name: String,
        val qType: Int,
        val wireQuestion: ByteArray,
        val recursionDesired: Boolean,
        val cacheEligible: Boolean,
    ) {
        val questionLength: Int get() = wireQuestion.size
        val responseSize: Int get() = HEADER_BYTES + questionLength
        val wireKey: String get() =
            String(wireQuestion, StandardCharsets.ISO_8859_1)
    }

    data class PositiveAnswer(
        val originalTtls: IntArray,
        val ttlOffsets: IntArray,
        val positiveMinimumTtl: Long,
    )

    fun readQuery(packet: ByteBuffer, at: Int, length: Int): Question? =
        parseQuery(packet, at, length, allowOtherTypes = false)

    fun readQueryOpaque(packet: ByteBuffer, at: Int, length: Int): Question? =
        parseQuery(packet, at, length, allowOtherTypes = true)

    private fun parseQuery(
        packet: ByteBuffer, at: Int, length: Int,
        allowOtherTypes: Boolean,
    ): Question? {
        val maxBytes = if (allowOtherTypes) MAX_PASSTHROUGH_MESSAGE_BYTES
            else MAX_MESSAGE_BYTES
        if (!within(packet, at, length) ||
            length !in (HEADER_BYTES + 5)..maxBytes) return null
        val flags = u16(packet, at + 2)
        if ((flags and 0xF800) != 0 || (flags and 0x0070) != 0 ||
            (flags and 0x0200) != 0) return null
        if (u16(packet, at + 4) != 1 ||
            u16(packet, at + 6) != 0 || u16(packet, at + 8) != 0) return null
        val additional = u16(packet, at + 10)
        if (additional !in 0..1) return null

        val wireEnd = readNameEnd(packet, at + HEADER_BYTES, at + length)
            ?: return null
        if (wireEnd + 4 > at + length) return null
        val type = u16(packet, wireEnd)
        val clazz = u16(packet, wireEnd + 2)
        if (clazz != 1 || type == 0 ||
            (!allowOtherTypes && type != TYPE_A && type != TYPE_AAAA))
            return null
        val trailing = wireEnd + 4
        val simple = additional == 0 && trailing == at + length

        if (!simple && additional == 1) {
            if (trailing + 11 > at + length || u8(packet, trailing) != 0 ||
                u16(packet, trailing + 1) != 41) return null
            val optSize = u16(packet, trailing + 9)
            if (trailing + 11 + optSize != at + length) return null
        } else if (!simple) return null

        val size = trailing - (at + HEADER_BYTES)
        val question = ByteArray(size)
        for (i in question.indices)
            question[i] = packet.get(at + HEADER_BYTES + i)
        return Question(
            transactionId = u16(packet, at),
            name = nameFromWire(question) ?: return null,
            qType = type,
            wireQuestion = question,
            recursionDesired = (flags and 0x0100) != 0,
            cacheEligible = simple && !allowOtherTypes,
        )
    }

    fun writeNxDomain(question: Question, output: ByteBuffer): Int {
        val len = question.responseSize
        if (len > output.capacity()) return 0
        output.clear()
        put16(output, 0, question.transactionId)

        put16(output, 2, 0x8003 or
            (if (question.recursionDesired) 0x0100 else 0))
        put16(output, 4, 1)
        put16(output, 6, 0)
        put16(output, 8, 0)
        put16(output, 10, 0)
        for (i in question.wireQuestion.indices)
            output.put(HEADER_BYTES + i, question.wireQuestion[i])
        output.position(0)
        output.limit(len)
        return len
    }

    fun matchesReply(
        query: Question,
        packet: ByteBuffer,
        at: Int,
        length: Int,
    ): Boolean {
        val maxBytes = if (query.cacheEligible) MAX_MESSAGE_BYTES
            else MAX_PASSTHROUGH_MESSAGE_BYTES
        if (!within(packet, at, length) ||
            length !in (HEADER_BYTES + query.questionLength)..maxBytes)
            return false
        if (u16(packet, at) != query.transactionId) return false
        val flags = u16(packet, at + 2)
        if ((flags and 0x8000) == 0 || (flags and 0x7800) != 0 ||
            (flags and 0x0040) != 0 || u16(packet, at + 4) != 1)
            return false
        if (((flags and 0x0100) != 0) != query.recursionDesired)
            return false
        for (i in query.wireQuestion.indices) {
            if (packet.get(at + HEADER_BYTES + i) != query.wireQuestion[i])
                return false
        }
        return true
    }

    fun positiveAnswer(
        query: Question, packet: ByteBuffer, at: Int, length: Int,
    ): PositiveAnswer? {
        if (!query.cacheEligible || !matchesReply(query, packet, at, length))
            return null
        val flags = u16(packet, at + 2)
        if ((flags and 0x0200) != 0 || (flags and 15) != 0 ||
            (flags and 0x0030) != 0 ||
            u16(packet, at + 8) != 0 || u16(packet, at + 10) != 0)
            return null
        val answers = u16(packet, at + 6)
        if (answers !in 1..MAX_ANSWERS) return null

        var cursor = at + HEADER_BYTES + query.questionLength
        val original = IntArray(answers)
        val offsets = IntArray(answers)
        var minTtl = Long.MAX_VALUE
        val end = at + length
        repeat(answers) { idx ->
            if (cursor >= end) return null

            if (cursor + 2 <= end &&
                u8(packet, cursor) == 0xC0 &&
                u8(packet, cursor + 1) == 0x0C) {
                cursor += 2
            } else {
                val rawEnd = cursor + query.questionLength - 4
                if (rawEnd + 10 > end) return null
                for (i in 0 until query.questionLength - 4) {
                    if (packet.get(cursor + i) != query.wireQuestion[i])
                        return null
                }
                cursor = rawEnd
            }
            if (cursor + 10 > end || u16(packet, cursor) != query.qType ||
                u16(packet, cursor + 2) != 1) return null
            val ttl = u32(packet, cursor + 4)
            val dataSize = u16(packet, cursor + 8)
            if (dataSize != (if (query.qType == TYPE_A) 4 else 16))
                return null
            if (cursor + 10 + dataSize > end ||
                ttl == 0L || ttl > Int.MAX_VALUE.toLong()) return null
            original[idx] = ttl.toInt()
            offsets[idx] = cursor + 4 - at
            minTtl = minOf(minTtl, ttl)
            cursor += 10 + dataSize
        }
        if (cursor != end) return null
        return PositiveAnswer(original, offsets, minTtl)
    }

    fun patchTransactionId(buffer: ByteBuffer, id: Int) {
        require(id in 0..65535 && buffer.limit() >= 2)
        put16(buffer, 0, id)
    }

    fun patchTtl(buffer: ByteBuffer, position: Int, value: Long) {
        require(value in 0..0xFFFF_FFFFL &&
            position >= 0 && position + 4 <= buffer.limit())
        for (i in 0..3)
            buffer.put(position + i, (value ushr (24 - 8 * i)).toByte())
    }

    private fun readNameEnd(
        packet: ByteBuffer, start: Int, end: Int,
    ): Int? {
        var position = start
        var fullLength = 0
        while (position < end) {
            val size = u8(packet, position++)
            if (size == 0) return if (fullLength > 0) position else null
            if (size > 63 || position + size > end ||
                fullLength + size + 1 > 253) return null
            for (i in 0 until size) {
                val c = u8(packet, position + i)
                if (!((c in 65..90) || (c in 97..122) ||
                        (c in 48..57) || c == 45 || c == 95))
                    return null
            }
            fullLength += size + 1
            position += size
        }
        return null
    }

    private fun nameFromWire(wire: ByteArray): String? {
        val labels = ArrayList<String>(5)
        var i = 0
        val end = wire.size - 4
        while (i < end) {
            val n = wire[i++].toInt() and 255
            if (n == 0) break
            if (n > 63 || i + n > end) return null
            labels.add(String(wire, i, n, StandardCharsets.US_ASCII).lowercase())
            i += n
        }
        return if (labels.isEmpty() || i != end) null
        else labels.joinToString(".")
    }

    private fun within(bytes: ByteBuffer, start: Int, size: Int): Boolean =
        start >= 0 && size >= 0 &&
            start <= bytes.limit() && size <= bytes.limit() - start
}
