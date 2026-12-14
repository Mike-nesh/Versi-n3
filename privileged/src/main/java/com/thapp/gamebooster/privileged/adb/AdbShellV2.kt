package com.thapp.gamebooster.privileged.adb

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.withTimeout

object AdbShellV2 {
    data class Result(val exitCode: Int, val stdout: String, val stderr: String)

    suspend fun executeAdbShellV2Command(
        session: AdbClientEngine.Session,
        command: String,
        timeoutMillis: Long = 5_000L,
        maxOutputBytes: Int = 16_384,
    ): Result {
        require(timeoutMillis in 250L..120_000L)
        require(command.isNotEmpty() && command.length <= 2000)
        require(maxOutputBytes in 128..262_144)
        return withTimeout(timeoutMillis) {
            session.openAdbStream("shell,v2,raw:$command", timeoutMillis).use { stream ->
                val decoder = Decoder(maxOutputBytes)
                while (!decoder.hasExited) {
                    val bytes = stream.read(timeoutMillis)
                        ?: throw IOException("ADB shell,v2 closed without EXIT status")
                    decoder.feed(bytes)
                }
                decoder.result()
            }
        }
    }

    internal class Decoder(private val limit: Int) {
        private var pending = ByteArray(0)
        private val stdout = ByteArrayOutputStream()
        private val stderr = ByteArrayOutputStream()
        private var exit: Int? = null
        val hasExited: Boolean get() = exit != null

        fun feed(bytes: ByteArray) {
            if (exit != null) throw IOException("Data after shell,v2 EXIT")
            if (bytes.size > 262_144) throw IOException("ADB shell frame too large")
            if (bytes.isNotEmpty()) pending += bytes
            var cursor = 0
            while (pending.size - cursor >= 5) {
                val kind = pending[cursor].toInt() and 0xff
                val length = (pending[cursor + 1].toLong() and 255L) or
                    ((pending[cursor + 2].toLong() and 255L) shl 8) or
                    ((pending[cursor + 3].toLong() and 255L) shl 16) or
                    ((pending[cursor + 4].toLong() and 255L) shl 24)
                if (length > 262_144L) throw IOException("Unbounded ADB shell record")
                val n = length.toInt()
                if (pending.size - cursor - 5 < n) break
                val position = cursor + 5
                when (kind) {
                    1, 2 -> {
                        val output = if (kind == 1) stdout else stderr
                        if (stdout.size().toLong() + stderr.size() + n > limit) {
                            throw IOException("ADB shell output exceeded configured bound")
                        }
                        output.write(pending, position, n)
                    }
                    3 -> {
                        if (n != 1 && n != 4) throw IOException("Invalid ADB shell exit length")
                        val code = if (n == 1) {
                            pending[position].toInt() and 255
                        } else {
                            (pending[position].toInt() and 255) or
                                ((pending[position + 1].toInt() and 255) shl 8) or
                                ((pending[position + 2].toInt() and 255) shl 16) or
                                ((pending[position + 3].toInt() and 255) shl 24)
                        }
                        exit = code
                        if (pending.size != cursor + 5 + n) {
                            throw IOException("Unexpected records after ADB shell EXIT")
                        }
                    }
                    else -> throw IOException("Unrecognized ADB shell output channel")
                }
                cursor = position + n
            }
            if (cursor > 0) pending = pending.copyOfRange(cursor, pending.size)
            if (pending.size > 262_149) throw IOException("ADB shell record buffer exceeded")
        }

        fun result(): Result = Result(
            exitCode = exit ?: throw IOException("ADB shell EXIT missing"),
            stdout = stdout.toByteArray().toString(Charsets.UTF_8),
            stderr = stderr.toByteArray().toString(Charsets.UTF_8),
        )
    }
}
