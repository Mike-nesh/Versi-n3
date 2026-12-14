package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.core.command.TuningSpec
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.core.root.NodeMutationRequest
import com.thapp.gamebooster.core.root.RootNineStepExecutor
import com.thapp.gamebooster.core.root.RootNodeDriver
import com.thapp.gamebooster.privileged.command.CommandValidator
import com.thapp.gamebooster.privileged.command.NodePath
import com.thapp.gamebooster.privileged.command.SystemCommand

private const val SUBSYS_IO = 2
private const val SUBSYS_MEM = 4
private const val SUBSYS_FREEZER = 6
private const val SUBSYS_NET = 9
private const val SUBSYS_KERNEL = 14
private const val ROOT_SYS_TIMEOUT_MS = 5_000L

private data class RootDaemonSysctlSpec(
    val subsystemId: Int,
    val method: String,
    val daemonPayload: String,
    val afterLabel: String,
    val sysctlPairs: List<Pair<String, String>>,
)

private data class BlockQueueRequest(
    val relPath: String,
    val target: String,
    val checkToken: Boolean,
    val method: String,
)

private val SIMPLE_SYSCTL_DAEMON_SPECS: Map<OperationId, RootDaemonSysctlSpec> = mapOf(
    OperationId.AJUSTAR_VM_VFS_CACHE_PRESSURE_A_50 to RootDaemonSysctlSpec(
        SUBSYS_MEM,
        "vm.vfs_cache_pressure",
        "vfs_cache_pressure=50",
        "50",
        listOf("/proc/sys/vm/vfs_cache_pressure" to "50"),
    ),
    OperationId.AJUSTAR_VM_DIRTY_RATIO_15_Y_BACKGROUND_RATIO_5 to RootDaemonSysctlSpec(
        SUBSYS_MEM,
        "vm dirty ratios",
        "dirty_ratio=15;dirty_background_ratio=5",
        "15 / 5",
        listOf(
            "/proc/sys/vm/dirty_ratio" to "15",
            "/proc/sys/vm/dirty_background_ratio" to "5",
        ),
    ),
    OperationId.ACTIVAR_TCP_LOW_LATENCY_TCP_LOW_LATENCY_1 to RootDaemonSysctlSpec(
        SUBSYS_NET,
        "tcp_low_latency",
        "tcp_low_latency=1",
        "1",
        listOf("/proc/sys/net/ipv4/tcp_low_latency" to "1"),
    ),
    OperationId.ACTIVAR_TCP_FAST_OPEN_TCP_FASTOPEN_3 to RootDaemonSysctlSpec(
        SUBSYS_NET,
        "tcp_fastopen",
        "tcp_fastopen=3",
        "3",
        listOf("/proc/sys/net/ipv4/tcp_fastopen" to "3"),
    ),
    OperationId.ACTIVAR_TCP_TIMESTAMPS_PRECISOS to RootDaemonSysctlSpec(
        SUBSYS_NET,
        "tcp_timestamps",
        "tcp_timestamps=1",
        "1",
        listOf("/proc/sys/net/ipv4/tcp_timestamps" to "1"),
    ),
    OperationId.ACTIVAR_TCP_SACK_Y_DSACK to RootDaemonSysctlSpec(
        SUBSYS_NET,
        "tcp_sack / dsack",
        "tcp_sack=1;tcp_dsack=1",
        "sack=1, dsack=1",
        listOf(
            "/proc/sys/net/ipv4/tcp_sack" to "1",
            "/proc/sys/net/ipv4/tcp_dsack" to "1",
        ),
    ),
    OperationId.REDUCIR_BUFFER_BLOAT_TCP_TCP_NOTSENT_LOWAT_16KB to RootDaemonSysctlSpec(
        SUBSYS_NET,
        "tcp_notsent_lowat",
        "tcp_notsent_lowat=16384",
        "16384",
        listOf("/proc/sys/net/ipv4/tcp_notsent_lowat" to "16384"),
    ),
    OperationId.SILENCIAR_LOGS_VERBOSOS_DEL_KERNEL_PRINTK to RootDaemonSysctlSpec(
        SUBSYS_KERNEL,
        "kernel.printk",
        "printk=3 4 1 3",
        "3 4 1 3",
        listOf("/proc/sys/kernel/printk" to "3 4 1 3"),
    ),
    OperationId.CONFIGURAR_KERNEL_PANIC_5_PARA_AUTO_REINICIO_SEGURO to RootDaemonSysctlSpec(
        SUBSYS_KERNEL,
        "kernel.panic",
        "panic=5",
        "5",
        listOf("/proc/sys/kernel/panic" to "5"),
    ),
)

internal suspend fun ExtendedRootOps.executeExtendedRootSystemOp(
    op: OperationId,
    pkg: String,
    value: String?,
    driver: RootNodeDriver,
    executor: RootNineStepExecutor,
): OperationReport? {
    SIMPLE_SYSCTL_DAEMON_SPECS[op]?.let { spec ->
        return tryDaemon(spec.subsystemId, spec.method, spec.daemonPayload, "sysctl", spec.afterLabel)
            ?: applySysctls(spec.method, spec.sysctlPairs, driver, executor)
    }
    return when (op) {
        OperationId.FREEZE_SELECTED_APPS -> applyCgroupFreezeRoot(value, pkg, driver)
        OperationId.CAMBIAR_ALGORITMO_ZRAM_A_LZ4_BAJA_LATENCIA -> applyZramLz4(driver, executor)
        OperationId.AJUSTAR_VM_SWAPPINESS_A_100_OPTIMIZADO_ZRAM -> applyVmSwappiness(value, driver, executor)
        OperationId.LIBERAR_PAGECACHE_LIMPIA_DROP_CACHES_1 ->
            tryDaemon(SUBSYS_MEM, "vm.drop_caches", "drop_caches=1", "pagecache", "1 (dropped)")
                ?: unsupported("vm.drop_caches", context.getString(R.string.phase6_reason_node_incompatible))
        OperationId.ALGORITMO_DE_CONGESTION_TCP_A_BBR_CUBIC -> applyTcpCongestion(value, driver, executor)
        OperationId.NETWORK_PROFILE -> applyNetworkProfileRoot(pkg, value, driver, executor)
        else -> executeBlockQueueOp(op, value, driver, executor)
    }
}

private suspend fun ExtendedRootOps.executeBlockQueueOp(
    op: OperationId,
    value: String?,
    driver: RootNodeDriver,
    executor: RootNineStepExecutor,
): OperationReport? = when (op) {
    OperationId.CAMBIAR_PLANIFICADOR_I_O_A_MQ_DEADLINE ->
        applyBlockOp(
            "queue/scheduler",
            value?.takeIf { it in setOf("mq-deadline", "kyber", "none") } ?: "mq-deadline",
            checkToken = true,
            method = "block/scheduler",
            driver = driver,
            executor = executor,
        )
    OperationId.OPTIMIZAR_READ_AHEAD_KB_A_512_KB ->
        applyBlockOp(
            "queue/read_ahead_kb",
            value?.takeIf { it in setOf("256", "512", "1024") } ?: "512",
            checkToken = false,
            method = "block/read_ahead_kb",
            driver = driver,
            executor = executor,
        )
    OperationId.AUMENTAR_COLA_DE_PETICIONES_I_O_NR_REQUESTS_256 ->
        applyBlockOp("queue/nr_requests", "256", false, "block/nr_requests", driver, executor)
    OperationId.DESACTIVAR_ESTADISTICAS_I_O_DE_DISCO_IOSTATS_0 ->
        applyBlockOp("queue/iostats", "0", false, "block/iostats", driver, executor)
    else -> null
}

private suspend fun ExtendedRootOps.applyVmSwappiness(
    value: String?,
    driver: RootNodeDriver,
    executor: RootNineStepExecutor,
): OperationReport {
    val target = value?.takeIf { it in setOf("20", "60", "100") } ?: "100"
    return tryDaemon(SUBSYS_MEM, "vm.swappiness", "swappiness=$target", "sysctl", target)
        ?: applySysctls("vm.swappiness", listOf("/proc/sys/vm/swappiness" to target), driver, executor)
}

private suspend fun ExtendedRootOps.applyTcpCongestion(
    value: String?,
    driver: RootNodeDriver,
    executor: RootNineStepExecutor,
): OperationReport {
    val target = value?.takeIf { it in setOf("bbr", "cubic") } ?: "bbr"
    return tryDaemon(SUBSYS_NET, "tcp_congestion_control", "tcp_congestion=$target", "tcp", target)
        ?: applySysctls(
            "tcp_congestion_control",
            listOf("/proc/sys/net/ipv4/tcp_congestion_control" to target),
            driver,
            executor,
        )
}

@Suppress("LongParameterList")
private suspend fun ExtendedRootOps.applyBlockOp(
    relPath: String,
    target: String,
    checkToken: Boolean,
    method: String,
    driver: RootNodeDriver,
    executor: RootNineStepExecutor,
): OperationReport {
    val key = relPath.substringAfter('/')
    return tryDaemon(SUBSYS_IO, method, "$key=$target", key, target)
        ?: applyBlockQueueTuning(BlockQueueRequest(relPath, target, checkToken, method), driver, executor)
}

private suspend fun ExtendedRootOps.applyZramLz4(
    driver: RootNodeDriver,
    executor: RootNineStepExecutor,
): OperationReport {
    val node = "/sys/block/zram0/comp_algorithm"
    val raw = if (driver.exists(node)) {
        rootEngine.execute(SystemCommand.ReadNode(NodePath.of(node)), ROOT_SYS_TIMEOUT_MS).stdout.trim()
    } else {
        null
    }
    return when {
        raw == null || !raw.contains("lz4") ->
            unsupported("zram0/comp_algorithm", context.getString(R.string.phase6_reason_node_incompatible))
        raw.contains("[lz4]") -> OperationReport(
            action = "zram0/comp_algorithm",
            method = node,
            authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
            compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
            execution = OperationReport.ExecutionOutcome.NOT_EXECUTED,
            verification = VerificationStatus.VERIFIED,
            previousState = "lz4",
            newState = "lz4",
            reversible = false,
            restoration = null,
            error = null,
        )
        else -> executor.executeTransaction(
            "R104 ZRAM LZ4",
            node,
            listOf(NodeMutationRequest(node, "lz4", TuningSpec.zramAlgorithms)),
        ).report
    }
}

private suspend fun ExtendedRootOps.applySysctls(
    method: String,
    pairs: List<Pair<String, String>>,
    driver: RootNodeDriver,
    executor: RootNineStepExecutor,
): OperationReport {
    val requests = pairs.mapNotNull { (path, target) ->
        if (driver.exists(path)) NodeMutationRequest(path, target) else null
    }
    return if (requests.isEmpty()) {
        unsupported(method, context.getString(R.string.phase6_reason_node_incompatible))
    } else {
        executor.executeTransaction(method, method, requests).report
    }
}

private suspend fun ExtendedRootOps.applyBlockQueueTuning(
    req: BlockQueueRequest,
    driver: RootNodeDriver,
    executor: RootNineStepExecutor,
): OperationReport {
    val devices = listOf("mmcblk0", "mmcblk1", "sda", "sdb", "sdc", "nvme0n1")
    val requests = mutableListOf<NodeMutationRequest>()
    for (dev in devices) {
        val node = "/sys/block/$dev/${req.relPath}"
        val supported = driver.exists(node) && (
            !req.checkToken || Regex("(^|\\s)\\[?${Regex.escape(req.target)}]?(\\s|$)").containsMatchIn(
                rootEngine.execute(SystemCommand.ReadNode(NodePath.of(node)), ROOT_SYS_TIMEOUT_MS).stdout,
            )
            )
        if (supported) requests += NodeMutationRequest(node, req.target)
    }
    return if (requests.isEmpty()) {
        unsupported(req.method, context.getString(R.string.phase6_reason_node_incompatible))
    } else {
        executor.executeTransaction(req.method, req.method, requests).report
    }
}

private suspend fun ExtendedRootOps.applyCgroupFreezeRoot(
    value: String?,
    gamePkg: String,
    driver: RootNodeDriver,
): OperationReport? {
    val parts = value?.split(':', limit = 2)
    val action = parts?.getOrNull(0)
    val targetPkg = parts?.getOrNull(1).orEmpty()
    val invalid = parts?.size != 2 || action !in setOf("add", "remove")
    val blocked = !CommandValidator.validatePackageNotOwn(targetPkg, context.packageName) ||
        targetPkg == gamePkg || (action == "add" && neverOptimize.isExempt(targetPkg))
    val uid = if (!invalid && !blocked) {
        runCatching { context.packageManager.getApplicationInfo(targetPkg, 0).uid }.getOrNull()
    } else {
        null
    }
    val pid = if (uid != null) driver.pidOf(targetPkg) else null
    return when {
        invalid -> null
        blocked ->
            failed("CgroupFreezerDaemon", context.getString(R.string.session_message_select_a_valid_package_2))
        uid == null || pid == null -> null
        else -> {
            val frozen = if (action == "add") "1" else "0"
            tryDaemon(
                subsystemId = SUBSYS_FREEZER,
                method = "CgroupFreezerDaemon",
                payload = "pkg=$targetPkg;pid=$pid;uid=$uid;frozen=$frozen",
                beforeLabel = "$targetPkg (pid=$pid)",
                afterLabel = if (frozen == "1") "$targetPkg frozen" else "$targetPkg thawed",
            )
        }
    }
}

private suspend fun ExtendedRootOps.applyNetworkProfileRoot(
    pkg: String,
    value: String?,
    driver: RootNodeDriver,
    executor: RootNineStepExecutor,
): OperationReport {
    val competitive = value != "equilibrado"
    val uid = if (pkg.contains('.')) {
        runCatching { context.packageManager.getApplicationInfo(pkg, 0).uid }.getOrNull()
    } else {
        null
    }
    val payload = if (competitive) {
        "${uid?.let { "qos_uid=$it;" }.orEmpty()}tcp_low_latency=1;tcp_fastopen=3;tcp_notsent_lowat=16384"
    } else {
        "tcp_low_latency=1;tcp_timestamps=1;tcp_sack=1;tcp_dsack=1"
    }
    val daemonReport = tryDaemon(
        subsystemId = SUBSYS_NET,
        method = "NetworkProfile",
        payload = payload,
        beforeLabel = "network sysctl",
        afterLabel = if (competitive) "competitivo" else "equilibrado",
    )
    val fallbackPairs = if (competitive) {
        listOf(
            "/proc/sys/net/ipv4/tcp_low_latency" to "1",
            "/proc/sys/net/ipv4/tcp_fastopen" to "3",
            "/proc/sys/net/ipv4/tcp_notsent_lowat" to "16384",
        )
    } else {
        listOf(
            "/proc/sys/net/ipv4/tcp_low_latency" to "1",
            "/proc/sys/net/ipv4/tcp_timestamps" to "1",
            "/proc/sys/net/ipv4/tcp_sack" to "1",
            "/proc/sys/net/ipv4/tcp_dsack" to "1",
        )
    }
    return daemonReport ?: applySysctls("NetworkProfile", fallbackPairs, driver, executor)
}
