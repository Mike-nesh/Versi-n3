package com.thapp.gamebooster.domain.models.compat

data class GpuFrequencyDomain(
    val path: String,
    val currentHz: Long?,
    val minimumHz: Long?,
    val maximumHz: Long?,
    val availableHz: List<Long>?,
    val governor: String?,
    val availableGovernors: List<String>?,
)
