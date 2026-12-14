package com.thapp.gamebooster.core.shell

data class ShellOutput(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
) {
    val isSuccess: Boolean
        get() = exitCode == 0 && !timedOut
}
