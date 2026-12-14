package com.thapp.gamebooster.privileged.root

import android.os.SystemClock
import com.thapp.gamebooster.privileged.command.CommandResult
import com.thapp.gamebooster.privileged.command.ExecutionChannel
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.topjohnwu.superuser.Shell
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runInterruptible

@Singleton
class RootLibsuShell @Inject constructor() {
    fun supports(command: SystemCommand): Boolean =
        command == SystemCommand.Identity ||
            command == SystemCommand.SelinuxStatus ||
            command == SystemCommand.RootVersion

    suspend fun execute(command: SystemCommand, timeoutMillis: Long): CommandResult {
        require(timeoutMillis in 1..30_000)
        val argv = when (command) {
            SystemCommand.Identity -> listOf("id", "-u")
            SystemCommand.SelinuxStatus -> listOf("getenforce")
            SystemCommand.RootVersion -> {
                val path = RootIdentity.findSu() ?: "su"
                listOf(path, "-v")
            }
            else -> return failure(command, "This operation is not permitted through the libsu Shell adapter.")
        }
        val started = SystemClock.elapsedRealtime()
        if (RootIdentity.findSu() == "/debug_ramdisk/su") {
            return executePinnedSu(command, argv, timeoutMillis, started)
        }
        val future = try {
            Shell.cmd(argv.joinToString(" ") { quote(it) }).enqueue()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return failure(command, error.message.orEmpty().ifBlank { error.javaClass.simpleName }.take(MAX_FAILURE_CHARS),
                SystemClock.elapsedRealtime() - started)
        }
        return awaitShellFuture(command, future, timeoutMillis, started)
    }

    private suspend fun awaitShellFuture(
        command: SystemCommand,
        future: java.util.concurrent.Future<Shell.Result>,
        timeoutMillis: Long,
        started: Long,
    ): CommandResult = try {
            val result = runInterruptible(Dispatchers.IO) {
                future.get(timeoutMillis, TimeUnit.MILLISECONDS)
            }
            val stdout = result.getOut().joinToString("\n").take(MAX_OUTPUT_CHARS)
            val stderr = result.getErr().joinToString("\n").take(MAX_OUTPUT_CHARS)
            CommandResult(
                command,
                command.description,
                result.getCode(),
                stdout,
                stderr,
                timedOut = false,
                durationMillis = SystemClock.elapsedRealtime() - started,
                executedWith = ExecutionChannel.ROOT,
                failureReason = if (result.isSuccess()) null else
                    stderr.ifBlank { "Root shell command failed." }.take(MAX_FAILURE_CHARS),
            )
        } catch (cancelled: CancellationException) {
            future.cancel(true)
            throw cancelled
        } catch (_: TimeoutException) {
            future.cancel(true)
            CommandResult(
                command, command.description, -1, "", "Root shell command timed out.",
                true, SystemClock.elapsedRealtime() - started, ExecutionChannel.ROOT,
                "Root shell command timed out.",
            )
        } catch (error: Exception) {
            future.cancel(true)
            failure(command, error.message.orEmpty().ifBlank {
                error.javaClass.simpleName
            }.take(MAX_FAILURE_CHARS), SystemClock.elapsedRealtime() - started)
        }

    private suspend fun executePinnedSu(
        command: SystemCommand,
        argv: List<String>,
        timeoutMillis: Long,
        started: Long,
    ): CommandResult = withContext(Dispatchers.IO) {
        val line = argv.joinToString(" ") { quote(it) }

        val rootShell = try {
            val cached = Shell.getCachedShell()
            cached?.takeIf { it.isRoot } ?: run {

                if (cached == null) {
                    try {
                        Shell.setDefaultBuilder(
                            Shell.Builder.create().setCommands("/debug_ramdisk/su")
                        )
                    } catch (error: IllegalStateException) {

                        if (!error.message.orEmpty().contains("already created", true)) {
                            throw error
                        }
                    }
                }
                Shell.Builder.create().build("/debug_ramdisk/su")
            }
        } catch (error: Exception) {
            return@withContext failure(command,
                error.message.orEmpty().ifBlank { "Magisk shell initialization failed." },
                SystemClock.elapsedRealtime() - started)
        }
        if (!rootShell.isRoot) {
            return@withContext failure(command,
                "The selected Magisk provider did not supply a root shell.",
                SystemClock.elapsedRealtime() - started)
        }
        val future = try {
            rootShell.newJob().add(line).enqueue()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return@withContext failure(
                command,
                error.message.orEmpty().ifBlank { error.javaClass.simpleName }.take(MAX_FAILURE_CHARS),
                SystemClock.elapsedRealtime() - started,
            )
        }
        awaitShellFuture(command, future, timeoutMillis, started)
    }

    suspend fun release(timeoutMillis: Long = RELEASE_TIMEOUT_MILLIS) = withContext(Dispatchers.IO) {
        require(timeoutMillis in 1..30_000)
        val active = Shell.getCachedShell() ?: return@withContext
        val closed = runInterruptible {
            active.waitAndClose(timeoutMillis, TimeUnit.MILLISECONDS)
        }
        check(closed) { "Root shell did not close before the release deadline." }
    }

    private fun failure(
        command: SystemCommand,
        reason: String,
        durationMillis: Long = 0L,
    ) = CommandResult(
        command, command.description, -1, "", reason, false, durationMillis,
        ExecutionChannel.ROOT, reason,
    )

    private fun quote(argument: String): String =
        "'" + argument.replace("'", "'\"'\"'") + "'"

    private companion object {
        const val MAX_OUTPUT_CHARS = 8_192
        const val MAX_FAILURE_CHARS = 512
        const val RELEASE_TIMEOUT_MILLIS = 5_000L
    }
}
