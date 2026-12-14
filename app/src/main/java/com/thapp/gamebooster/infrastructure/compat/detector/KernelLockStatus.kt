package com.thapp.gamebooster.infrastructure.compat.detector

data class KernelLockStatus(
    val selinuxMode: SelinuxMode,
    val cpuFreqLockedByOem: Boolean?,
    val zramWriteRestricted: Boolean?,
    val summary: String,
)
