package com.thapp.gamebooster.engines.session

import android.content.Context
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.command.ExtendedCatalogSpec
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.result.AppError
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.engines.whitelist.NeverOptimizeList
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelOrchestrator
import com.thapp.gamebooster.infrastructure.compat.detector.RomDetector
import com.thapp.gamebooster.infrastructure.system_apis.WifiLowLatencyAdapter
import com.thapp.gamebooster.privileged.command.CommandResult
import com.thapp.gamebooster.privileged.command.PackageName
import com.thapp.gamebooster.privileged.command.SettingKey
import com.thapp.gamebooster.privileged.command.SettingValue
import com.thapp.gamebooster.privileged.command.SystemCommand
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private const val FIRST_APP_UID = 10_000
private const val DEFAULT_POINTER_SPEED = "5"
private const val ADD_REMOVE_PARTS = 2

internal fun interface PrivilegedRunner {
    suspend fun run(command: SystemCommand, mode: AuthorizationMode): CommandResult
}

internal fun interface TransactionApplier {
    suspend fun applyChanges(changes: List<Pair<String, String>>): TuningOutcome
}

@Singleton
@Suppress("TooManyFunctions", "CyclomaticComplexMethod", "LongParameterList")
class ExtendedShellOps @Inject constructor(
    @ApplicationContext internal val context: Context,
    internal val journal: ExtendedRecoveryJournal,
    internal val neverOptimize: NeverOptimizeList,
    internal val romDetector: RomDetector,
    internal val adbTunnel: AdbTunnelOrchestrator,
    internal val wifiLowLatency: WifiLowLatencyAdapter,
) {
    internal suspend fun executeExtendedShellAction(
        op: OperationId,
        pkg: String,
        value: String?,
        mode: AuthorizationMode,
        runner: PrivilegedRunner,
        tx: TransactionApplier,
    ): OperationReport? = when (op) {
        OperationId.RESTRINGIR_RED_EN_2O_PLANO_POR_APP -> restrictNetpolicyPkg(value, pkg, mode, runner)
        OperationId.WIFI_SCAN_THROTTLING_ACTIVADO -> wifiScanThrottling(mode, runner, tx)
        OperationId.DESACTIVAR_ESCANEO_BLE_EN_SEGUNDO_PLANO -> simpleSetting(
            ExtendedCatalogSpec.KEY_BLE_SCAN_ALWAYS,
            "0",
            mode,
            tx,
        )
        OperationId.OPTIMIZAR_COLA_DE_PAQUETES_WIFI -> optimizeWifiQueue(mode)
        OperationId.HIBERNAR_APPS_PESADAS_SELECCIONADAS,
        OperationId.FREEZE_SELECTED_APPS -> hibernateSelectedPkg(value, pkg, mode, runner)
        OperationId.LIMPIAR_CACHE_CODE_CACHE_DEL_JUEGO -> clearGameShaderCache(pkg, mode, runner)
        OperationId.FORZAR_DOZE_LIGERO_INMEDIATO_A_APPS_DE_FONDO -> demoteAppStandbyBucket(value, pkg, mode, runner, tx)
        OperationId.TRIM_DE_MEMORIA_A_PROCESOS_EN_CACHE -> trimCachedMemory(mode, runner)
        OperationId.LIMITAR_PROCESOS_EN_2O_PLANO_MAX_4 -> limitBackgroundProcesses(value, mode, runner, tx)
        OperationId.SENSIBILIDAD_TACTIL_ALTA_TOUCH_BOOST -> touchBoostSetting(mode, runner, tx)
        OperationId.VELOCIDAD_DE_PUNTERO_MUESTREO_TACTIL_7 -> simpleSetting(
            ExtendedCatalogSpec.KEY_POINTER_SPEED,
            value ?: DEFAULT_POINTER_SPEED,
            mode,
            tx,
        )
        OperationId.REDUCIR_SENSIBILIDAD_DE_GESTOS_DE_BORDE -> reduceEdgeGestures(mode, runner, tx)
        OperationId.DESACTIVAR_CAPTURA_CON_3_DEDOS_EN_PARTIDA -> disableThreeFingerScreenshot(mode, runner, tx)
        OperationId.XIAOMI_POCO_TOUCH_SAMPLING_ALTO_EN_GAME_TURBO -> xiaomiTouchSampling(mode, runner, tx)
        OperationId.SAMSUNG_ONE_UI_FORZAR_MODO_DE_REFRESCO_ALTO -> samsungHighRefresh(mode, runner, tx)
        OperationId.REALME_ONEPLUS_OPPO_MODO_ALTO_RENDIMIENTO -> oplusHighPerf(mode, runner, tx)
        OperationId.MOTOROLA_PERFIL_RENDIMIENTO_MOTO_GAMETIME -> motorolaGameTime(pkg, mode, runner, tx)
        OperationId.PAUSE_APP_UPDATES -> pauseStoreUpdates(mode, runner)
        OperationId.COMPILACION_AOT_GUIADA_POR_PERFIL_SPEED_PROFILE -> compileSpeedProfile(pkg, mode, runner)
        else -> null
    }

    private suspend fun clearGameShaderCache(
        pkg: String,
        mode: AuthorizationMode,
        runner: PrivilegedRunner,
    ): OperationReport {
        val method = context.getString(R.string.catalog_clear_game_code_cache_316)
        val packageName = runCatching { PackageName.of(pkg) }.getOrNull()
        if (pkg == SessionTuningEngine.DEFAULT_PACKAGE || packageName == null) {
            return failed(mode, method, context.getString(R.string.screen_requires_game))
        }
        val res = runner.run(
            SystemCommand.MaintenanceAction(
                SystemCommand.MaintenanceAction.Kind.CLEAR_SHADER_CACHE,
                packageName,
            ),
            mode,
        )
        return if (res.isSuccess) {
            verifiedReport(
                mode,
                method,
                "code_cache / shader_cache",
                res.stdout.trim().ifEmpty { "cleared" },
                verified = true,
                restored = false,
            )
        } else {
            val err = res.stderr.trim().ifEmpty { context.getString(R.string.phase6_reason_node_incompatible) }
            failed(mode, method, err)
        }
    }

    private suspend fun demoteAppStandbyBucket(
        value: String?,
        gamePkg: String,
        mode: AuthorizationMode,
        runner: PrivilegedRunner,
        tx: TransactionApplier,
    ): OperationReport {
        val method = context.getString(R.string.catalog_idle_background_apps_324)
        val parts = value?.split(':', limit = 2)
        val action = parts?.getOrNull(0)
        val targetPkg = parts?.getOrNull(1).orEmpty()
        val packageName = runCatching { PackageName.of(targetPkg) }.getOrNull()
        return when {
            parts?.size != 2 || action !in setOf("add", "remove") ->
                failed(mode, method, context.getString(R.string.message_select_a_valid_value_for_this_function_38))
            packageName == null || isProtectedTarget(targetPkg, gamePkg) ->
                failed(mode, method, context.getString(R.string.session_message_select_a_valid_package_2))
            else -> applyStandbyBucketMutation(action == "add", targetPkg, packageName, mode, runner, tx, method)
        }
    }

    @Suppress("LongParameterList")
    private suspend fun applyStandbyBucketMutation(
        demote: Boolean,
        targetPkg: String,
        packageName: PackageName,
        mode: AuthorizationMode,
        runner: PrivilegedRunner,
        tx: TransactionApplier,
        method: String,
    ): OperationReport {
        val userId = runner.run(SystemCommand.CurrentUser, mode).stdout.trim().toIntOrNull() ?: 0
        val bucket = if (demote) "40" else "10"
        return if (demote) {
            fromOutcome(mode, method, tx.applyChanges(listOf("standby:$userId:$targetPkg" to bucket)))
        } else {
            val key = SettingKey.Standby(userId, packageName)
            val applyRes = runner.run(SystemCommand.ApplyValue(SettingValue.of(key, bucket)), mode)
            if (applyRes.isSuccess) {
                verifiedReport(mode, method, "40", bucket, verified = true, restored = true)
            } else {
                val err = applyRes.stderr.trim().ifEmpty {
                    context.getString(R.string.phase6_reason_node_incompatible)
                }
                failed(mode, method, err)
            }
        }
    }

    private suspend fun simpleSetting(
        key: String,
        target: String,
        mode: AuthorizationMode,
        tx: TransactionApplier,
    ): OperationReport {
        val out = tx.applyChanges(listOf(key to target))
        return fromOutcome(mode, "settings ($key=$target)", out)
    }

    internal suspend fun probeAndApplyBinaryKey(
        key: String,
        target: String,
        mode: AuthorizationMode,
        runner: PrivilegedRunner,
        tx: TransactionApplier,
        methodLabel: String,
    ): OperationReport {
        val read = runner.run(SystemCommand.ReadValue(SettingKey.of(key)), mode)
        if (!read.isSuccess || read.stdout.trim() !in setOf("0", "1")) {
            return unsupported(mode, methodLabel, context.getString(R.string.phase6_reason_node_incompatible))
        }
        return fromOutcome(mode, methodLabel, tx.applyChanges(listOf(key to target)))
    }

    internal fun isProtectedTarget(targetPkg: String, gamePkg: String): Boolean =
        targetPkg == context.packageName || targetPkg == gamePkg || neverOptimize.isExempt(targetPkg)

    internal suspend fun withAddRemoveTarget(
        value: String?,
        gamePkg: String,
        mode: AuthorizationMode,
        method: String,
        block: suspend (add: Boolean, targetPkg: String) -> OperationReport,
    ): OperationReport {
        val parts = value?.split(':', limit = ADD_REMOVE_PARTS).orEmpty()
        return when {
            parts.size != ADD_REMOVE_PARTS || parts[0] !in setOf("add", "remove") -> failed(
                mode,
                method,
                context.getString(R.string.message_select_a_valid_value_for_this_function_38),
            )
            parts[0] == "add" && isProtectedTarget(parts[1], gamePkg) -> failed(
                mode,
                method,
                context.getString(R.string.session_message_select_a_valid_package_2),
            )
            else -> block(parts[0] == "add", parts[1])
        }
    }

    internal fun appOpGetKind(useRunAny: Boolean): SystemCommand.AppOpControl.Kind =
        if (useRunAny) SystemCommand.AppOpControl.Kind.GET_RUN_ANY else SystemCommand.AppOpControl.Kind.GET_RUN_BG

    internal fun appOpSetKind(hibernate: Boolean, useRunAny: Boolean): SystemCommand.AppOpControl.Kind = when {
        hibernate && useRunAny -> SystemCommand.AppOpControl.Kind.SET_RUN_ANY_IGNORE
        hibernate -> SystemCommand.AppOpControl.Kind.SET_RUN_BG_IGNORE
        useRunAny -> SystemCommand.AppOpControl.Kind.SET_RUN_ANY_ALLOW
        else -> SystemCommand.AppOpControl.Kind.SET_RUN_BG_ALLOW
    }

    internal fun resolveAppUid(pkg: String): Int? = runCatching {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getApplicationInfo(pkg, 0)
        info.uid.takeIf { it >= FIRST_APP_UID }
    }.getOrNull()

    internal fun parseAppOpMode(stdout: String): String = when {
        stdout.contains("ignore", ignoreCase = true) -> "ignore"
        stdout.contains("deny", ignoreCase = true) -> "deny"
        stdout.contains("default", ignoreCase = true) -> "default"
        else -> "allow"
    }

    internal fun fromOutcome(mode: AuthorizationMode, method: String, outcome: TuningOutcome) = OperationReport(
        action = method,
        method = method,
        authorizationRequirement = req(mode),
        compatibility = if (outcome.verified) {
            OperationReport.CompatibilityAssessment.SUPPORTED
        } else {
            OperationReport.CompatibilityAssessment.UNVERIFIED
        },
        execution = if (outcome.verified) {
            OperationReport.ExecutionOutcome.APPLIED
        } else {
            OperationReport.ExecutionOutcome.FAILED
        },
        verification = if (outcome.verified) VerificationStatus.APPLIED_VERIFIED else VerificationStatus.FAILED,
        previousState = null,
        newState = outcome.detail,
        reversible = outcome.verified,
        restoration = null,
        error = if (outcome.verified) null else AppError.Unknown(outcome.detail),
    )

    internal fun verifiedReport(
        mode: AuthorizationMode,
        method: String,
        before: String,
        after: String,
        verified: Boolean,
        restored: Boolean,
        oneShot: Boolean = false,
    ) = OperationReport(
        action = method,
        method = method,
        authorizationRequirement = req(mode),
        compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
        execution = if (verified) OperationReport.ExecutionOutcome.APPLIED else OperationReport.ExecutionOutcome.FAILED,
        verification = if (verified) VerificationStatus.APPLIED_VERIFIED else VerificationStatus.FAILED,
        previousState = before,
        newState = after,
        reversible = !oneShot && !restored && verified,
        restoration = if (restored) OperationReport.RestorationOutcome(verified, after) else null,
        error = if (verified) null else AppError.Unknown(after),
    )

    internal fun unsupported(mode: AuthorizationMode, method: String, reason: String) =
        OperationReport.notExecuted(
            action = method,
            method = method,
            reason = reason,
            authorizationRequirement = req(mode),
            verificationStatus = VerificationStatus.NOT_SUPPORTED,
        )

    internal fun failed(mode: AuthorizationMode, method: String, reason: String) =
        OperationReport.notExecuted(
            action = method,
            method = method,
            reason = reason,
            authorizationRequirement = req(mode),
            verificationStatus = VerificationStatus.FAILED,
        )

    private fun req(mode: AuthorizationMode) = if (mode == AuthorizationMode.ROOT_DIRECT) {
        OperationReport.AuthorizationRequirement.ROOT
    } else {
        OperationReport.AuthorizationRequirement.SHELL
    }
}
