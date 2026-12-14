package com.thapp.gamebooster.privileged.adb

import java.math.BigInteger
import java.security.interfaces.RSAPublicKey

internal object AdbPublicKeyCodec {
    private val MOD_32 = BigInteger.ONE.shiftLeft(32)
    fun encode(key: RSAPublicKey): String {
        val n = key.modulus
        require(n.bitLength() == 2048 && key.publicExponent == BigInteger.valueOf(65537))
        val n0 = n.mod(MOD_32)
        val inverse = n0.modInverse(MOD_32).negate().mod(MOD_32).toInt()
        val rr = BigInteger.ONE.shiftLeft(4096).mod(n)
        val out = ByteArray(524)
        AdbWire.put32(out, 0, 64)
        AdbWire.put32(out, 4, inverse)
        putLittle(n, out, 8)
        putLittle(rr, out, 264)
        AdbWire.put32(out, 520, 65537)
        return base64(out) + " gamebooster@android"
    }

    private fun base64(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val result = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val a = bytes[i++].toInt() and 255
            val b = if (i < bytes.size) bytes[i++].toInt() and 255 else -1
            val c = if (i < bytes.size) bytes[i++].toInt() and 255 else -1
            result.append(alphabet[a ushr 2])
            result.append(alphabet[((a and 3) shl 4) or (if (b >= 0) b ushr 4 else 0)])
            result.append(if (b < 0) '=' else alphabet[((b and 15) shl 2) or (if (c >= 0) c ushr 6 else 0)])
            result.append(if (c < 0) '=' else alphabet[c and 63])
        }
        return result.toString()
    }

    private fun putLittle(number: BigInteger, output: ByteArray, offset: Int) {
        val big = number.toByteArray()
        require(big.size in 1..257)
        for (i in 0 until 256) {
            output[offset + i] = if (i < big.size) big[big.size - 1 - i] else 0
        }
    }
}
