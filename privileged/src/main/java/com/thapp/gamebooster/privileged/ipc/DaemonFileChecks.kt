package com.thapp.gamebooster.privileged.ipc

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

internal object DaemonFileChecks {
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(COPY_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") {
            "%02x".format(it.toInt() and 0xff)
        }
    }

    fun validElf(file: File, abi: String): Boolean {
        if (!file.isFile || file.length() < ELF_HEADER_SIZE) return false
        val header = ByteArray(ELF_HEADER_SIZE)
        FileInputStream(file).use { if (it.read(header) != header.size) return false }
        val elfType = (header[16].toInt() and 0xff) or
            ((header[17].toInt() and 0xff) shl 8)
        val elfClass = if (abi == "arm64-v8a" || abi == "x86_64") 2 else 1
        val machine = (header[18].toInt() and 0xff) or
            ((header[19].toInt() and 0xff) shl 8)
        val expectedMachine = when (abi) {
            "arm64-v8a" -> 183
            "armeabi-v7a" -> 40
            "x86_64" -> 62
            "x86" -> 3
            else -> return false
        }
        return header[0] == 0x7f.toByte() && header[1] == 'E'.code.toByte() &&
            header[2] == 'L'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[4] == elfClass.toByte() && header[5] == 1.toByte() &&
            elfType == 3 && machine == expectedMachine
    }

    private const val COPY_BUFFER_SIZE = 8_192
    private const val ELF_HEADER_SIZE = 20
}
