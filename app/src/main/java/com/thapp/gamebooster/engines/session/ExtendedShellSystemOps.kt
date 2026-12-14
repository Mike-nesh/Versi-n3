package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.infrastructure.adb_wireless.trimThroughBridge
import android.os.Build
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.command.ExtendedCatalogSpec
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.privileged.command.NodePath
import com.thapp.gamebooster.privileged.command.PackageName
import com.thapp.gamebooster.privileged.command.SettingKey
import com.thapp.gamebooster.privileged.command.SystemCommand

private const val KB_PER_MB = 1024L
private const val MIN_BG_PROCS = 4
private const val MAX_BG_PROCS = 64

internal suspend fun ExtendedShellOps.hibernateSelectedPkg(
    value: String?,
    gamePkg: String,
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
): OperationReport = withAddRemoveTarget(value, gamePkg, mode, "appops") { add, targetPkg ->
    if (resolveAppUid(targetPkg) == null) {
        unsupported(mode, "appops", context.getString(R.string.session_op_user_app_not_installed))
    } else {
        applyHibernateAppOp(targetPkg, hibernate = add, mode, runner)
    }
}

private suspend fun ExtendedShellOps.applyHibernateAppOp(
    targetPkg: String,
    hibernate: Boolean,
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
): OperationReport {
    val pkgName = PackageName.of(targetPkg)
    val useRunAny = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    val getKind = appOpGetKind(useRunAny)
    val beforeOut = runner.run(SystemCommand.AppOpControl(getKind, pkgName), mode)
    if (!beforeOut.isSuccess) return failed(mode, "appops", beforeOut.shortSummary(context))
    val prevMode = parseAppOpMode(beforeOut.stdout)
    val jKey = "appop:$targetPkg"
    val rec = ExtendedRecoveryRecord(jKey, ExtendedRecoveryJournal.KIND_APPOP, prevMode, useRunAny.toString())
    val recorded = !hibernate || journal.recordRecoveryEntry(rec)
    return if (!recorded) {
        failed(mode, "appops", "Snapshot failed")
    } else {
        executeHibernateOp(pkgName, targetPkg, prevMode, hibernate, useRunAny, getKind, jKey, mode, runner)
    }
}

@Suppress("LongParameterList")
private suspend fun ExtendedShellOps.executeHibernateOp(
    pkgName: PackageName,
    targetPkg: String,
    prevMode: String,
    hibernate: Boolean,
    useRunAny: Boolean,
    getKind: SystemCommand.AppOpControl.Kind,
    jKey: String,
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
): OperationReport {
    val setRes = runner.run(SystemCommand.AppOpControl(appOpSetKind(hibernate, useRunAny), pkgName), mode)
    val inactiveKind = if (hibernate) {
        SystemCommand.AppOpControl.Kind.SET_INACTIVE_TRUE
    } else {
        SystemCommand.AppOpControl.Kind.SET_INACTIVE_FALSE
    }
    runner.run(SystemCommand.AppOpControl(inactiveKind, pkgName), mode)
    if (!setRes.isSuccess) return failed(mode, "appops", setRes.shortSummary(context))
    val afterOut = runner.run(SystemCommand.AppOpControl(getKind, pkgName), mode)
    val afterMode = parseAppOpMode(afterOut.stdout)
    val verified = afterOut.isSuccess && (if (hibernate) afterMode == "ignore" else afterMode != "ignore")
    if (!hibernate && verified) journal.remove(jKey)
    return verifiedReport(
        mode,
        "appops + am set-inactive",
        "$targetPkg=$prevMode",
        "$targetPkg=$afterMode",
        verified = verified,
        restored = !hibernate,
    )
}

internal suspend fun ExtendedShellOps.trimCachedMemory(
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
): OperationReport {
    val beforeKb = readMemAvailableKb(mode, runner)
    val cmd = SystemCommand.MaintenanceAction(SystemCommand.MaintenanceAction.Kind.TRIM_CACHED_MEM)
    val bridged = mode.usesShellBridge() && !adbTunnel.isTargetingBlocked(cmd) &&
        adbTunnel.trimThroughBridge(TRIM_PRESSURE_LEVEL)
    if (!bridged) {
        val trim = runner.run(cmd, mode)
        if (!trim.isSuccess) return failed(mode, "am kill-all", trim.shortSummary(context))
    }
    val afterKb = readMemAvailableKb(mode, runner)
    return verifiedReport(
        mode,
        "am kill-all + /proc/meminfo",
        "MemAvailable=${beforeKb?.div(KB_PER_MB) ?: "?"} MB",
        "MemAvailable=${afterKb?.div(KB_PER_MB) ?: "?"} MB",
        verified = true,
        restored = false,
        oneShot = true,
    )
}

internal suspend fun ExtendedShellOps.limitBackgroundProcesses(
    value: String?,
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
    tx: TransactionApplier,
): OperationReport {
    val target = value?.toIntOrNull()?.takeIf { it in MIN_BG_PROCS..MAX_BG_PROCS }?.toString()
        ?: MIN_BG_PROCS.toString()
    val devOutcome = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val devKey = SettingKey.of(ExtendedCatalogSpec.KEY_DEVCFG_MAX_CACHED)
        val readCfg = runner.run(SystemCommand.ReadValue(devKey), mode)
        if (readCfg.isSuccess) tx.applyChanges(listOf(ExtendedCatalogSpec.KEY_DEVCFG_MAX_CACHED to target)) else null
    } else {
        null
    }
    if (devOutcome?.verified == true) {
        return fromOutcome(mode, "device_config activity_manager max_cached_processes", devOutcome)
    }
    val readConsts = runner.run(SystemCommand.ReadValue(SettingKey.of(ExtendedCatalogSpec.KEY_AM_CONSTANTS)), mode)
    return if (!readConsts.isSuccess) {
        unsupported(mode, "activity_manager_constants", readConsts.shortSummary(context))
    } else {
        val merged = mergeKvConstant(readConsts.stdout.trim(), "max_cached_processes", target)
        fromOutcome(
            mode,
            "settings global activity_manager_constants",
            tx.applyChanges(listOf(ExtendedCatalogSpec.KEY_AM_CONSTANTS to merged)),
        )
    }
}

internal suspend fun ExtendedShellOps.compileSpeedProfile(
    pkg: String,
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
): OperationReport {
    val res = runner.run(
        SystemCommand.MaintenanceAction(
            SystemCommand.MaintenanceAction.Kind.COMPILE_SPEED_PROFILE,
            PackageName.of(pkg),
        ),
        mode,
    )
    val ok = res.isSuccess && !res.stdout.contains("Failure", ignoreCase = true)
    return verifiedReport(
        mode,
        "cmd package compile -m speed-profile",
        "package=$pkg",
        res.stdout.trim().ifBlank { res.shortSummary(context) },
        verified = ok,
        restored = false,
        oneShot = true,
    )
}

private suspend fun readMemAvailableKb(mode: AuthorizationMode, runner: PrivilegedRunner): Long? {
    val res = runner.run(SystemCommand.ReadNode(NodePath.of("/proc/meminfo")), mode)
    val line = if (res.isSuccess) {
        res.stdout.lineSequence().firstOrNull { it.startsWith("MemAvailable:") }
    } else {
        null
    }
    return line?.let { Regex("\\d+").find(it)?.value?.toLongOrNull() }
}

private fun mergeKvConstant(existing: String, key: String, value: String): String {
    val clean = existing.takeIf { it.isNotBlank() && it != "null" } ?: return "$key=$value"
    val map = linkedMapOf<String, String>()
    clean.split(',').forEach { pair ->
        val kv = pair.split('=', limit = 2)
        if (kv.size == 2 && kv[0].isNotBlank()) map[kv[0].trim()] = kv[1].trim()
    }
    map[key] = value
    return map.entries.joinToString(",") { "${it.key}=${it.value}" }
}

private const val TRIM_PRESSURE_LEVEL = 40
