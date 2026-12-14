package com.thapp.gamebooster.infrastructure.ipc

import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

object GbmdCodec {
    const val VERSION = 2
    const val HEADER_BYTES = 20
    const val CRC_BYTES = 4
    const val MAX_PAYLOAD_BYTES = 65_536
    const val READ_DIAGNOSTICS = 1
    const val APPLY_TUNING = 2
    const val RESTORE_TUNING = 3
    const val SESSION_START = 4
    const val SESSION_STOP = 5
    const val QUERY = 6
    const val CONTROL = 7
    const val RESPONSE_FLAG = 0x80
    const val MAX_SEQUENCE = 0xffff_ffffL
    const val MAX_CONTROL_PAYLOAD_BYTES = 256
    const val MIN_SUBSYSTEM_ID = 1
    const val MAX_SUBSYSTEM_ID = 17

    private val magic = byteArrayOf('G'.code.toByte(), 'B'.code.toByte(),
        'M'.code.toByte(), 'D'.code.toByte())

    class ProtocolViolation(message: String) : IllegalArgumentException(message)

    class Packet(
        val flags: Int,
        val subsystemId: Int,
        val opcode: Int,
        val sequence: Long,
        val payload: ByteArray,
    )

    data class Diagnostics(
        val subsystemId: Int,
        val status: Int,
        val state: Int?,
        val supported: Boolean?,
        val cycles: Long?,
        val errors: Long?,
    ) {
        val successful: Boolean get() = status == 0
        val statusText: String get() = statusLabel(status)
    }

    data class CommandReply(
        val subsystemId: Int,
        val opcode: Int,
        val status: Int,
        val body: String,
    ) {
        val successful: Boolean get() = status == 0
        val statusText: String get() = statusLabel(status)
    }

    fun diagnosticRequest(subsystemId: Int, sequence: Long): ByteArray {
        require(subsystemId in MIN_SUBSYSTEM_ID..MAX_SUBSYSTEM_ID)
        require(sequence in 1..MAX_SEQUENCE)
        return encode(Packet(0, subsystemId, READ_DIAGNOSTICS,
            sequence, byteArrayOf()))
    }

    fun commandRequest(
        subsystemId: Int,
        opcode: Int,
        payload: ByteArray,
        sequence: Long,
    ): ByteArray {
        if (opcode == SESSION_START || opcode == SESSION_STOP) {
            require(subsystemId == 0)
        } else {
            require(subsystemId in MIN_SUBSYSTEM_ID..MAX_SUBSYSTEM_ID)
        }
        require(sequence in 1..MAX_SEQUENCE)
        require(payload.size <= MAX_CONTROL_PAYLOAD_BYTES) {
            "GBMD control payload exceeds 256-byte cap."
        }
        return encode(Packet(0, subsystemId, opcode, sequence, payload))
    }

    fun decodeCommandReply(
        response: Packet,
        expectedSubsystemId: Int,
        expectedOpcode: Int,
        expectedSequence: Long,
    ): CommandReply {
        if (response.flags != RESPONSE_FLAG ||
            response.subsystemId != expectedSubsystemId ||
            response.opcode != expectedOpcode ||
            response.sequence != expectedSequence) {
            throw ProtocolViolation("GBMD reply does not match the request.")
        }
        val payload = response.payload
        if (payload.isEmpty()) throw ProtocolViolation("GBMD status missing.")
        val status = payload[0].toInt() and 0xff
        if (status !in 0..6) throw ProtocolViolation("Unknown GBMD response status.")
        val body = if (status == 0 && payload.size > 1) {
            payload.copyOfRange(1, payload.size).toString(Charsets.UTF_8)
        } else {
            ""
        }
        return CommandReply(expectedSubsystemId, expectedOpcode, status, body)
    }

    private fun statusLabel(status: Int): String = when (status) {
        0 -> "ok"
        1 -> "invalid-request"
        2 -> "unknown-subsystem"
        3 -> "unknown-operation"
        4 -> "insufficient-privilege"
        5 -> "capability-unavailable"
        6 -> "internal-failure"
        else -> "invalid-status"
    }

    fun encode(packet: Packet): ByteArray {
        require(packet.flags in 0..255)
        require(packet.subsystemId in 0..65535)
        require(packet.opcode in 0..65535)
        require(packet.sequence in 0..MAX_SEQUENCE)
        require(packet.payload.size <= MAX_PAYLOAD_BYTES) {
            "GBMD payload exceeds maximum before allocation."
        }
        val total = HEADER_BYTES + packet.payload.size + CRC_BYTES
        val bytes = ByteArray(total)
        val frame = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        frame.put(magic)
        frame.put(VERSION.toByte())
        frame.put(packet.flags.toByte())
        frame.putShort(packet.subsystemId.toShort())
        frame.putShort(packet.opcode.toShort())
        frame.putShort(0)
        frame.putInt(packet.sequence.toInt())
        frame.putInt(packet.payload.size)
        frame.put(packet.payload)
        val crc = CRC32()
        crc.update(bytes, 0, total - CRC_BYTES)
        frame.putInt(crc.value.toInt())
        return bytes
    }

    fun readFrom(input: DataInputStream): Packet {

        val header = ByteArray(HEADER_BYTES)
        input.readFully(header)
        validateHeader(header)
        val size = int32le(header, 16)
        if (size < 0 || size > MAX_PAYLOAD_BYTES)
            throw ProtocolViolation("GBMD payload length is not allowed.")

        val bodyWithCrc = ByteArray(size + CRC_BYTES)
        input.readFully(bodyWithCrc)
        val crc = CRC32()
        crc.update(header)
        crc.update(bodyWithCrc, 0, size)
        val receivedCrc = int32le(bodyWithCrc, size).toLong() and MAX_SEQUENCE
        if (crc.value != receivedCrc)
            throw ProtocolViolation("GBMD CRC32 mismatch.")

        val bytes = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        return Packet(
            flags = header[5].toInt() and 0xff,
            subsystemId = bytes.getShort(6).toInt() and 0xffff,
            opcode = bytes.getShort(8).toInt() and 0xffff,
            sequence = int32le(header, 12).toLong() and MAX_SEQUENCE,
            payload = bodyWithCrc.copyOfRange(0, size),
        )
    }

    fun decodeDiagnostics(
        response: Packet,
        expectedSubsystemId: Int,
        expectedSequence: Long,
    ): Diagnostics {
        if (response.flags != RESPONSE_FLAG ||
            response.subsystemId != expectedSubsystemId ||
            response.opcode != READ_DIAGNOSTICS ||
            response.sequence != expectedSequence) {
            throw ProtocolViolation("GBMD reply does not match the request.")
        }
        val payload = response.payload
        if (payload.isEmpty()) throw ProtocolViolation("GBMD status missing.")
        val status = payload[0].toInt() and 0xff
        if (status !in 0..6)
            throw ProtocolViolation("Unknown GBMD response status.")
        if (status != 0) {
            if (payload.size != 1)
                throw ProtocolViolation("Denied GBMD replies must contain only status.")
            return Diagnostics(expectedSubsystemId, status, null, null, null, null)
        }

        if (payload.size != 19)
            throw ProtocolViolation("GBMD diagnostics payload has wrong size.")
        val state = payload[1].toInt() and 0xff
        val support = payload[2].toInt() and 0xff
        if (state !in 0..4 || support != 1)
            throw ProtocolViolation("GBMD diagnostics state is inconsistent.")
        val values = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val cycles = values.getLong(3)
        val errors = values.getLong(11)
        if (cycles < 0L || errors < 0L)
            throw ProtocolViolation("GBMD diagnostic counter exceeds signed range.")
        return Diagnostics(expectedSubsystemId, status, state, true, cycles, errors)
    }

    private fun validateHeader(header: ByteArray) {
        if (!header.copyOfRange(0, 4).contentEquals(magic) ||
            header[4].toInt() != VERSION ||
            header[10] != 0.toByte() || header[11] != 0.toByte()) {
            throw ProtocolViolation("Invalid GBMD magic, version or reserved bits.")
        }
    }

    private fun int32le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)
}
