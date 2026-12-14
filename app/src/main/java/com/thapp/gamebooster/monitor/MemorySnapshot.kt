package com.thapp.gamebooster.monitor

data class MemorySnapshot(
    val totalBytes: Long,
    val availableBytes: Long,
    val isLowMemory: Boolean,
) {
    val usedBytes: Long
        get() = (totalBytes - availableBytes).coerceAtLeast(0L)

    val usedPercent: Int
        get() = if (totalBytes > 0L) {
            ((usedBytes.toDouble() / totalBytes.toDouble()) * 100.0)
                .toInt()
                .coerceIn(0, 100)
        } else 0
}
