package com.thapp.gamebooster.privileged.command

import com.thapp.gamebooster.core.command.TuningSpec
import com.thapp.gamebooster.core.command.SurfaceFrameParser

object CommandParser {
    fun parse(text: String): SystemCommand? = runCatching {
        require(text.length in 1..4096 && text == text.trim())
        require(!text.contains("..") && !CommandValidator.rejectInjection(text) && text.none { it in ";|&`$\\\n\r\u0000" })
        when (text) {
            "id" -> SystemCommand.Identity
            "getenforce" -> SystemCommand.SelinuxStatus
            "wm size" -> SystemCommand.WmSize
            "wm density" -> SystemCommand.WmDensity
            "am get-current-user" -> SystemCommand.CurrentUser
            "cmd deviceidle whitelist" -> SystemCommand.IdleWhitelist
            "cmd netpolicy list restrict-background-blacklist" -> SystemCommand.BackgroundNetworkRules
            "dumpsys SurfaceFlinger --list" -> SystemCommand.SurfaceLayers
            "ls -d /sys/devices/system/cpu/cpufreq/policy*" -> SystemCommand.ListNodes(SystemCommand.Directory.CPU)
            "ls -d /sys/class/devfreq/*" -> SystemCommand.ListNodes(SystemCommand.Directory.GPU)
            "ls -1 /sys/class/thermal/" -> SystemCommand.ListNodes(SystemCommand.Directory.THERMAL)
            "cmd nfc status" -> SystemCommand.ReadValue(SettingKey.of("radio:nfc"))
            "dumpsys bluetooth_manager" -> SystemCommand.ReadValue(SettingKey.of("radio:bluetooth"))
            else -> parseParameterized(text)
        }
    }.getOrNull()

    private fun parseParameterized(text: String): SystemCommand? {
        if (text.startsWith("cat ")) return SystemCommand.ReadNode(NodePath.of(text.removePrefix("cat ")))
        if (text.startsWith("dumpsys SurfaceFlinger --latency '") && text.endsWith("'")) {
            val layer = text.removePrefix("dumpsys SurfaceFlinger --latency '").dropLast(1)
            require(SurfaceFrameParser.validLayer(layer))
            return SystemCommand.SurfaceLatency(layer)
        }
        val words = text.split(' ')
        val pkg = words.last()
        when {
            text.startsWith("pidof ") && words.size == 2 -> return SystemCommand.ProcessId(PackageName.of(pkg))
            text.startsWith("dumpsys package ") && words.size == 3 -> return SystemCommand.PackageDump(PackageName.of(pkg))
            text.startsWith("dumpsys gfxinfo ") && words.size == 3 -> return SystemCommand.GraphicsInfo(PackageName.of(pkg))
            text.startsWith("cmd game list-configs ") && words.size == 4 -> return SystemCommand.GameConfigs(PackageName.of(pkg))
        }
        val key = when {
            text.startsWith("settings get ") && words.size == 4 -> words.last()
            text.startsWith("cmd game list-modes ") && words.size == 4 -> "game:$pkg"
            text.startsWith("device_config get game_overlay ") && words.size == 4 -> "overlay:$pkg"
            text.startsWith("am get-standby-bucket --user ") && words.size == 5 -> "standby:${words[3]}:$pkg"
            else -> null
        }
        if (key != null && TuningSpec.validKey(key) && TuningSpec.buildReadCommand(key) == text)
            return SystemCommand.ReadValue(SettingKey.of(key))

        Regex("settings (put|delete) global (private_dns_mode|private_dns_specifier)(?: ([A-Za-z0-9.-]+))?")
            .matchEntire(text)?.let {
                val value = if (it.groupValues[1] == "delete") "null" else it.groupValues[3]
                require(it.groupValues[1] != "delete" || it.groupValues[3].isEmpty())
                return SystemCommand.ApplyValue(SettingValue.of(SettingKey.of(it.groupValues[2]), value))
            }
        return null
    }
}
