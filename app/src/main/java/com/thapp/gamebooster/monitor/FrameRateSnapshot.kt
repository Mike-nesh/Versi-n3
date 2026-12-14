package com.thapp.gamebooster.monitor

data class FrameRateSnapshot(
    val framesPerSecond: Double,
    val averageFrameTimeMillis: Double,
    val minimumFrameTimeMillis: Long,
    val maximumFrameTimeMillis: Long,
    val sampleCount: Int,
    val capturedAtMillis: Long,
) {
    val isReliable: Boolean
        get() = sampleCount >= MIN_RELIABLE_SAMPLES

    private companion object {
        const val MIN_RELIABLE_SAMPLES = 30
    }
}
