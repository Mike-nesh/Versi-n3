package com.thapp.gamebooster.domain.models.compat

data class HardwareTopology(
    val presentCpus: List<Int>?,
    val onlineCpus: List<Int>?,
    val cpuPolicies: List<CpuPolicy>?,
    val gpuDomains: List<GpuFrequencyDomain>?,
    val nodePresence: Map<String, NodePresence>,
    val collectedAtMillis: Long,
)
