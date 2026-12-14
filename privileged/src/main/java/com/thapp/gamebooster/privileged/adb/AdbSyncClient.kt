package com.thapp.gamebooster.privileged.adb

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.withTimeout

class AdbSyncClient @javax.inject.Inject constructor() {
    suspend fun push(
        session: AdbClientEngine.Session,
        file: File,
        remotePath: String,
        timeoutMillis: Long = 30_000,
    ) = withTimeout(timeoutMillis) {
        require(file.isFile && file.length() in 1..134_217_728L)
        require(remotePath.startsWith("/data/local/tmp/gamebooster_adb_"))
        require(remotePath.length < 200 &&
            remotePath.matches(Regex("[A-Za-z0-9_/.-]+")))

        val filenameAndMode = "$remotePath,33216"
            .toByteArray(StandardCharsets.UTF_8)
        session.openAdbStream("sync:", 5_000).use { stream ->
            stream.write(header("SEND", filenameAndMode.size) + filenameAndMode)
            val bytes = ByteArray(16_384)
            FileInputStream(file).use { input ->
                while (true) {
                    val n = input.read(bytes)
                    if (n < 0) break
                    if (n == 0) continue
                    stream.write(header("DATA", n) + bytes.copyOf(n))
                }
            }
            val timestamp = (file.lastModified() / 1_000L)
                .coerceIn(0L, 0xFFFF_FFFFL).toInt()
            stream.write(header("DONE", timestamp))
            val reader = Reader(stream)
            val tag = reader.readBytes(4).toString(StandardCharsets.US_ASCII)
            val length = get32(reader.readBytes(4))
            when (tag) {
                "OKAY" -> {
                    if (length != 0) throw IOException("Unexpected SYNC OKAY payload")
                }
                "FAIL" -> {
                    if (length !in 1..4096) throw IOException("Invalid SYNC failure size")
                    val reason = reader.readBytes(length).toString(StandardCharsets.UTF_8)
                    throw IOException("ADB SYNC rejected transfer: " + reason.take(300))
                }
                else -> throw IOException("Unexpected ADB SYNC response: $tag")
            }
        }
    }

    private fun header(type: String, value: Int): ByteArray {
        require(type.length == 4)
        return ByteArray(8).also {
            type.toByteArray(StandardCharsets.US_ASCII).copyInto(it, 0)
            AdbWire.put32(it, 4, value)
        }
    }

    private fun get32(value: ByteArray): Int = AdbWire.get32(value, 0)

    private class Reader(private val stream: AdbClientEngine.Stream) {
        private var pending = ByteArray(0)

        suspend fun readBytes(count: Int): ByteArray {
            require(count in 1..4096)
            while (pending.size < count) {
                val next = stream.read(15_000)
                    ?: throw IOException("ADB SYNC stream ended prematurely")
                if (pending.size + next.size > 69_632)
                    throw IOException("ADB SYNC response exceeded bounds")
                pending += next
            }
            return pending.copyOfRange(0, count).also {
                pending = pending.copyOfRange(count, pending.size)
            }
        }
    }
}
