package com.thapp.gamebooster.compat.report

import android.content.Context
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import com.thapp.gamebooster.domain.models.compat.NodePresence

class HardwareTopologyFormatter(private val context: Context) {
    private val unknown: String get() = context.getString(R.string.topology_unknown)
    private fun values(values: List<*>?): String = values?.joinToString()?.ifEmpty { unknown } ?: unknown

    fun format(profile: DeviceProfile): String = buildString {
        profile.platformCapabilities?.let { appendLine(PlatformCapabilityFormatter(context).format(it)) }
        appendLine(context.getString(R.string.topology_gpu_driver, orUnknown(context, profile.gpuDriver)))
        val topology = profile.hardwareTopology ?: run { append(unknown); return@buildString }
        appendLine(context.getString(R.string.topology_cpu_ids, values(topology.presentCpus), values(topology
            .onlineCpus)))
        appendLine(context.getString(R.string.topology_policy_note))
        if (topology.cpuPolicies.isNullOrEmpty()) appendLine(unknown)
        topology.cpuPolicies.orEmpty().forEach { policy ->
            appendLine(context.getString(R.string.topology_policy, policy.path, values(policy.relatedCpus)))
            appendLine(context.getString(R.string.topology_cpu_frequencies,
                orUnknown(context, policy.minimumKhz), orUnknown(context, policy.maximumKhz), orUnknown(context,
                    policy.currentKhz)))
            appendLine(context.getString(R.string.topology_available_khz, values(policy.availableKhz)))
            appendLine(context.getString(R.string.topology_governors, orUnknown(context, policy.governor), values(policy
                .availableGovernors)))
        }
        if (topology.gpuDomains.isNullOrEmpty()) appendLine(context.getString(R.string.topology_gpu_unverified))
        topology.gpuDomains.orEmpty().forEach { gpu ->
            appendLine(gpu.path)
            appendLine(context.getString(R.string.topology_gpu_frequencies,
                orUnknown(context, gpu.minimumHz), orUnknown(context, gpu.maximumHz), orUnknown(context,
                    gpu.currentHz)))
            appendLine(context.getString(R.string.topology_available_hz, values(gpu.availableHz)))
            appendLine(context.getString(R.string.topology_governors, orUnknown(context, gpu.governor), values(gpu
                .availableGovernors)))
        }
        topology.nodePresence.forEach { (path, presence) ->
            val label = when (presence) {
                NodePresence.PRESENT -> R.string.topology_present
                NodePresence.ABSENT -> R.string.topology_absent
                NodePresence.UNKNOWN -> R.string.topology_unknown
            }
            appendLine(context.getString(R.string.topology_node, path, context.getString(label)))
        }
    }.trim()
}
