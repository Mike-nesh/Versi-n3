package com.thapp.gamebooster.privileged.ipc

import android.system.Os
import android.system.OsConstants
import com.thapp.gamebooster.core.command.PackageNames
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.privileged.root.BoundedProcess
import java.io.File

internal object CommandProcessControl {
    private const val STAT_NICE_INDEX = 16
    private const val STAT_STARTTIME_INDEX = 19
    private const val MAX_STAT_NICE = 19
    private const val MIN_STAT_NICE = -20
    private val SHADER_NAME_HINT = Regex("(?i).*(shader|vulkan|vk|opengl|pipeline|skia|RenderEngine).*")

    suspend fun handleAffinity(command: SystemCommand.ProcessAffinity, timeout: Long): BoundedProcess.Result? {
        if (!verifyStartTime(command.pid, command.startTick)) {
            return BoundedProcess.Result(1, "", "Process identity changed or exited")
        }
        val hex = command.maskHex ?: return BoundedProcess.runBoundedProcess(
            listOf("/system/bin/taskset", "-p", command.pid.toString()),
            timeout,
        )
        var apply = BoundedProcess.runBoundedProcess(
            listOf("/system/bin/taskset", "-ap", hex, command.pid.toString()),
            timeout,
        )
        if (apply == null || apply.exitCode != 0) {
            apply = BoundedProcess.runBoundedProcess(
                listOf("/system/bin/taskset", "-p", hex, command.pid.toString()),
                timeout,
            )
        }
        if (apply == null || apply.exitCode != 0 || !verifyStartTime(command.pid, command.startTick)) return apply
        return BoundedProcess.runBoundedProcess(listOf("/system/bin/taskset", "-p", command.pid.toString()), timeout)
    }

    suspend fun handlePriority(command: SystemCommand.ProcessPriority, timeout: Long): BoundedProcess.Result? {
        if (!verifyStartTime(command.pid, command.startTick)) {
            return BoundedProcess.Result(1, "", "Process identity changed or exited")
        }
        val targetNice = command.nice
        if (targetNice == null) {
            val currentNice = readStatNice(command.pid)
                ?: return BoundedProcess.Result(1, "", "Unreadable process nice")
            val ioRes = BoundedProcess.runBoundedProcess(listOf("/system/bin/ionice", command.pid.toString()), timeout)
            val ioText = ioRes?.stdout?.trim()?.ifBlank { "unknown" } ?: "unknown"
            return BoundedProcess.Result(0, "nice=$currentNice;ionice=$ioText", "")
        }
        require(targetNice in MIN_STAT_NICE..MAX_STAT_NICE)
        val reniceRes = BoundedProcess.runBoundedProcess(
            listOf("/system/bin/renice", "-n", targetNice.toString(), "-p", command.pid.toString()),
            timeout,
        )
        if (reniceRes == null || reniceRes.exitCode != 0 || !verifyStartTime(command.pid, command.startTick)) {
            return reniceRes
        }
        val ioPrio = if (targetNice < 0) "0" else "4"
        val ioApply = BoundedProcess.runBoundedProcess(
            listOf("/system/bin/ionice", command.pid.toString(), "be", ioPrio),
            timeout,
        )
        val observedNice = readStatNice(command.pid)
        val ioAfter = BoundedProcess.runBoundedProcess(listOf("/system/bin/ionice", command.pid.toString()), timeout)
            ?.stdout?.trim()?.ifBlank { "be:$ioPrio(${ioApply?.exitCode ?: -1})" }
            ?: "be:$ioPrio(${ioApply?.exitCode ?: -1})"
        return BoundedProcess.Result(0, "nice=${observedNice ?: "?"};ionice=$ioAfter", "")
    }

    suspend fun handleWifiControl(command: SystemCommand.WifiControl, timeout: Long): BoundedProcess.Result? {
        val args = when (command.action) {
            SystemCommand.WifiControl.Action.GET_SCAN_THROTTLE ->
                listOf("/system/bin/cmd", "wifi", "get-scan-throttle")
            SystemCommand.WifiControl.Action.SET_SCAN_THROTTLE_ON ->
                listOf("/system/bin/cmd", "wifi", "set-scan-throttle", "enabled")
            SystemCommand.WifiControl.Action.SET_SCAN_THROTTLE_OFF ->
                listOf("/system/bin/cmd", "wifi", "set-scan-throttle", "disabled")
            SystemCommand.WifiControl.Action.GET_POWER_SAVE -> {
                val iw = findIwBinary() ?: return BoundedProcess.Result(1, "", "iw binary unavailable")
                listOf(iw, "dev", "wlan0", "get", "power_save")
            }
            SystemCommand.WifiControl.Action.SET_POWER_SAVE_OFF -> {
                val iw = findIwBinary() ?: return BoundedProcess.Result(1, "", "iw binary unavailable")
                listOf(iw, "dev", "wlan0", "set", "power_save", "off")
            }
            SystemCommand.WifiControl.Action.SET_POWER_SAVE_ON -> {
                val iw = findIwBinary() ?: return BoundedProcess.Result(1, "", "iw binary unavailable")
                listOf(iw, "dev", "wlan0", "set", "power_save", "on")
            }
        }
        return BoundedProcess.runBoundedProcess(args, timeout)
    }

    suspend fun handleMaintenance(command: SystemCommand.MaintenanceAction, timeout: Long): BoundedProcess.Result? =
        when (command.kind) {
            SystemCommand.MaintenanceAction.Kind.TRIM_CACHED_MEM ->
                BoundedProcess.runBoundedProcess(listOf("/system/bin/am", "kill-all"), timeout)
            SystemCommand.MaintenanceAction.Kind.COMPILE_SPEED_PROFILE -> {
                val pkg = requireNotNull(command.pkg).value
                BoundedProcess.runBoundedProcess(
                    listOf("/system/bin/cmd", "package", "compile", "-m", "speed-profile", "-f", pkg),
                    timeout,
                )
            }
            SystemCommand.MaintenanceAction.Kind.FSTRIM ->
                BoundedProcess.runBoundedProcess(listOf("/system/bin/sm", "fstrim"), timeout)
            SystemCommand.MaintenanceAction.Kind.CLEAR_DNS_ROUTES -> {
                val flush = BoundedProcess.runBoundedProcess(
                    listOf("/system/bin/ndc", "resolver", "flushdefaultif"), timeout
                )
                if (flush != null && flush.exitCode == 0) flush
                else BoundedProcess.runBoundedProcess(
                    listOf("/system/bin/ndc", "resolver", "clearnetdns", "wlan0"), timeout
                )
            }
            SystemCommand.MaintenanceAction.Kind.CLEAR_SHADER_CACHE ->
                clearPackageShaderCaches(requireNotNull(command.pkg).value)
        }

    private fun clearPackageShaderCaches(pkg: String): BoundedProcess.Result {
        require(PackageNames.valid(pkg))
        val bases = listOf(
            File("/data/user/0/$pkg/code_cache"),
            File("/data/user_de/0/$pkg/code_cache"),
            File("/data/data/$pkg/code_cache"),
        )
        var scanned = 0
        var deleted = 0
        bases.forEach { base ->
            if (!base.isDirectory || isSymlink(base)) return@forEach
            val baseCanonical = runCatching { base.canonicalPath }.getOrNull() ?: return@forEach
            val files = base.listFiles().orEmpty()
            files.forEach { entry ->
                scanned++
                if (isSymlink(entry)) return@forEach
                val canonical = runCatching { entry.canonicalPath }.getOrNull() ?: return@forEach
                if (!canonical.startsWith("$baseCanonical/")) return@forEach
                if (entry.isFile && SHADER_NAME_HINT.matches(entry.name) && entry.delete()) {
                    deleted++
                }
            }
        }
        return BoundedProcess.Result(0, "scanned=$scanned;deleted=$deleted", "")
    }

    private fun findIwBinary(): String? =
        listOf("/system/bin/iw", "/vendor/bin/iw", "/system/xbin/iw")
            .firstOrNull { File(it).canExecute() }

    private fun verifyStartTime(pid: Int, expectedStartTick: String): Boolean {
        val statFile = File("/proc/$pid/stat")
        val content = runCatching { statFile.readText() }.getOrNull() ?: return false
        val observed = content.substringAfterLast(") ", "").split(' ').getOrNull(STAT_STARTTIME_INDEX)
        return observed == expectedStartTick
    }

    private fun readStatNice(pid: Int): Int? {
        val content = runCatching { File("/proc/$pid/stat").readText() }.getOrNull() ?: return null
        return content.substringAfterLast(") ", "").split(' ').getOrNull(STAT_NICE_INDEX)?.toIntOrNull()
    }

    private fun isSymlink(file: File): Boolean = runCatching {
        (Os.lstat(file.path).st_mode and OsConstants.S_IFMT) == OsConstants.S_IFLNK
    }.getOrDefault(true)
}
