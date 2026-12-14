package com.thapp.gamebooster.infrastructure.compat.detector

import com.thapp.gamebooster.compat.detector.TopologySource
import com.thapp.gamebooster.domain.policies.topology.TopologyParser
import com.thapp.gamebooster.compat.detector.LocalTopologySource
import com.thapp.gamebooster.domain.models.compat.CpuPolicy
import com.thapp.gamebooster.domain.models.compat.GpuFrequencyDomain
import com.thapp.gamebooster.domain.models.compat.HardwareTopology
import javax.inject.Inject

class HardwareTopologyDetector(private val source: TopologySource) {
    @Inject constructor(source: LocalTopologySource) : this(source as TopologySource)

    fun detect(nowMillis: Long = System.currentTimeMillis()): HardwareTopology {
        val policies = source.children(CPUFREQ)?.filter { it.matches(Regex("policy\\d+")) }
            ?.sortedBy { it.removePrefix("policy").toIntOrNull() ?: Int.MAX_VALUE }
            ?.map { readPolicy("$CPUFREQ/$it") }
        val gpuPaths = source.children(DEVFREQ)?.filter { name ->
            name.matches(Regex("[A-Za-z0-9_.:+,-]+")) &&
                (name.contains("gpu", true) || name.contains("mali", true) || name.contains("kgsl", true))
        }?.map { "$DEVFREQ/$it" }
        val fallbackPaths = listOf("$KGSL/kgsl-3d0/devfreq", KERNEL_GPU).filter { path ->
            source.presence("$path/cur_freq") == com.thapp.gamebooster.domain.models.compat.NodePresence.PRESENT ||
                source.presence("$path/governor") == com.thapp.gamebooster.domain.models.compat.NodePresence.PRESENT
        }.filterNot { it.contains("kgsl") && gpuPaths.orEmpty().any { path -> path.contains("kgsl") } }
        val domains = (gpuPaths.orEmpty() + fallbackPaths).distinct()
        return HardwareTopology(
            presentCpus = TopologyParser.cpus(source.read("$CPU/present")),
            onlineCpus = TopologyParser.cpus(source.read("$CPU/online")),
            cpuPolicies = policies,
            gpuDomains = if (gpuPaths == null && domains.isEmpty()) null else domains.map(::readGpu),
            nodePresence = listOf(KGSL, DEVFREQ, KERNEL_GPU).associateWith(source::presence),
            collectedAtMillis = nowMillis,
        )
    }

    private fun readPolicy(path: String) = CpuPolicy(
        path = path,
        relatedCpus = TopologyParser.cpus(source.read("$path/related_cpus")),
        minimumKhz = TopologyParser.frequency(source.read("$path/cpuinfo_min_freq")),
        maximumKhz = TopologyParser.frequency(source.read("$path/cpuinfo_max_freq")),
        currentKhz = TopologyParser.frequency(source.read("$path/scaling_cur_freq")),
        availableKhz = TopologyParser.frequencies(source.read("$path/scaling_available_frequencies")),
        governor = source.read("$path/scaling_governor")?.takeIf { it.isNotBlank() },
        availableGovernors = TopologyParser.splitTopologyWords(source.read("$path/scaling_available_governors")),
    )

    private fun readGpu(path: String) = GpuFrequencyDomain(
        path = path,
        currentHz = TopologyParser.frequency(source.read("$path/cur_freq")),
        minimumHz = TopologyParser.frequency(source.read("$path/min_freq")),
        maximumHz = TopologyParser.frequency(source.read("$path/max_freq")),
        availableHz = TopologyParser.frequencies(source.read("$path/available_frequencies")),
        governor = source.read("$path/governor")?.takeIf { it.isNotBlank() },
        availableGovernors = TopologyParser.splitTopologyWords(source.read("$path/available_governors")),
    )

    companion object {
        const val CPU = "/sys/devices/system/cpu"
        const val CPUFREQ = "$CPU/cpufreq"
        const val KGSL = "/sys/class/kgsl"
        const val DEVFREQ = "/sys/class/devfreq"
        const val KERNEL_GPU = "/sys/kernel/gpu"
    }
}
