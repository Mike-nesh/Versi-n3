package com.thapp.gamebooster.privileged.adb

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal object AdbWire {
    const val CNXN = 0x4e584e43
    const val AUTH = 0x48545541
    const val OPEN = 0x4e45504f
    const val OKAY = 0x59414b4f
    const val CLSE = 0x45534c43
    const val WRTE = 0x45545257
    const val STLS = 0x534c5453
    const val VERSION = 0x01000001

    const val LOCAL_MAX = 64 * 1024
    const val ABSOLUTE_MAX = 256 * 1024

    data class Frame(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

    fun put32(bytes: ByteArray, offset: Int, value: Int) {
        for (i in 0..3) bytes[offset + i] = (value ushr (i * 8)).toByte()
    }

    fun get32(bytes: ByteArray, offset: Int): Int {
        var value = 0
        for (i in 0..3) value = value or ((bytes[offset + i].toInt() and 255) shl (i * 8))
        return value
    }

    private fun sum(payload: ByteArray): Int {
        var result = 0
        for (b in payload) result += b.toInt() and 255
        return result
    }

    fun encode(frame: Frame): ByteArray {
        require(frame.payload.size <= ABSOLUTE_MAX)
        val header = ByteArray(24 + frame.payload.size)
        put32(header, 0, frame.command)
        put32(header, 4, frame.arg0)
        put32(header, 8, frame.arg1)
        put32(header, 12, frame.payload.size)
        put32(header, 16, sum(frame.payload))
        put32(header, 20, frame.command.inv())
        frame.payload.copyInto(header, 24)
        return header
    }

    fun write(out: OutputStream, frame: Frame) {
        out.write(encode(frame))
        out.flush()
    }

    fun read(input: InputStream): Frame {
        val header = ByteArray(24)
        readFully(input, header)
        val cmd = get32(header, 0)
        val length = get32(header, 12)
        if (get32(header, 20) != cmd.inv() || length < 0 || length > ABSOLUTE_MAX) {
            throw IOException("Invalid ADB frame header")
        }
        val payload = ByteArray(length)
        readFully(input, payload)

        val checksum = get32(header, 16)
        if (checksum != 0 && checksum != sum(payload))
            throw IOException("Invalid ADB checksum")
        return Frame(cmd, get32(header, 4), get32(header, 8), payload)
    }

    private fun readFully(input: InputStream, data: ByteArray) {
        var read = 0
        while (read < data.size) {
            val n = input.read(data, read, data.size - read)
            if (n < 0) throw EOFException("ADB transport disconnected")
            if (n == 0) continue
            read += n
        }
    }
}
