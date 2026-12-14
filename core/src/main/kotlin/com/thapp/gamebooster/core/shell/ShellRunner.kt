package com.thapp.gamebooster.core.shell

fun interface ShellRunner {
    suspend fun run(command: String, timeoutMillis: Long): ShellOutput
}
