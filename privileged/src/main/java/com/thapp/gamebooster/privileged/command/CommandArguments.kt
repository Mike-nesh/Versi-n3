package com.thapp.gamebooster.privileged.command

import com.thapp.gamebooster.core.command.ExtendedCatalogSpec
import com.thapp.gamebooster.core.command.TuningSpec

object CommandArguments {
    fun of(command: SystemCommand): List<String> = when (command) {
        SystemCommand.HardwareInventory, SystemCommand.RootVersion -> error("Inspection requires validated runtime")
        is SystemCommand.InspectCapability -> command.query.arguments
        is SystemCommand.ReadValue -> read(command.key)
        is SystemCommand.ApplyValue -> write(command.value)
        is SystemCommand.RestoreValue -> write(command.value)
        is SystemCommand.GameConfigs -> listOf("cmd", "game", "list-configs", command.pkg.value)
        is SystemCommand.PackageDump -> listOf("dumpsys", "package", command.pkg.value)
        is SystemCommand.GraphicsInfo -> listOf("dumpsys", "gfxinfo", command.pkg.value)
        is SystemCommand.ProcessId -> listOf("pidof", command.pkg.value)
        is SystemCommand.SurfaceLatency -> listOf("dumpsys", "SurfaceFlinger", "--latency", command.layer)
        SystemCommand.SurfaceLayers -> listOf("dumpsys", "SurfaceFlinger", "--list")
        SystemCommand.CurrentUser -> listOf("am", "get-current-user")
        SystemCommand.Identity -> listOf("id")
        SystemCommand.SelinuxStatus -> listOf("getenforce")
        SystemCommand.WmSize -> listOf("wm", "size")
        SystemCommand.WmDensity -> listOf("wm", "density")
        SystemCommand.BackgroundNetworkRules -> listOf("cmd", "netpolicy", "list", "restrict-background-blacklist")
        SystemCommand.IdleWhitelist -> listOf("cmd", "deviceidle", "whitelist")
        is SystemCommand.NetpolicyRestrict -> listOf(
            "cmd", "netpolicy", if (command.restrict) "add" else "remove",
            "restrict-background-blacklist", command.uid.toString(),
        )
        is SystemCommand.AppOpControl -> when (command.kind) {
            SystemCommand.AppOpControl.Kind.GET_RUN_ANY -> listOf("appops", "get", command.pkg.value, "RUN_ANY_IN_BACKGROUND")
            SystemCommand.AppOpControl.Kind.SET_RUN_ANY_IGNORE -> listOf("appops", "set", command.pkg.value, "RUN_ANY_IN_BACKGROUND", "ignore")
            SystemCommand.AppOpControl.Kind.SET_RUN_ANY_ALLOW -> listOf("appops", "set", command.pkg.value, "RUN_ANY_IN_BACKGROUND", "allow")
            SystemCommand.AppOpControl.Kind.SET_RUN_ANY_DEFAULT -> listOf("appops", "set", command.pkg.value, "RUN_ANY_IN_BACKGROUND", "default")
            SystemCommand.AppOpControl.Kind.GET_RUN_BG -> listOf("appops", "get", command.pkg.value, "RUN_IN_BACKGROUND")
            SystemCommand.AppOpControl.Kind.SET_RUN_BG_IGNORE -> listOf("appops", "set", command.pkg.value, "RUN_IN_BACKGROUND", "ignore")
            SystemCommand.AppOpControl.Kind.SET_RUN_BG_ALLOW -> listOf("appops", "set", command.pkg.value, "RUN_IN_BACKGROUND", "allow")
            SystemCommand.AppOpControl.Kind.SET_INACTIVE_TRUE -> listOf("am", "set-inactive", command.pkg.value, "true")
            SystemCommand.AppOpControl.Kind.SET_INACTIVE_FALSE -> listOf("am", "set-inactive", command.pkg.value, "false")
        }
        is SystemCommand.WifiControl,
        is SystemCommand.MaintenanceAction,
        is SystemCommand.ProcessAffinity,
        is SystemCommand.ProcessPriority,
        is SystemCommand.ReadNode,
        is SystemCommand.ListNodes ->
            error("Command requires dedicated privileged runtime handler")
        is SystemCommand.StartNativeDaemon ->
            error("Native daemon deployment requires privileged runtime")
    }

    private fun read(key: SettingKey): List<String> = when {
        key is SettingKey.Node -> error("Node must be canonicalized")
        key.raw == "radio:bluetooth" -> listOf("dumpsys", "bluetooth_manager")
        else -> TuningSpec.buildReadCommand(key.raw).split(' ').also { require(it.none { word -> word.contains('|') }) }
    }

    private fun write(value: SettingValue): List<String> {
        val key = value.key.raw
        require(!key.startsWith('/')) { "Node must be canonicalized" }
        val raw = value.raw
        val namespace = TuningSpec.settingsNamespace(key)
        return when {
            key == ExtendedCatalogSpec.KEY_DEVCFG_MAX_CACHED -> if (raw == "null") {
                listOf("device_config", "delete", "activity_manager", "max_cached_processes")
            } else {
                listOf("device_config", "put", "activity_manager", "max_cached_processes", raw)
            }
            key.startsWith("game:") -> listOf("cmd", "game", "mode", raw, key.substringAfter(':'))
            key.startsWith("overlay:") -> if (raw == "null") listOf("device_config", "delete", "game_overlay", key.substringAfter(':'))
                else listOf("device_config", "put", "game_overlay", key.substringAfter(':'), raw)
            key.startsWith("standby:") -> key.split(':').let { listOf("am", "set-standby-bucket", "--user", it[1], it[2], raw) }
            key.startsWith("idle:") -> listOf("cmd", "deviceidle", "whitelist", (if (raw == "1") "+" else "-") + key.substringAfter(':'))
            key == "wm:density" -> listOf("wm", "density", raw)
            key == "radio:nfc" -> listOf("cmd", "nfc", if (raw == "1") "enable-nfc" else "disable-nfc")
            key == "radio:bluetooth" -> listOf("cmd", "bluetooth_manager", if (raw == "1") "enable" else "disable")
            raw == "null" -> listOf("settings", "delete", namespace, key)
            else -> listOf("settings", "put", namespace, key, raw)
        }
    }
}
