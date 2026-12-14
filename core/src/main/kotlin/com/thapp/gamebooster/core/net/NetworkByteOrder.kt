package com.thapp.gamebooster.core.net

import java.nio.ByteBuffer

internal fun u8(b: ByteBuffer, at: Int): Int = b.get(at).toInt() and 0xff

internal fun u16(b: ByteBuffer, at: Int): Int =
    (u8(b, at) shl 8) or u8(b, at + 1)

internal fun u32(b: ByteBuffer, at: Int): Long =
    (u16(b, at).toLong() shl 16) or u16(b, at + 2).toLong()

internal fun u64(b: ByteBuffer, at: Int): Long =
    (u32(b, at) shl 32) or u32(b, at + 4)

internal fun put16(b: ByteBuffer, at: Int, number: Int) {
    b.put(at, (number ushr 8).toByte())
    b.put(at + 1, number.toByte())
}

internal fun put32(b: ByteBuffer, at: Int, number: Long) {
    for (i in 0 until 4) b.put(at + i, (number ushr (24 - 8 * i)).toByte())
}

internal fun put64(b: ByteBuffer, at: Int, number: Long) {
    for (i in 0 until 8) b.put(at + i, (number ushr (56 - 8 * i)).toByte())
}

internal fun sumWords(b: ByteBuffer, at: Int, length: Int, seed: Long): Long {
    var total = seed
    var i = at
    while (i + 1 < at + length) {
        total += u16(b, i)
        i += 2
    }
    if (i < at + length) total += u8(b, i).toLong() shl 8
    return total
}

internal fun checksum(b: ByteBuffer, at: Int, length: Int, seed: Long): Int {
    var total = sumWords(b, at, length, seed)
    while (total ushr 16 != 0L) total = (total and 0xffffL) + (total ushr 16)
    return (total.inv() and 0xffffL).toInt()
}
