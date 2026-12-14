package com.thapp.gamebooster.infrastructure.telemetry

import android.app.ActivityManager
import android.content.Context
import com.thapp.gamebooster.monitor.MemorySnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MemorySnapshotReader @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun readMemorySnapshot(): MemorySnapshot? {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return null
        return runCatching {
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            if (info.totalMem <= 0L || info.availMem !in 0L..info.totalMem) return null
            MemorySnapshot(info.totalMem, info.availMem, info.lowMemory)
        }.getOrNull()
    }
}
