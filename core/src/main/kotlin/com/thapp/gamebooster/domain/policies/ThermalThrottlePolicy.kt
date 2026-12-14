package com.thapp.gamebooster.domain.policies

import com.thapp.gamebooster.domain.models.ThermalFrameSample

object ThermalThrottlePolicy {
    private val supportedCaps = listOf(30, 45, 60, 90, 120)

    fun nextCap(
        mode: String,
        packageName: String,
        currentCap: Int,
        thermalStatus: Int?,
        sample: ThermalFrameSample?,
        nowMillis: Long,
    ): Int {
        if (thermalStatus == null || thermalStatus >= 3) return currentCap
        if (thermalStatus >= 2) {
            return supportedCaps.lastOrNull { it < currentCap && it <= 45 } ?: currentCap
        }
        if (mode == "thermal") return currentCap
        if (sample == null || sample.packageName != packageName ||
            nowMillis - sample.measuredAtMillis !in 0L..4000L ||
            !sample.framesPerSecond.isFinite() || sample.framesPerSecond <= 0 ||
            !sample.meanFrameMillis.isFinite() || sample.meanFrameMillis <= 0
        ) return currentCap
        val missesTarget = sample.framesPerSecond < currentCap * 0.85
        val unstable = mode == "stability" && sample.worstFrameMillis.isFinite() &&
            sample.worstFrameMillis > sample.meanFrameMillis * 3
        if (!missesTarget && !unstable) return currentCap
        val measuredLimit = if (missesTarget) sample.framesPerSecond.toInt() else currentCap - 1
        return supportedCaps.lastOrNull { it < currentCap && it <= measuredLimit } ?: currentCap
    }
}
