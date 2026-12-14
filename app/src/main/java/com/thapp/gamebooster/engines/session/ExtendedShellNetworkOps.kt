package com.thapp.gamebooster.engines.session

import android.os.Build
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.command.ExtendedCatalogSpec
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.privileged.command.PackageName
import com.thapp.gamebooster.privileged.command.SettingKey
import com.thapp.gamebooster.privileged.command.SystemCommand

private const val PLAY_STORE_PKG = "com.android.vending"

internal suspend fun ExtendedShellOps.restrictNetpolicyPkg(
    value: String?,
    gamePkg: String,
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
): OperationReport = withAddRemoveTarget(value, gamePkg, mode, "cmd netpolicy") { add, targetPkg ->
    val uid = resolveAppUid(targetPkg)
    if (uid == null) {
        unsupported(mode, "cmd netpolicy", context.getString(R.string.session_op_app_uid_unavailable))
    } else {
        applyNetpolicyRestriction(targetPkg, uid, restrict = add, mode, runner)
    }
}

private suspend fun ExtendedShellOps.applyNetpolicyRestriction(
    targetPkg: String,
    uid: Int,
    restrict: Boolean,
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
): OperationReport {
    val beforeOut = runner.run(SystemCommand.BackgroundNetworkRules, mode)
    val wasRestricted = beforeOut.isSuccess && uid.toString() in beforeOut.stdout.split(Regex("\\s+"))
    val journalKey = "net:$uid"
    val entry = ExtendedRecoveryRecord(
        key = journalKey,
        kind = ExtendedRecoveryJournal.KIND_NETPOLICY,
        previousValue = wasRestricted.toString(),
        extra = targetPkg,
    )
    val snapshotBlocked = !beforeOut.isSuccess || (restrict && !journal.recordRecoveryEntry(entry))
    val res = if (!snapshotBlocked) runner.run(SystemCommand.NetpolicyRestrict(uid, restrict), mode) else null
    val report = when {
        !beforeOut.isSuccess -> failed(mode, "cmd netpolicy", beforeOut.shortSummary(context))
        snapshotBlocked -> failed(mode, "cmd netpolicy", "Snapshot failed")
        res?.isSuccess != true -> failed(mode, "cmd netpolicy", res?.shortSummary(context).orEmpty())
        else -> {
            val afterOut = runner.run(SystemCommand.BackgroundNetworkRules, mode)
            val nowRestricted = afterOut.isSuccess && uid.toString() in afterOut.stdout.split(Regex("\\s+"))
            val verified = nowRestricted == restrict
            if (!restrict && verified) journal.remove(journalKey)
            verifiedReport(
                mode,
                "cmd netpolicy restrict-background-blacklist",
                "$targetPkg(uid=$uid)=$wasRestricted",
                "$targetPkg(uid=$uid)=$nowRestricted",
                verified = verified,
                restored = !restrict,
            )
        }
    }
    return report
}

internal suspend fun ExtendedShellOps.wifiScanThrottling(
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
    tx: TransactionApplier,
): OperationReport {
    val key = SettingKey.of(ExtendedCatalogSpec.KEY_WIFI_SCAN_THROTTLE)
    val before = runner.run(SystemCommand.ReadValue(key), mode)
    val settingOutcome = if (before.isSuccess) {
        tx.applyChanges(listOf(ExtendedCatalogSpec.KEY_WIFI_SCAN_THROTTLE to "1"))
    } else {
        TuningOutcome(false, false, before.shortSummary(context))
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val getAction = SystemCommand.WifiControl(SystemCommand.WifiControl.Action.GET_SCAN_THROTTLE)
        val setAction = SystemCommand.WifiControl(SystemCommand.WifiControl.Action.SET_SCAN_THROTTLE_ON)
        val scanState = runner.run(getAction, mode)
        val wasDisabled = scanState.stdout.contains("disabled", ignoreCase = true)
        if (scanState.isSuccess) {
            val recorded = journal.recordRecoveryEntry(
                ExtendedRecoveryRecord(
                    "wifi_scan_throttle",
                    ExtendedRecoveryJournal.KIND_WIFICTL_SCAN,
                    if (wasDisabled) "off" else "on",
                ),
            )
            if (recorded) {
                val setRes = runner.run(setAction, mode)
                val verifyRes = runner.run(getAction, mode)
                if (setRes.isSuccess && verifyRes.stdout.contains("enabled", ignoreCase = true)) {
                    return verifiedReport(
                        mode,
                        "cmd wifi set-scan-throttle + global setting",
                        scanState.stdout.trim().ifBlank { "checked" },
                        verifyRes.stdout.trim(),
                        verified = true,
                        restored = false,
                    )
                }
            }
        }
    }
    return if (settingOutcome.verified) {
        fromOutcome(mode, "settings global wifi_scan_throttle_enabled", settingOutcome)
    } else {
        unsupported(mode, "wifi_scan_throttle", context.getString(R.string.phase6_reason_node_incompatible))
    }
}

internal fun ExtendedShellOps.optimizeWifiQueue(mode: AuthorizationMode): OperationReport {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        return unsupported(
            mode,
            "WifiLock",
            context.getString(R.string.session_op_android_10_wifi_low_latency),
        )
    }
    val before = wifiLowLatency.held
    val acquired = wifiLowLatency.acquireForForegroundSession()
    return if (acquired) {
        verifiedReport(
            mode,
            "WifiManager.WIFI_MODE_FULL_LOW_LATENCY",
            "lowLatency=$before",
            "lowLatency=$acquired",
            verified = true,
            restored = false,
        )
    } else {
        unsupported(
            mode,
            "WifiManager.WIFI_MODE_FULL_LOW_LATENCY",
            context.getString(R.string.session_op_wifi_disabled_or_unsupported),
        )
    }
}

internal suspend fun ExtendedShellOps.pauseStoreUpdates(
    mode: AuthorizationMode,
    runner: PrivilegedRunner,
): OperationReport {
    val uid = resolveAppUid(PLAY_STORE_PKG)
        ?: return unsupported(
            mode,
            "Play Store updates",
            context.getString(R.string.session_op_play_store_unavailable),
        )
    val netBefore = runner.run(SystemCommand.BackgroundNetworkRules, mode)
    if (!netBefore.isSuccess) {
        return failed(mode, "netpolicy", netBefore.shortSummary(context))
    }
    val wasRestricted = uid.toString() in netBefore.stdout.split(Regex("\\s+"))
    val pkgName = PackageName.of(PLAY_STORE_PKG)
    val useRunAny = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    val getKind = appOpGetKind(useRunAny)
    val beforeOp = runner.run(SystemCommand.AppOpControl(getKind, pkgName), mode)
    if (!beforeOp.isSuccess) {
        return failed(mode, "appops", beforeOp.shortSummary(context))
    }
    val prevOp = parseAppOpMode(beforeOp.stdout)
    val netRec = ExtendedRecoveryRecord(
        "net:$uid",
        ExtendedRecoveryJournal.KIND_NETPOLICY,
        wasRestricted.toString(),
        PLAY_STORE_PKG,
    )
    val opRec = ExtendedRecoveryRecord(
        "appop:$PLAY_STORE_PKG",
        ExtendedRecoveryJournal.KIND_APPOP,
        prevOp,
        useRunAny.toString(),
    )
    if (!journal.recordAll(listOf(netRec, opRec))) {
        return failed(mode, "recovery", "Recovery snapshot could not be saved")
    }
    val netRes = runner.run(SystemCommand.NetpolicyRestrict(uid, true), mode)
    if (!netRes.isSuccess) {
        return failed(mode, "netpolicy", netRes.shortSummary(context))
    }
    val setKind = appOpSetKind(hibernate = true, useRunAny = useRunAny)
    val opRes = runner.run(SystemCommand.AppOpControl(setKind, pkgName), mode)
    val afterNet = runner.run(SystemCommand.BackgroundNetworkRules, mode)
    val netOk = netRes.isSuccess && uid.toString() in afterNet.stdout.split(Regex("\\s+"))
    return verifiedReport(
        mode,
        "netpolicy + appops ($PLAY_STORE_PKG)",
        "net=$wasRestricted, bgOp=$prevOp",
        "net=$netOk, bgOp=${if (opRes.isSuccess) "ignore" else "unchanged"}",
        verified = netOk,
        restored = false,
    )
}
