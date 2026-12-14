package com.thapp.gamebooster.engines.session

object SessionSafetyPolicy {
    fun batteryUnsafe(percent: Int?): Boolean = percent == null || percent !in 16..100
    fun thermalUnsafe(status: Int?): Boolean = status == null || status !in 0..2
}
