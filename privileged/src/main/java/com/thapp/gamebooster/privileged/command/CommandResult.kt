package com.thapp.gamebooster.privileged.command

import android.content.Context
import com.thapp.gamebooster.privileged.R
data class CommandResult(
    val commandId: SystemCommand,
    val renderedCommand: String,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val durationMillis: Long,
    val executedWith: ExecutionChannel,
    val failureReason: String?,
) {
    val isSuccess: Boolean
        get() = exitCode == 0 && !timedOut && failureReason == null

    fun shortSummary(context: Context): String = when {
            timedOut -> context.getString(R.string.command_result_0, durationMillis.toString())
            failureReason != null -> failureReason
            exitCode != 0 -> context.getString(R.string.command_result_1, exitCode.toString(), stderr.trim().take(120))
            else -> context.getString(R.string.command_result_2)
        }
}

enum class ExecutionChannel {
    NONE,
    SHELL_LEGACY,
    SHELL_TLS,
    ROOT,
}
