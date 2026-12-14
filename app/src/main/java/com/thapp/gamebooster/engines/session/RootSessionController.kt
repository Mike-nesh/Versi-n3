package com.thapp.gamebooster.engines.session

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import com.thapp.gamebooster.core.command.RecordedProcessEnded
import com.thapp.gamebooster.core.command.TuningSpec
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.core.root.RootCatalogOperations
import com.thapp.gamebooster.core.root.RootNineStepExecutor
import com.thapp.gamebooster.core.root.RootNodeDriver
import com.thapp.gamebooster.core.root.RootSnapshotStore
import com.thapp.gamebooster.privileged.command.CommandParser
import com.thapp.gamebooster.privileged.command.RecoveryCommands
import com.thapp.gamebooster.privileged.command.NodePath
import com.thapp.gamebooster.privileged.command.SettingKey
import com.thapp.gamebooster.privileged.command.SettingValue
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.privileged.root.RootEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.withLock

@Singleton
class RootSessionController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val rootEngine: RootEngine,
    private val journalStore: TuningJournalStore,
    private val extendedRoot: ExtendedRootOps,
    private val extendedCoordinator: ExtendedSessionCoordinator,
) {
    private val snapshotAdapter = object : RootSnapshotStore {
        override val activeActionNumber: Int?
            get() = journalStore.activeActionNumber

        override fun load(): List<TuningEntry> = journalStore.load().also {
            check(journalStore.corruptionReport() == null) { "Unreadable recovery journal" }
        }
        override fun save(entries: List<TuningEntry>) = journalStore.save(entries)
    }

    private val nodeDriver = object : RootNodeDriver {
        override suspend fun exists(path: String): Boolean =
            try { File(path).exists() || read(path) != null } catch (_: RecordedProcessEnded) { false }

        override suspend fun read(path: String): String? {
            val cmd = runCatching { SystemCommand.ReadNode(NodePath.of(path)) }.getOrNull()
                ?: CommandParser.parse("cat $path") ?: return null
            val res = rootEngine.execute(cmd, ROOT_NODE_TIMEOUT_MS)
            val processEnded = res.stdout.trim() == TuningSpec.PROCESS_ENDED
            if (res.isSuccess && processEnded && TuningSpec.processScoreKey.matches(path)) {
                throw RecordedProcessEnded()
            }
            if (!res.isSuccess) return null
            val trimmed = res.stdout.trim()
            return if (path == "/sys/block/zram0/comp_algorithm" ||
                path.endsWith("/scheduler") ||
                path == "/proc/sys/kernel/printk"
            ) {
                TuningSpec.extractNodeValue(path, trimmed) ?: trimmed
            } else {
                trimmed
            }
        }

        override suspend fun write(path: String, value: String): Boolean {
            val cmd = runCatching {
                SystemCommand.ApplyValue(SettingValue.of(SettingKey.of(path), value))
            }.getOrNull() ?: return false
            return rootEngine.execute(cmd, ROOT_NODE_TIMEOUT_MS).isSuccess
        }

        override suspend fun restore(path: String, value: String): Boolean {
            val entry = journalStore.load().singleOrNull { it.key == path && it.before == value } ?: return false
            return rootEngine.execute(RecoveryCommands.entry(entry), ROOT_NODE_TIMEOUT_MS).isSuccess
        }

        override suspend fun listDirectories(parentPath: String, prefix: String): List<String> {
            val dirCmd = when (parentPath) {
                "/sys/devices/system/cpu/cpufreq" -> SystemCommand.ListNodes(SystemCommand.Directory.CPU)
                "/sys/class/devfreq" -> SystemCommand.ListNodes(SystemCommand.Directory.GPU)
                else -> return emptyList()
            }
            val res = rootEngine.execute(dirCmd, ROOT_NODE_TIMEOUT_MS)
            if (!res.isSuccess) return emptyList()
            return res.stdout.split(Regex("\\s+")).filter { it.isNotBlank() && (prefix.isEmpty() || it
                .substringAfterLast("/").startsWith(prefix)) }
        }

        override suspend fun pidOf(packageName: String): Int? {
            val cmd = CommandParser.parse("pidof $packageName") ?: return null
            val res = rootEngine.execute(cmd, ROOT_PID_TIMEOUT_MS)
            return if (res.isSuccess) res.stdout.trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull() else null
        }

        override fun deviceCodeName(): String = Build.DEVICE.orEmpty()
        override fun deviceModel(): String = Build.MODEL.orEmpty()
        override fun isCharging(): Boolean = context.getSystemService(BatteryManager::class.java)?.isCharging == true
        override fun bootId(): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }

    private val executor = RootNineStepExecutor(nodeDriver, snapshotAdapter)
    private val operations = RootCatalogOperations(nodeDriver, executor)

    suspend fun executeRootAction(actionNumber: Int, pkg: String, value: String?,
        manualConfirmed: Boolean): OperationReport {
        if (!manualConfirmed) {
            return OperationReport.notExecuted(
                action = context.getString(R.string.phase6_root_action_title, actionNumber),
                method = "Root 9-Step Transaction",
                reason = context.getString(R.string.phase6_reason_confirm_warning),
                authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
                verificationStatus = VerificationStatus.NOT_VERIFIED,
            )
        }
        if (!rootEngine.isAvailable()) {
            return OperationReport.notExecuted(
                action = context.getString(R.string.phase6_root_action_title, actionNumber),
                method = "Root 9-Step Transaction",
                reason = context.getString(R.string.screen_requires_root),
                authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
                verificationStatus = VerificationStatus.REQUIRES_ROOT,
            )
        }
        val operation = OperationId.fromLegacyNumber(actionNumber)
        return journalStore.transactionMutex.withLock {
            val previousActionNumber = journalStore.activeActionNumber
            journalStore.activeActionNumber = actionNumber
            try {
                extendedCoordinator.withActionNumber(actionNumber) {
                    if (operation == OperationId.ELEVAR_FRECUENCIA_MINIMA_DE_CPU_AL_60) {
                        extendedRoot.tryDaemon(
                            subsystemId = 1,
                            method = "cpufreq/scaling_min_freq",
                            payload = "min_pct=60",
                            beforeLabel = "cpufreq",
                            afterLabel = "min=60%",
                        ) ?: operations.r2CpuMinFrequency(DEFAULT_CPU_MIN_PERCENT).report
                    } else {
                        applyOperation(operation, value, pkg)?.report
                            ?: operation?.let { extendedRoot.executeExtendedRootAction(
                                it, pkg, value, nodeDriver, executor
                            ) }
                            ?: OperationReport.notExecuted(
                                action = context.getString(R.string.phase6_root_action_title, actionNumber),
                                method = "Root 9-Step Transaction",
                                reason = context.getString(R.string.phase6_reason_node_incompatible),
                                authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
                                verificationStatus = VerificationStatus.NOT_SUPPORTED,
                            )
                    }
                }
            } finally {
                journalStore.activeActionNumber = previousActionNumber
            }
        }
    }

    private suspend fun applyOperation(operation: OperationId?, value: String?, pkg: String) = when (operation) {
            OperationId.GOBERNADOR_CPU_A_PERFORMANCE_EN_TODOS_LOS_CLUSTERES,
            OperationId.GOBERNADOR_CPU_A_SCHEDUTIL_BALANCE_TERMICO -> operations.r1CpuGovernor(
                value ?: if (operation == OperationId.GOBERNADOR_CPU_A_SCHEDUTIL_BALANCE_TERMICO) {
                    "schedutil"
                } else {
                    "performance"
                },
            )
            OperationId.LIMITAR_FRECUENCIA_MAXIMA_AL_85_ANTI_THROTTLING, OperationId.CPU_PROFILE ->
                operations.r2CpuFrequencyLimits(value ?: "equilibrado")
            OperationId.ELEVAR_TOP_APP_UCLAMP_MIN_AL_60,
            OperationId.ACTIVAR_EAS_SCHEDTUNE_UCLAMP_BOOST -> operations.r3GamePriority(value ?: "60.00")
            OperationId.GOBERNADOR_GPU_DEVFREQ_A_PERFORMANCE -> operations.r4GpuGovernor(value ?: "performance")
            OperationId.FIJAR_FRECUENCIA_MINIMA_DE_GPU_AL_ESCALON_MEDIO, OperationId.GPU_PROFILE ->
                operations.r5GpuMinFrequency(value ?: "medium")
            OperationId.ADRENO_MANTENER_RAILES_DE_ENERGIA_GPU_ACTIVOS -> operations.r6AdrenoAdvanced("force_rail_on")
            OperationId.ADRENO_DESACTIVAR_GPU_NAP_THROTTLING_PREMATURO -> operations.r6AdrenoAdvanced("force_no_nap")
            OperationId.ADRENO_ACTIVAR_BUS_SPLIT_PARA_ANCHO_DE_BANDA -> operations.r6AdrenoAdvanced("bus_split")
            OperationId.PROTEGER_EL_PROCESO_DEL_JUEGO_CONTRA_OOM_KILLER -> operations.r7ProtectGameFromOom(
                pkg, value ?: "-300")
            OperationId.LIMITAR_CORRIENTE_DE_CARGA_MIENTRAS_SE_JUEGA_1_5A, OperationId.CHARGING_PROFILE ->
                operations.r8ChargingCurrentLimit(value ?: "1500000")
            OperationId.ACTIVAR_BYPASS_CHARGING_ALIMENTACION_DIRECTA -> operations.r9BypassCharging()
            else -> null
        }

    private companion object {
        const val ROOT_NODE_TIMEOUT_MS = 2_500L
        const val ROOT_PID_TIMEOUT_MS = 2_000L
        const val DEFAULT_CPU_MIN_PERCENT = 60
    }
}
