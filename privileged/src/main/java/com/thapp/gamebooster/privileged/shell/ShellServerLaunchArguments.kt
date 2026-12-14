package com.thapp.gamebooster.privileged.shell

import com.thapp.gamebooster.core.shell.AdbShellHandoffProtocol

internal data class ShellServerLaunchArguments(
    val appUid: Int,
    val generation: Long,
    val token: String,
) {
    companion object {
        fun parse(args: Array<String>): ShellServerLaunchArguments? {
            if (args.size != 3) return null

            val appUid = args[0].toIntOrNull()?.takeIf {
                it in AdbShellHandoffProtocol.MIN_APP_UID..AdbShellHandoffProtocol.MAX_APP_UID
            }
                ?: return null
            val generation = args[1].toLongOrNull()?.takeIf { it > 0L }
                ?: return null
            val token = args[2].takeIf(AdbShellHandoffProtocol::acceptsToken)
                ?: return null

            return ShellServerLaunchArguments(appUid, generation, token)
        }
    }
}
