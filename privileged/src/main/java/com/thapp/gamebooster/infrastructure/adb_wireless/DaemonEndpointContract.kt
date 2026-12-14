package com.thapp.gamebooster.infrastructure.adb_wireless

import java.io.IOException

internal enum class DaemonOwner { ROOT, SHELL, UNKNOWN }
internal enum class DaemonSocketFailure { NOT_RUNNING, ACCESS_DENIED, UNVERIFIED }

internal object DaemonEndpointContract {
    private val statusPattern = Regex("""^ready uid=(0|2000) pid=[1-9][0-9]* uptime=[0-9]+$""")

    fun owner(status: String): DaemonOwner =
        when (statusPattern.matchEntire(status.trim())?.groupValues?.get(1)) {
            "0" -> DaemonOwner.ROOT
            "2000" -> DaemonOwner.SHELL
            else -> DaemonOwner.UNKNOWN
        }

    fun socketFailure(failure: Exception): DaemonSocketFailure {
        if (failure !is IOException) return DaemonSocketFailure.UNVERIFIED
        val message = failure.message.orEmpty()
        return when {
            message.contains("Permission denied", ignoreCase = true) ||
                message.contains("EACCES", ignoreCase = true) ->
                DaemonSocketFailure.ACCESS_DENIED
            message.contains("Connection refused", ignoreCase = true) ||
                message.contains("ECONNREFUSED", ignoreCase = true) ||
                message.contains("No such file or directory", ignoreCase = true) ||
                message.contains("ENOENT", ignoreCase = true) ->
                DaemonSocketFailure.NOT_RUNNING
            else -> DaemonSocketFailure.UNVERIFIED
        }
    }
}
