package com.thapp.gamebooster.infrastructure.ipc

import java.io.DataInputStream
import java.io.DataOutputStream

object BinaryProtocolCodec {
    const val MAX_FRAME_BYTES = 4096
    const val VERSION = 1
    const val PING = 1
    const val STATUS = 2
    const val SHUTDOWN = 3

    data class Reply(val operation: Int, val status: Int, val message: String) {
        val successful: Boolean get() = status == 0
    }

    fun buildRequestFrame(operation: Int): ByteArray {
        require(operation in PING..SHUTDOWN)
        return byteArrayOf('G'.code.toByte(), 'B'.code.toByte(), VERSION.toByte(), operation.toByte())
    }

    fun decodeResponse(bytes: ByteArray, expectedOperation: Int): Reply {
        require(bytes.size in 5..MAX_FRAME_BYTES)
        require(bytes[0] == 'G'.code.toByte() && bytes[1] == 'B'.code.toByte())
        require(bytes[2].toInt() == VERSION && bytes[3].toInt() == expectedOperation)
        val status = bytes[4].toInt() and 0xff
        return Reply(expectedOperation, status, bytes.copyOfRange(5, bytes.size).toString(Charsets.UTF_8))
    }

    fun readFramed(input: DataInputStream): ByteArray {
        val count = input.readInt()
        require(count in 4..MAX_FRAME_BYTES) { "Invalid native frame length" }
        return ByteArray(count).also(input::readFully)
    }

    fun writeFramed(output: DataOutputStream, payload: ByteArray) {
        require(payload.size in 4..MAX_FRAME_BYTES)
        output.writeInt(payload.size)
        output.write(payload)
        output.flush()
    }
}
