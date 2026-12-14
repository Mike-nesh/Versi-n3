package com.thapp.gamebooster.privileged.root

import com.thapp.gamebooster.privileged.R
import com.thapp.gamebooster.privileged.ipc.CommandDiagnostic
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal object BoundedProcess {
    data class Result(val exitCode: Int, val stdout: String, val stderr: String)

    suspend fun runBoundedProcess(arguments: List<String>, timeoutMillis: Long, outputLimit: Int = 65_536): Result? =
        collectProcessOutput(timeoutMillis, outputLimit) { ProcessBuilder(arguments).start() }

    @Suppress("UNUSED_PARAMETER")
    suspend fun collectProcessOutput(
        timeoutMillis: Long,
        outputLimit: Int = 65_536,
        hasExited: (Process) -> Boolean = { process ->
            try {
                process.exitValue()
                true
            } catch (_: IllegalThreadStateException) {
                false
            }
        },
        terminate: (Process) -> Unit = { process ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) process.destroyForcibly()
            else process.destroy()
        },
        inputBytes: ByteArray? = null,
        stdoutLinePattern: Regex? = null,
        start: () -> Process,
    ): Result? =
        withContext(Dispatchers.IO) {
            require(timeoutMillis > 0 && outputLimit > 0)
            var process: Process? = null
            var stdout: InputStream? = null
            var stderr: InputStream? = null
            try {
                withTimeoutOrNull(timeoutMillis) {
                    val started = start().also { process = it }
                    started.outputStream.use { stream -> inputBytes?.let { stream.write(it) } }

                    val input = started.inputStream.also { stdout = it }
                    val errors = started.errorStream.also { stderr = it }
                    val filter = stdoutLinePattern?.let(::FirstMatchingLine)
                    coroutineScope {
                        val outJob = async(Dispatchers.IO) {
                            try {
                                readAll(input, outputLimit, filter)
                            } catch (error: IOException) {
                                ensureActive()
                                throw error
                            }
                        }
                        val errJob = async(Dispatchers.IO) {
                            try {
                                readAll(errors, outputLimit)
                            } catch (error: IOException) {
                                ensureActive()
                                throw error
                            }
                        }
                        var completed = false
                        try {
                            val exit = runInterruptible { started.waitFor() }
                            Result(exit, outJob.await(), errJob.await()).also { completed = true }
                        } finally {
                            // Una lectura bloqueada no se cancela sola: hay que cerrar el proceso.
                            if (!completed) {
                                runCatching { terminate(started) }
                                runCatching { input.close() }
                                runCatching { errors.close() }
                            }
                        }
                    }
                }
            } finally {
                process?.let { started ->
                    runCatching { terminate(started) }
                    runCatching { stdout?.close() }
                    runCatching { stderr?.close() }
                    runCatching { started.outputStream.close() }
                }
            }
        }

    private fun readAll(
        stream: InputStream,
        limit: Int,
        filter: FirstMatchingLine? = null,
    ): String {
        val output = ByteArrayOutputStream()
        val bytes = ByteArray(8192)
        while (true) {
            val count = stream.read(bytes)
            if (count < 0) break
            if (filter == null && output.size() + count > limit) throw CommandDiagnostic(R.string.ipc_diagnostic_10)
            if (filter == null) output.write(bytes, 0, count) else filter.acceptOutputChunk(bytes, count, output)
        }
        return output.toString("UTF-8").trim()
    }
}
