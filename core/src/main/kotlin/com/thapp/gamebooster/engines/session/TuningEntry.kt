package com.thapp.gamebooster.engines.session

data class TuningEntry(
    val key: String,
    val before: String,
    val requested: String,
    val boot: Int,
    val ownerActionNumber: Int? = null,
)
