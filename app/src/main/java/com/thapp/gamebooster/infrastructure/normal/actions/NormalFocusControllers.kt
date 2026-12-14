package com.thapp.gamebooster.infrastructure.normal.actions

import android.content.ContentResolver
import android.content.Context
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.net.AppNetRule
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.result.AppError
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.engines.normal.actions.GameNotificationListenerService
import com.thapp.gamebooster.infrastructure.persistence.normal.NormalPreferencesStore
import com.thapp.gamebooster.engines.whitelist.NeverOptimizeList
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private data class FocusReportSpec(
    val action: String,
    val method: String,
    val before: String,
    val after: String,
    val verified: Boolean,
    val restored: Boolean,
)

@Singleton
class NormalFocusControllers @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: NormalPreferencesStore,
    private val whitelist: NeverOptimizeList,
) {
    fun applyTimedPackageMute(input: String?, activeGamePackage: String): OperationReport {
        val actionTitle = context.getString(R.string.cat_title_silence_selected_apps)
        return if (!GameNotificationListenerService.isPermissionGranted(context)) {
            OperationReport.notExecuted(
                action = actionTitle,
                method = METHOD_NLS,
                reason = context.getString(R.string.phase3_reason_notification_listener),
                verificationStatus = VerificationStatus.AUTHORIZATION_DENIED,
            )
        } else if (input == null || input == "off") {
            disableAllMutes(actionTitle, store.activeMutedPackages().size)
        } else {
            applySinglePackageMute(actionTitle, input, activeGamePackage)
        }
    }

    private fun disableAllMutes(actionTitle: String, beforeCount: Int): OperationReport {
        val cleared = store.clearMutedPackages()
        return verifiedReport(
            FocusReportSpec(
                action = actionTitle,
                method = METHOD_NLS_FILTER,
                before = "$beforeCount muted",
                after = "${store.activeMutedPackages().size} muted",
                verified = cleared,
                restored = true,
            ),
        )
    }

    private fun applySinglePackageMute(
        actionTitle: String,
        input: String,
        activeGamePackage: String,
    ): OperationReport {
        val beforeCount = store.activeMutedPackages().size
        val parts = input.split(':', limit = 2)
        val validInput = parts.size == 2 && AppNetRule.isValidPackage(parts[1])
        return when {
            !validInput -> failedReport(
                actionTitle,
                METHOD_NLS,
                context.getString(R.string.message_select_a_valid_value_for_this_function_38),
                VerificationStatus.FAILED,
            )
            parts[0] == "remove" -> unmuteTargetPackage(actionTitle, parts[1], beforeCount)
            else -> muteTargetPackage(actionTitle, parts[0], parts[1], activeGamePackage, beforeCount)
        }
    }

    private fun unmuteTargetPackage(
        actionTitle: String,
        targetPkg: String,
        beforeCount: Int,
    ): OperationReport {
        val ok = store.removeMutedPackage(targetPkg)
        val remaining = store.activeMutedPackages()
        return verifiedReport(
            FocusReportSpec(
                action = actionTitle,
                method = METHOD_NLS_FILTER,
                before = "$beforeCount muted",
                after = "$targetPkg unmuted (active=${remaining.size})",
                verified = ok,
                restored = remaining.isEmpty(),
            ),
        )
    }

    private fun muteTargetPackage(
        actionTitle: String,
        op: String,
        targetPkg: String,
        activeGamePackage: String,
        beforeCount: Int,
    ): OperationReport {
        val protectedPkg = isPackageProtectedFromMute(targetPkg, activeGamePackage)
        val installed = !protectedPkg && runCatching {
            context.packageManager.getPackageInfo(targetPkg, 0)
        }.isSuccess
        return when {
            protectedPkg -> failedReport(
                actionTitle,
                METHOD_NLS,
                context.getString(R.string.session_message_select_a_valid_package_2),
                VerificationStatus.FAILED,
            )
            !installed -> failedReport(
                actionTitle,
                METHOD_NLS,
                context.getString(R.string.session_message_select_a_valid_package_2),
                VerificationStatus.NOT_SUPPORTED,
            )
            else -> {
                val minutes = when (op) {
                    "5", "15", "30", "60" -> op.toLong()
                    else -> DEFAULT_MUTE_MINUTES
                }
                val expiresAt = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(minutes)
                val ok = store.setMutedPackageUntil(targetPkg, expiresAt)
                verifiedReport(
                    FocusReportSpec(
                        action = actionTitle,
                        method = METHOD_NLS_FILTER,
                        before = "$beforeCount muted",
                        after = "$targetPkg muted ${minutes}m (active=${store.activeMutedPackages().size})",
                        verified = ok,
                        restored = false,
                    ),
                )
            }
        }
    }

    private fun isPackageProtectedFromMute(targetPkg: String, activeGamePackage: String): Boolean =
        targetPkg == context.packageName || targetPkg == activeGamePackage || whitelist.isExempt(targetPkg)

    fun applyMasterSyncPause(enablePause: Boolean): OperationReport {
        val actionTitle = context.getString(R.string.cat_title_pause_account_sync)
        return runCatching {
            val before = ContentResolver.getMasterSyncAutomatically()
            if (enablePause) {
                pauseMasterSync(store, actionTitle, before)
            } else {
                restoreMasterSync(store, actionTitle, before)
            }
        }.getOrElse { error ->
            failedReport(
                actionTitle,
                "ContentResolver.setMasterSyncAutomatically",
                error.message ?: context.getString(R.string.controls_failed),
                VerificationStatus.FAILED,
            )
        }
    }

    fun restoreFocusControls() {
        store.clearMutedPackages()
        if (store.getBoolean(KEY_SYNC_ACTIVE, false)) {
            val prevSync = store.getInt(KEY_PREV_SYNC, 1) != 0
            runCatching {
                ContentResolver.setMasterSyncAutomatically(prevSync)
                if (ContentResolver.getMasterSyncAutomatically() == prevSync) {
                    store.clearPendingSettings(KEY_SYNC_ACTIVE)
                }
            }
        }
    }

    fun hasActionRecovery(action: OperationId): Boolean = when (action) {
        OperationId.SILENCIAR_APP_ESPECIFICA_POR_X_MINUTOS ->
            store.activeMutedPackages().isNotEmpty()
        OperationId.PAUSAR_SINCRONIZACION_AUTOMATICA_DE_CUENTAS ->
            store.getBoolean(KEY_SYNC_ACTIVE, false)
        else -> false
    }

    fun restoreAction(action: OperationId): Boolean = when (action) {
        OperationId.SILENCIAR_APP_ESPECIFICA_POR_X_MINUTOS ->
            store.clearMutedPackages()
        OperationId.PAUSAR_SINCRONIZACION_AUTOMATICA_DE_CUENTAS ->
            applyMasterSyncPause(false).restoration?.success == true
        else -> false
    }

    fun hasPendingFocusControls(): Boolean =
        store.activeMutedPackages().isNotEmpty() || store.getBoolean(KEY_SYNC_ACTIVE, false)

    companion object {
        private const val METHOD_NLS = "NotificationListenerService"
        private const val METHOD_NLS_FILTER = "NotificationListenerService (timed package filter)"
        private const val DEFAULT_MUTE_MINUTES = 15L
        internal const val KEY_SYNC_ACTIVE = "normal_n63_sync_active"
        internal const val KEY_PREV_SYNC = "normal_n63_prev_sync"
    }
}

private fun failedReport(
    actionTitle: String,
    method: String,
    reason: String,
    status: VerificationStatus,
): OperationReport = OperationReport.notExecuted(
    action = actionTitle,
    method = method,
    reason = reason,
    verificationStatus = status,
)

private fun pauseMasterSync(store: NormalPreferencesStore, actionTitle: String, before: Boolean): OperationReport {
    check(
        store.savePendingSettings(
            NormalFocusControllers.KEY_SYNC_ACTIVE,
            mapOf(NormalFocusControllers.KEY_PREV_SYNC to if (before) 1 else 0),
        ),
    ) { "Snapshot write failed" }
    ContentResolver.setMasterSyncAutomatically(false)
    val after = ContentResolver.getMasterSyncAutomatically()
    return verifiedReport(
        FocusReportSpec(
            action = actionTitle,
            method = "ContentResolver.setMasterSyncAutomatically(false)",
            before = "autoSync=$before",
            after = "autoSync=$after",
            verified = !after,
            restored = false,
        ),
    )
}

private fun restoreMasterSync(store: NormalPreferencesStore, actionTitle: String, before: Boolean): OperationReport {
    val restoreValue = if (store.getBoolean(NormalFocusControllers.KEY_SYNC_ACTIVE, false)) {
        store.getInt(NormalFocusControllers.KEY_PREV_SYNC, 1) != 0
    } else {
        true
    }
    ContentResolver.setMasterSyncAutomatically(restoreValue)
    val after = ContentResolver.getMasterSyncAutomatically()
    val ok = after == restoreValue && store.clearPendingSettings(NormalFocusControllers.KEY_SYNC_ACTIVE)
    return verifiedReport(
        FocusReportSpec(
            action = actionTitle,
            method = "ContentResolver.setMasterSyncAutomatically($restoreValue)",
            before = "autoSync=$before",
            after = "autoSync=$after",
            verified = ok,
            restored = true,
        ),
    )
}

private fun verifiedReport(spec: FocusReportSpec): OperationReport = OperationReport(
    action = spec.action,
    method = spec.method,
    authorizationRequirement = OperationReport.AuthorizationRequirement.NORMAL,
    compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
    execution = if (spec.verified) {
        OperationReport.ExecutionOutcome.APPLIED
    } else {
        OperationReport.ExecutionOutcome.FAILED
    },
    verification = if (spec.verified) VerificationStatus.APPLIED_VERIFIED else VerificationStatus.FAILED,
    previousState = spec.before,
    newState = spec.after,
    reversible = !spec.restored,
    restoration = if (spec.restored) {
        OperationReport.RestorationOutcome(
            success = spec.verified,
            details = spec.after,
        )
    } else {
        null
    },
    error = if (spec.verified) {
        null
    } else {
        AppError.VerificationFailed(spec.after, expected = "verified", observed = spec.after)
    },
)
