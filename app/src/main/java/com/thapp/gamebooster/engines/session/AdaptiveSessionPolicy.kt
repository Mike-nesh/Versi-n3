package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.domain.models.ThermalFrameSample
import com.thapp.gamebooster.domain.policies.ThermalThrottlePolicy

object AdaptiveSessionPolicy {
    data class Reading(
        val pkg: String,
        val fps: Double,
        val meanMillis: Double,
        val worstMillis: Double,
        val at: Long,
        val revision: Long = 0L,
    )

    fun nextCap(
        mode: String,
        pkg: String,
        current: Int,
        thermal: Int?,
        sample: Reading?,
        now: Long,
    ): Int = ThermalThrottlePolicy.nextCap(
        mode = mode,
        packageName = pkg,
        currentCap = current,
        thermalStatus = thermal,
        sample = sample?.let {
            ThermalFrameSample(it.pkg, it.fps, it.meanMillis, it.worstMillis, it.at, it.revision)
        },
        nowMillis = now,
    )
}
