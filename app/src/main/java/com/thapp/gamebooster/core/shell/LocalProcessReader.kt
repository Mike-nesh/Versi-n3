package com.thapp.gamebooster.core.shell

import com.thapp.gamebooster.presentation.AppStrings
import com.thapp.gamebooster.R

import android.os.Build
import android.os.SystemClock
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocalProcessReader @Inject constructor(private val strings: AppStrings) {
    fun executeLocalCommand(command: LocalQuery, timeoutMillis: Long = 3000L): ShellOutput {
        if (timeoutMillis !in 1..30_000L) return ShellOutput(-1, "", strings.get(R.string
            .lowlevel_message_invalid_timeout_5), false)
        var process: Process? = null
        var drain: Thread? = null
        val buffer = StringBuilder()
        val overflow = java.util.concurrent.atomic.AtomicBoolean(false)
        val readFailed = java.util.concurrent.atomic.AtomicBoolean(false)
        return try {
            val child = ProcessBuilder(command.arguments).redirectErrorStream(true).start()
            process = child
            child.outputStream.close()
            drain = Thread({
                try {
                    child.inputStream.reader(StandardCharsets.UTF_8).use { reader ->
                        val chunk = CharArray(4096)
                        while (true) {
                            val count = reader.read(chunk)
                            if (count < 0) break
                            synchronized(buffer) {
                                val keep = count.coerceAtMost((MAX_OUTPUT_CHARS - buffer.length).coerceAtLeast(0))
                                buffer.appendRange(chunk, 0, keep)
                                if (keep < count) overflow.set(true)
                            }
                        }
                    }
                } catch (_: Exception) { readFailed.set(true) }
            }, "gb-local-command-output").apply { isDaemon = true; start() }
            val finished = waitForWithTimeout(child, timeoutMillis)
            if (!finished) terminate(child)
            drain.join(300L)
            val incomplete = drain.isAlive || overflow.get() || readFailed.get()
            ShellOutput(
                exitCode = if (finished && !incomplete) child.exitValue() else -1,
                stdout = synchronized(buffer) { buffer.toString() },
                stderr = when { !finished -> strings.get(R.string
                    .lowlevel_message_process_timed_out_after_1_s_ms_7, timeoutMillis)
                    incomplete -> strings.get(R.string
                        .lowlevel_message_output_is_incomplete_or_exceeds_the_limit_and_cannot_be_8)
                    else -> "" },
                timedOut = !finished,
            )
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            ShellOutput(-1, "", strings.get(R.string.lowlevel_message_local_read_interrupted_11), false)
        } catch (error: Exception) {
            ShellOutput(-1, "", error.message ?: strings.get(R.string
                .lowlevel_message_could_not_read_local_process_output_13), false)
        } finally {
            process?.let(::terminate)
            runCatching { process?.inputStream?.close() }
            runCatching { process?.errorStream?.close() }
        }
    }
    private fun waitForWithTimeout(process: Process, timeoutMillis: Long): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)
        }
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (hasExited(process)) return true
            Thread.sleep(minOf(25L, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)))
        }
        return hasExited(process)
    }

    private fun hasExited(process: Process): Boolean = try {
        process.exitValue()
        true
    } catch (_: IllegalThreadStateException) {
        false
    }

    private fun terminate(process: Process) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) process.destroyForcibly()
        else process.destroy()
    }

    private companion object { const val MAX_OUTPUT_CHARS = 262144 }
}
