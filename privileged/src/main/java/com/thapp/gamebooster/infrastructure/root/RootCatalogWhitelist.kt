package com.thapp.gamebooster.infrastructure.root

import com.thapp.gamebooster.privileged.command.SystemCommand

object RootCatalogWhitelist {
    fun canRead(command: SystemCommand): Boolean = when (command) {
        SystemCommand.Identity,
        SystemCommand.SelinuxStatus,
        SystemCommand.WmDensity,
        SystemCommand.WmSize,
        SystemCommand.HardwareInventory,
        SystemCommand.RootVersion,
        is SystemCommand.InspectCapability,
        is SystemCommand.ReadValue,
        is SystemCommand.ReadNode,
        is SystemCommand.ListNodes,
        is SystemCommand.GameConfigs,
        is SystemCommand.PackageDump,
        is SystemCommand.GraphicsInfo,
        is SystemCommand.ProcessId,
        SystemCommand.SurfaceLayers,
        is SystemCommand.SurfaceLatency,
        SystemCommand.CurrentUser,
        SystemCommand.BackgroundNetworkRules,
        SystemCommand.IdleWhitelist -> true
        is SystemCommand.AppOpControl -> command.kind in setOf(
            SystemCommand.AppOpControl.Kind.GET_RUN_ANY,
            SystemCommand.AppOpControl.Kind.GET_RUN_BG,
        )
        is SystemCommand.WifiControl -> command.action in setOf(
            SystemCommand.WifiControl.Action.GET_SCAN_THROTTLE,
            SystemCommand.WifiControl.Action.GET_POWER_SAVE,
        )
        is SystemCommand.ProcessAffinity -> command.maskHex == null
        is SystemCommand.ProcessPriority -> command.nice == null
        else -> false
    }

    fun canMutate(command: SystemCommand): Boolean = when (command) {
        is SystemCommand.ApplyValue,
        is SystemCommand.RestoreValue,
        is SystemCommand.StartNativeDaemon,
        is SystemCommand.NetpolicyRestrict,
        is SystemCommand.AppOpControl,
        is SystemCommand.WifiControl,
        is SystemCommand.MaintenanceAction,
        is SystemCommand.ProcessAffinity,
        is SystemCommand.ProcessPriority -> true
        else -> false
    }
}
