package com.thapp.gamebooster.core.net

import java.nio.ByteBuffer

internal fun invalidV4Destination(address: Long): Boolean {
    val first = ((address ushr 24) and 255).toInt()
    val second = ((address ushr 16) and 255).toInt()
    return first == 0 || first == 127 || first >= 224 ||
        (first == 169 && second == 254)
}

internal fun invalidV6Destination(packet: ByteBuffer, at: Int): Boolean {
    val first = u8(packet, at)
    val second = u8(packet, at + 1)
    if (first == 0xff || (first == 0xfe && (second and 0xc0) == 0x80)) return true
    var nonzero = 0
    for (i in 0 until 16) nonzero = nonzero or u8(packet, at + i)
    if (nonzero == 0) return true
    var prefixZero = true
    for (i in 0 until 15) if (u8(packet, at + i) != 0) prefixZero = false
    return prefixZero && u8(packet, at + 15) == 1
}
