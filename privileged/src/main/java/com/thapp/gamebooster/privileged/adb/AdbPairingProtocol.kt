package com.thapp.gamebooster.privileged.adb

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object AdbPairingProtocol {
    private const val MAX_PAYLOAD = 16384
    private const val PEER_INFO_SIZE = 8192
    private const val SPAKE2_MSG = 0
    private const val PEER_INFO = 1
    private const val ADB_DEVICE_GUID = 1
    private const val ADB_RSA_PUB_KEY = 0
    private val clientName = "adb pair client\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val serverName = "adb pair server\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val hkdfInfo = "adb pairing_auth aes-128-gcm key"
        .toByteArray(StandardCharsets.US_ASCII)

    data class Packet(val type: Int, val payload: ByteArray)

    fun writePacket(output: OutputStream, type: Int, payload: ByteArray) {
        require(type == SPAKE2_MSG || type == PEER_INFO)
        require(payload.size in 1..MAX_PAYLOAD)
        val header = byteArrayOf(
            1, type.toByte(),
            (payload.size ushr 24).toByte(),
            (payload.size ushr 16).toByte(),
            (payload.size ushr 8).toByte(),
            payload.size.toByte(),
        )
        output.write(header)
        output.write(payload)
        output.flush()
    }

    fun readPacket(input: InputStream, expectedType: Int): ByteArray {
        val header = ByteArray(6)
        readFully(input, header)
        if (header[0].toInt() != 1 ||
            (header[1].toInt() and 255) != expectedType
        ) {
            throw IOException("Unrecognized ADB pairing protocol or packet type")
        }
        val length = ((header[2].toInt() and 255) shl 24) or
            ((header[3].toInt() and 255) shl 16) or
            ((header[4].toInt() and 255) shl 8) or
            (header[5].toInt() and 255)
        if (length !in 1..MAX_PAYLOAD) throw IOException("Invalid ADB pairing frame size")
        return ByteArray(length).also { readFully(input, it) }
    }

    private fun readFully(input: InputStream, dst: ByteArray) {
        var offset = 0
        while (offset < dst.size) {
            val received = input.read(dst, offset, dst.size - offset)
            if (received <= 0) throw EOFException("Truncated ADB pairing frame")
            offset += received
        }
    }

    fun pair(
        input: InputStream,
        output: OutputStream,
        code: CharArray,
        exporter: ByteArray,
        publicKey: ByteArray,
    ): String {
        require(code.size == 6 && code.all { it in '0'..'9' })
        require(exporter.size == 64)
        require(publicKey.isNotEmpty() && publicKey.size <= PEER_INFO_SIZE - 1)
        val secret = ByteArray(6 + exporter.size)
        for (i in code.indices) secret[i] = code[i].code.toByte()
        exporter.copyInto(secret, 6)
        val peerInfo = ByteArray(PEER_INFO_SIZE)
        peerInfo[0] = ADB_RSA_PUB_KEY.toByte()
        publicKey.copyInto(peerInfo, 1)
        try {
            Spake2Ed25519(Spake2Ed25519.Role.ALICE, clientName, serverName).use { spake ->
                val first = spake.generateMessage(secret)
                require(first.size == 32) { "SPAKE2 public message must have 32 bytes" }
                writePacket(output, SPAKE2_MSG, first)
                val theirs = readPacket(input, SPAKE2_MSG)
                if (theirs.size != 32) throw IOException("Invalid peer SPAKE2 message")
                val shared = spake.processMessage(theirs)
                    ?: throw IOException("SPAKE2 password verification failed")
                try {
                    val key = hkdfSha256(shared, hkdfInfo, 16)
                    try {
                        val cipherText = crypt(true, key, peerInfo)
                        writePacket(output, PEER_INFO, cipherText)
                        val encryptedGuid = readPacket(input, PEER_INFO)
                        val decrypted = crypt(false, key, encryptedGuid)
                        if (decrypted.size != PEER_INFO_SIZE ||
                            (decrypted[0].toInt() and 255) != ADB_DEVICE_GUID
                        ) {
                            throw IOException("Unexpected ADB pairing peer identity")
                        }
                        val end = (1 until decrypted.size)
                            .firstOrNull { decrypted[it] == 0.toByte() } ?: -1
                        if (end !in 9..129) throw IOException("Invalid ADB device GUID length")
                        val guid = String(decrypted, 1, end - 1, StandardCharsets.US_ASCII)
                        if (guid.length !in 8..128 ||
                            !guid.all {
                                it.isLetterOrDigit() || it == '_' || it == '-' || it == '.'
                            }
                        ) {
                            throw IOException("ADB GUID contains invalid characters")
                        }
                        return guid
                    } finally {
                        key.fill(0)
                    }
                } finally {
                    shared.fill(0)
                }
            }
        } finally {
            secret.fill(0)
            peerInfo.fill(0)
            code.fill('\u0000')
            exporter.fill(0)
        }
    }

    internal fun hkdfSha256(ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..32)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        return try {
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(info)
            mac.update(1.toByte())
            mac.doFinal().copyOf(length)
        } finally {
            prk.fill(0)
        }
    }

    internal fun crypt(encrypt: Boolean, key: ByteArray, packet: ByteArray): ByteArray {
        if (!encrypt && packet.size !in 17..MAX_PAYLOAD) {
            throw IOException("Invalid encrypted peer-info length")
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, ByteArray(12)),
        )
        return cipher.doFinal(packet)
    }
}
