package com.thapp.gamebooster.domain.models.compat

data class CpuPolicy(
    val path: String,
    val relatedCpus: List<Int>?,
    val minimumKhz: Long?,
    val maximumKhz: Long?,
    val currentKhz: Long?,
    val availableKhz: List<Long>?,
    val governor: String?,
    val availableGovernors: List<String>?,
)
