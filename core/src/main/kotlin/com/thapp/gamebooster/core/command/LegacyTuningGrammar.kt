package com.thapp.gamebooster.core.command

internal object LegacyTuningGrammar {
    private val pkg = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    fun allowsWrite(command: String, root: Boolean): Boolean = with(TuningSpec) {
        if (SessionDeviceSpec.allowsWrite(command, root)) return true
        val candidates = mutableListOf<Pair<String, String>>()
        Regex("settings (put|delete) (system|secure|global) ([a-z_]+)(?: '([^']*)')?").matchEntire(command)?.let {
            val namespace = it.groupValues[2]
            val key = it.groupValues[3]
            if (settingsNamespace(key) != namespace) return false
            candidates += key to if (it.groupValues[1] == "delete") "null" else it.groupValues[4]
        }
        Regex("cmd game mode ([1-4]) ([A-Za-z0-9_.]+)").matchEntire(command)?.let {
            candidates += "game:${it.groupValues[2]}" to it.groupValues[1]
        }
        Regex("device_config (put|delete) game_overlay ([A-Za-z0-9_.]+)(?: '([^']*)')?").matchEntire(command)?.let {
            candidates += "overlay:${it.groupValues[2]}" to if (it.groupValues[1] == "delete") "null" else it.groupValues[3]
        }
        Regex("printf '%s' '([^']*)' > ((?:/sys/|/proc/sys/)[A-Za-z0-9_/.:+,-]+)").matchEntire(command)?.let {
            candidates += it.groupValues[2] to it.groupValues[1]
        }
        return candidates.any { (key, value) ->
            isRoot(key) == root && validValue(key, value) && buildWriteCommand(key, value) == command
        }
    }

    fun allowsRead(command: String, root: Boolean): Boolean = with(TuningSpec) {
        if (SessionDeviceSpec.allowsRead(command, root)) return true
        if (root) {
            if (command in setOf(
                    "ls -d /sys/devices/system/cpu/cpufreq/policy*",
                    "ls -d /sys/class/devfreq/*",
                    "ls -d /sys/class/kgsl/kgsl-3d0/devfreq",
                )
            ) return true
            if (Regex("pidof [A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+").matches(command)) return true
            if (!command.startsWith("cat ")) return false
            val path = command.removePrefix("cat ")
            if (path.contains("..")) return false
            if (path in setOf("/proc/sys/net/ipv4/tcp_available_congestion_control", "/proc/swaps")) return true
            val base = path.substringBeforeLast('/')
            val name = path.substringAfterLast('/')
            return validKey(path) ||
                    validKey("$base/scaling_max_freq") && name in setOf("scaling_min_freq", "scaling_available_frequencies", "scaling_available_governors") ||
                    validKey("$base/max_freq") && name in setOf("min_freq", "available_frequencies", "available_governors")
        }
        if (Regex("cmd game list-configs [A-Za-z0-9_.]+").matches(command)) return pkg.matches(command.substringAfterLast(' '))
        val key = when {
            command.startsWith("cmd game list-modes ") -> "game:${command.substringAfterLast(' ')}"
            command.startsWith("device_config get game_overlay ") -> "overlay:${command.substringAfterLast(' ')}"
            command.startsWith("settings get ") -> command.substringAfterLast(' ')
            else -> return false
        }
        return validKey(key) && !isRoot(key) && buildReadCommand(key) == command
    }
}
