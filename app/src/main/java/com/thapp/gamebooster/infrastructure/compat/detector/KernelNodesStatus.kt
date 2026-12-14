package com.thapp.gamebooster.infrastructure.compat.detector

data class KernelNodesStatus(
    val hasCpuFreqGovernorNode: Boolean,
    val hasZramNode: Boolean,
    val hasBlockSchedulerNode: Boolean,
    val hasThermalZonesNode: Boolean,
    val readableWithoutPrivilege: Boolean,
)
