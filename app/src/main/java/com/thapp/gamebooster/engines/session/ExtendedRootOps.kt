package com.thapp.gamebooster.engines.session

import android.content.Context
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.command.ExtendedCatalogSpec
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.result.AppError
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.core.root.NodeMutationRequest
import com.thapp.gamebooster.core.root.RootNineStepExecutor
import com.thapp.gamebooster.core.root.RootNodeDriver
import com.thapp.gamebooster.engines.whitelist.NeverOptimizeList
import com.thapp.gamebooster.infrastructure.ipc.LocalSocketClientAdapter
import com.thapp.gamebooster.infrastructure.ipc.NativeIpcBridge
import com.thapp.gamebooster.infrastructure.ipc.NativeProtocolSupport
import com.thapp.gamebooster.privileged.command.CommandValidator
import com.thapp.gamebooster.privileged.command.NodePath
import com.thapp.gamebooster.privileged.command.PackageName
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.privileged.root.RootEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

private const val MAX_PROBED_CPUS = 16
private const val START_TICK_INDEX = 19
private const val RENICE_GAME_PRIORITY = -15
private const val ROOT_CMD_TIMEOUT_MS = 5_000L

@Singleton
@Suppress("TooManyFunctions", "NestedBlockDepth")
class ExtendedRootOps @Inject constructor(
    @ApplicationContext internal val context: Context,
    internal val rootEngine: RootEngine,
    private val journal: ExtendedRecoveryJournal,
    private val socket: LocalSocketClientAdapter,
    internal val neverOptimize: NeverOptimizeList,
) {
    internal suspend fun executeExtendedRootAction(
        op: OperationId,
        pkg: String,
        value: String?,
        driver: RootNodeDriver,
        executor: RootNineStepExecutor,
    ): OperationReport? = when (op) {
        OperationId.AFINIDAD_DE_CPU_TASKSET_A_NUCLEOS_BIG_PRIME -> applyBigCoreAffinity(pkg)
        OperationId.PRIORIDAD_MAXIMA_DE_CPU_E_I_O_RENICE_15_IONICE -> applyHighProcessPriority(pkg)
        OperationId.ADRENO_ACTIVAR_SIMPLE_GPU_ALGORITHM -> applySimpleGpuAlgorithm(driver, executor)
        OperationId.MALI_POLITICA_DVFS_ALWAYS_ON_COARSE_DEMAND -> applyMaliDvfsPolicy(value, driver, executor)
        OperationId.DESACTIVAR_AHORRO_DE_ENERGIA_WIFI_POWER_SAVE_OFF -> disableWifiPowerSave()
        OperationId.EJECUTAR_FSTRIM_EN_DATA -> runRootMaintenance(
            SystemCommand.MaintenanceAction(SystemCommand.MaintenanceAction.Kind.FSTRIM),
            "sm fstrim",
        )
        OperationId.LIMPIAR_CACHE_DE_RUTAS_Y_DNS_DEL_SISTEMA -> runRootMaintenance(
            SystemCommand.MaintenanceAction(SystemCommand.MaintenanceAction.Kind.CLEAR_DNS_ROUTES),
            "ndc resolver flush",
        )
        OperationId.LIMPIAR_CACHE_DE_SHADERS_VULKAN_OPENGL_Y_DALVIK -> runRootMaintenance(
            SystemCommand.MaintenanceAction(
                SystemCommand.MaintenanceAction.Kind.CLEAR_SHADER_CACHE,
                PackageName.of(pkg),
            ),
            "code_cache shader cleanup",
        )
        else -> executeExtendedRootSystemOp(op, pkg, value, driver, executor)
    }

    private suspend fun applyBigCoreAffinity(pkg: String): OperationReport {
        val identity = resolvePidAndStart(pkg)
        val bigMask = if (identity != null) computeBigCoreHexMask() else null
        return when {
            identity == null -> unsupported(
                "taskset",
                context.getString(R.string.screen_requires_game),
            )
            bigMask == null -> unsupported("taskset", context.getString(R.string.session_op_soc_no_big_prime))
            else -> applyAffinityMask(identity.first, identity.second, bigMask)
        }
    }

    private suspend fun applyAffinityMask(
        pid: Int,
        startTick: String,
        bigMask: String,
    ): OperationReport {
        val beforeRes = rootEngine.execute(SystemCommand.ProcessAffinity(pid, startTick), ROOT_CMD_TIMEOUT_MS)
        val prevMask = if (beforeRes.isSuccess) extractHexMask(beforeRes.stdout) else null
        return when {
            !beforeRes.isSuccess -> failed("taskset", beforeRes.shortSummary(context))
            prevMask == null -> failed("taskset", context.getString(R.string.session_op_prev_mask_unreadable))
            else -> commitAffinityMutation(pid, startTick, prevMask, bigMask)
        }
    }

    private suspend fun commitAffinityMutation(
        pid: Int,
        startTick: String,
        prevMask: String,
        bigMask: String,
    ): OperationReport {
        val recorded = journal.recordRecoveryEntry(
            ExtendedRecoveryRecord(
                key = "aff:$pid:$startTick",
                kind = ExtendedRecoveryJournal.KIND_AFFINITY,
                previousValue = prevMask,
                extra = "$pid:$startTick",
            ),
        )
        if (!recorded) return failed("taskset", "Recovery snapshot could not be saved")
        val applyRes = rootEngine.execute(SystemCommand.ProcessAffinity(pid, startTick, bigMask), ROOT_CMD_TIMEOUT_MS)
        return if (!applyRes.isSuccess) {
            failed("taskset", applyRes.shortSummary(context))
        } else {
            val afterMask = extractHexMask(applyRes.stdout)
            val ok = afterMask?.lowercase(Locale.ROOT) == bigMask.lowercase(Locale.ROOT)
            verifiedRootReport("taskset -p (big/prime)", "mask=0x$prevMask", "mask=0x${afterMask ?: bigMask}", ok)
        }
    }

    private suspend fun applyHighProcessPriority(pkg: String): OperationReport {
        val identity = resolvePidAndStart(pkg)
        return if (identity == null) {
            unsupported("renice/ionice", context.getString(R.string.screen_requires_game))
        } else {
            applyPriorityForPid(identity.first, identity.second)
        }
    }

    private suspend fun applyPriorityForPid(pid: Int, startTick: String): OperationReport {
        val beforeRes = rootEngine.execute(SystemCommand.ProcessPriority(pid, startTick), ROOT_CMD_TIMEOUT_MS)
        if (!beforeRes.isSuccess) return failed("renice/ionice", beforeRes.shortSummary(context))
        val prevNice = Regex("nice=(-?\\d+)").find(beforeRes.stdout)?.groupValues?.get(1) ?: "0"
        val recorded = journal.recordRecoveryEntry(
            ExtendedRecoveryRecord(
                key = "prio:$pid:$startTick",
                kind = ExtendedRecoveryJournal.KIND_PRIORITY,
                previousValue = prevNice,
                extra = "$pid:$startTick",
            ),
        )
        if (!recorded) return failed("renice/ionice", "Recovery snapshot could not be saved")
        val applyRes = rootEngine.execute(
            SystemCommand.ProcessPriority(pid, startTick, RENICE_GAME_PRIORITY),
            ROOT_CMD_TIMEOUT_MS,
        )
        val afterNice = Regex("nice=(-?\\d+)").find(applyRes.stdout)?.groupValues?.get(1)?.toIntOrNull()
        val ok = applyRes.isSuccess && afterNice == RENICE_GAME_PRIORITY
        return if (!applyRes.isSuccess) {
            failed("renice/ionice", applyRes.shortSummary(context))
        } else {
            verifiedRootReport("renice -15 + ionice be:0", beforeRes.stdout.trim(), applyRes.stdout.trim(), ok)
        }
    }

    private suspend fun applySimpleGpuAlgorithm(
        driver: RootNodeDriver,
        executor: RootNineStepExecutor,
    ): OperationReport {
        val node = ExtendedCatalogSpec.NODE_SIMPLE_GPU_ACTIVATE
        val current = if (driver.exists(node)) driver.read(node)?.trim() else null
        val target = when (current) {
            "Y", "N" -> "Y"
            "0", "1" -> "1"
            else -> null
        }
        return if (target == null) {
            unsupported("Adreno Simple GPU Algorithm", context.getString(R.string.phase6_reason_node_incompatible))
        } else {
            val req = NodeMutationRequest(node, target, setOf("0", "1", "Y", "N"))
            executor.executeTransaction("R10 Adreno Simple GPU", node, listOf(req)).report
        }
    }

    private suspend fun applyMaliDvfsPolicy(
        requested: String?,
        driver: RootNodeDriver,
        executor: RootNineStepExecutor,
    ): OperationReport {
        val directReport = applyDirectMaliPowerPolicy(requested, driver, executor)
        val devfreqReport = if (directReport == null) applyDevfreqMaliGovernor(requested, driver, executor) else null
        return directReport
            ?: devfreqReport
            ?: unsupported("Mali DVFS Policy", context.getString(R.string.phase6_reason_node_incompatible))
    }

    private suspend fun applyDirectMaliPowerPolicy(
        requested: String?,
        driver: RootNodeDriver,
        executor: RootNineStepExecutor,
    ): OperationReport? {
        val node = ExtendedCatalogSpec.NODE_MALI_POWER_POLICY
        if (!driver.exists(node)) return null
        val raw = driver.read(node).orEmpty()
        val options = raw.replace("[", "").replace("]", "").split(Regex("\\s+")).filter { it.isNotBlank() }
        val chosen = requested?.takeIf { it in options }
            ?: listOf("always_on", "coarse_demand").firstOrNull { it in options }
        return chosen?.let {
            val req = NodeMutationRequest(node, it, options.toSet())
            executor.executeTransaction("R11 Mali DVFS Policy", node, listOf(req)).report
        }
    }

    private suspend fun applyDevfreqMaliGovernor(
        requested: String?,
        driver: RootNodeDriver,
        executor: RootNineStepExecutor,
    ): OperationReport? {
        val devfreqDirs = driver.listDirectories("/sys/class/devfreq", "")
            .filter { it.lowercase(Locale.ROOT).contains("mali") }
        for (dir in devfreqDirs) {
            val govNode = "$dir/governor"
            val avail = driver.read("$dir/available_governors")?.split(Regex("\\s+")).orEmpty()
            val chosen = requested?.takeIf { it in avail }
                ?: listOf("always_on", "coarse_demand", "performance").firstOrNull { it in avail }
            if (chosen != null) {
                val req = NodeMutationRequest(govNode, chosen, avail.toSet())
                return executor.executeTransaction("R11 Mali Devfreq Governor", govNode, listOf(req)).report
            }
        }
        return null
    }

    private suspend fun disableWifiPowerSave(): OperationReport {
        val before = rootEngine.execute(
            SystemCommand.WifiControl(SystemCommand.WifiControl.Action.GET_POWER_SAVE),
            ROOT_CMD_TIMEOUT_MS,
        )
        return if (!before.isSuccess) {
            unsupported("iw dev wlan0 power_save", context.getString(R.string.phase6_reason_node_incompatible))
        } else {
            val prevState = if (before.stdout.contains("off", ignoreCase = true)) "off" else "on"
            val recorded = journal.recordRecoveryEntry(
                ExtendedRecoveryRecord("iw_ps", ExtendedRecoveryJournal.KIND_WIFICTL_PS, prevState),
            )
            if (!recorded) {
                return failed("iw dev wlan0 power_save", "Recovery snapshot could not be saved")
            }
            val setOff = rootEngine.execute(
                SystemCommand.WifiControl(SystemCommand.WifiControl.Action.SET_POWER_SAVE_OFF),
                ROOT_CMD_TIMEOUT_MS,
            )
            if (!setOff.isSuccess) {
                failed("iw dev wlan0 power_save", setOff.shortSummary(context))
            } else {
                val after = rootEngine.execute(
                    SystemCommand.WifiControl(SystemCommand.WifiControl.Action.GET_POWER_SAVE),
                    ROOT_CMD_TIMEOUT_MS,
                )
                val ok = after.isSuccess && after.stdout.contains("off", ignoreCase = true)
                verifiedRootReport(
                    "iw dev wlan0 set power_save off",
                    before.stdout.trim(),
                    after.stdout.trim(),
                    ok,
                )
            }
        }
    }

    private suspend fun runRootMaintenance(command: SystemCommand.MaintenanceAction, method: String): OperationReport {
        val res = rootEngine.execute(command, ROOT_CMD_TIMEOUT_MS)
        val ok = res.isSuccess
        return OperationReport(
            action = method,
            method = method,
            authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
            compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
            execution = if (ok) OperationReport.ExecutionOutcome.APPLIED else OperationReport.ExecutionOutcome.FAILED,
            verification = if (ok) VerificationStatus.APPLIED_VERIFIED else VerificationStatus.FAILED,
            previousState = null,
            newState = res.stdout.trim().ifBlank { res.shortSummary(context) },
            reversible = false,
            restoration = null,
            error = if (ok) null else AppError.Unknown(res.shortSummary(context)),
        )
    }

    private suspend fun resolvePidAndStart(pkg: String): Pair<Int, String>? {
        val pidRes = rootEngine.execute(SystemCommand.ProcessId(PackageName.of(pkg)), ROOT_CMD_TIMEOUT_MS)
        val pid = pidRes.stdout.trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
        val statRes = pid?.let {
            rootEngine.execute(SystemCommand.ReadNode(NodePath.of("/proc/$it/stat")), ROOT_CMD_TIMEOUT_MS)
        }
        val startTick = statRes?.takeIf { it.isSuccess }?.stdout
            ?.substringAfterLast(") ", "")
            ?.split(Regex("\\s+"))
            ?.getOrNull(START_TICK_INDEX)
            ?.takeIf { it.isNotBlank() }
        return if (pid != null && startTick != null) pid to startTick else null
    }

    private suspend fun computeBigCoreHexMask(): String? {
        val cpuMax = linkedMapOf<Int, Long>()
        for (cpu in 0 until MAX_PROBED_CPUS) {
            val res = rootEngine.execute(
                SystemCommand.ReadNode(NodePath.of("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq")),
                ROOT_CMD_TIMEOUT_MS,
            )
            if (res.isSuccess) {
                res.stdout.trim().toLongOrNull()?.let { cpuMax[cpu] = it }
            }
        }
        val minMaxFreq = cpuMax.values.minOrNull()
        val maxMaxFreq = cpuMax.values.maxOrNull()
        var mask = 0L
        if (minMaxFreq != null && maxMaxFreq != null && maxMaxFreq > minMaxFreq) {
            cpuMax.forEach { (cpu, freq) ->
                if (freq > minMaxFreq) mask = mask or (1L shl cpu)
            }
        }
        return if (mask <= 0L) null else java.lang.Long.toHexString(mask)
    }

    private fun extractHexMask(stdout: String): String? =
        Regex("(?:affinity|mask):\\s*([0-9a-fA-F]+)", RegexOption.IGNORE_CASE)
            .find(stdout)?.groupValues?.get(1)
            ?.takeIf { CommandValidator.validateHexMask(it) }
            ?: stdout.trim().split(Regex("\\s+")).lastOrNull()?.removePrefix("0x")
                ?.takeIf { CommandValidator.validateHexMask(it) }

    private fun verifiedRootReport(method: String, before: String, after: String, ok: Boolean) = OperationReport(
        action = method,
        method = method,
        authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
        compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
        execution = if (ok) OperationReport.ExecutionOutcome.APPLIED else OperationReport.ExecutionOutcome.FAILED,
        verification = if (ok) VerificationStatus.APPLIED_VERIFIED else VerificationStatus.FAILED,
        previousState = before,
        newState = after,
        reversible = ok,
        restoration = null,
        error = if (ok) null else AppError.Unknown(after),
    )

    internal fun unsupported(method: String, reason: String) = OperationReport.notExecuted(
        action = method,
        method = method,
        reason = reason,
        authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
        verificationStatus = VerificationStatus.NOT_SUPPORTED,
    )

    internal suspend fun tryDaemon(
        subsystemId: Int,
        method: String,
        payload: String,
        beforeLabel: String,
        afterLabel: String,
    ): OperationReport? {
        val support = try {
            socket.probeProtocol()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            NativeProtocolSupport.Unavailable
        }
        val reply = if (support is NativeProtocolSupport.GbmdV2) {
            try {
                socket.sendCommand(subsystemId, NativeIpcBridge.APPLY_TUNING, payload)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        return if (reply?.successful == true) {
            OperationReport(
                action = method,
                method = "$method (gb_masterd #$subsystemId)",
                authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
                compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
                execution = OperationReport.ExecutionOutcome.APPLIED,
                verification = VerificationStatus.APPLIED_VERIFIED,
                previousState = beforeLabel,
                newState = afterLabel.ifBlank { reply.body.ifBlank { payload } },
                reversible = true,
                restoration = null,
                error = null,
            )
        } else {
            null
        }
    }

    internal fun failed(method: String, reason: String) = OperationReport.notExecuted(
        action = method,
        method = method,
        reason = reason,
        authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
        verificationStatus = VerificationStatus.FAILED,
    )
}
