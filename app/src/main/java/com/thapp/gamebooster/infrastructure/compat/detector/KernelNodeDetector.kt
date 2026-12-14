package com.thapp.gamebooster.infrastructure.compat.detector

import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KernelNodeDetector @Inject constructor() {

    fun detect(): KernelNodesStatus {
        val cpuGovernorFile = File("/sys/devices/system/cpu/cpu0/cpufreq/scaling_governor")
        val zramDir = File("/sys/block/zram0")
        val sdaScheduler = File("/sys/block/sda/queue/scheduler")
        val mmcScheduler = File("/sys/block/mmcblk0/queue/scheduler")
        val nvmeScheduler = File("/sys/block/nvme0n1/queue/scheduler")
        val thermalDir = File("/sys/class/thermal/thermal_zone0")

        val cpuExists = try { cpuGovernorFile.exists() } catch (_: Exception) { false }
        val zramExists = try { zramDir.exists() } catch (_: Exception) { false }
        val schedulerExists = try {
            sdaScheduler.exists() || mmcScheduler.exists() || nvmeScheduler.exists()
        } catch (_: Exception) { false }
        val thermalExists = try { thermalDir.exists() } catch (_: Exception) { false }

        val readableNormal = try {
            cpuGovernorFile.canRead() || thermalDir.canRead()
        } catch (_: Exception) { false }

        return KernelNodesStatus(
            hasCpuFreqGovernorNode = cpuExists,
            hasZramNode = zramExists,
            hasBlockSchedulerNode = schedulerExists,
            hasThermalZonesNode = thermalExists,
            readableWithoutPrivilege = readableNormal,
        )
    }
}
