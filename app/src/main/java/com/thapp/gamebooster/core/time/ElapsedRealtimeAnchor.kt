package com.thapp.gamebooster.core.time

import android.os.SystemClock
import javax.inject.Inject
import javax.inject.Singleton

data class TimeAnchorSnapshot(
    val baseNetworkTimeMillis: Long,
    val baseElapsedRealtimeMillis: Long,
    val serverHost: String,
) {
    fun computeCurrentTimeMillis(
        currentElapsedRealtimeMillis: Long = SystemClock.elapsedRealtime(),
    ): Long? {
        val delta = currentElapsedRealtimeMillis - baseElapsedRealtimeMillis

        if (delta < 0L) return null
        return baseNetworkTimeMillis + delta
    }
}

@Singleton
class ElapsedRealtimeAnchor @Inject constructor() {

    private val lock = Any()
    private var currentAnchor: TimeAnchorSnapshot? = null

    fun anchorFromNtp(sample: NtpSample): TimeAnchorSnapshot {
        val snapshot = TimeAnchorSnapshot(
            baseNetworkTimeMillis = sample.networkTimeMillis,
            baseElapsedRealtimeMillis = sample.elapsedRealtimeMillis,
            serverHost = sample.serverHost,
        )
        synchronized(lock) {
            currentAnchor = snapshot
        }
        return snapshot
    }

    fun updateManualAnchor(
        networkTimeMillis: Long,
        elapsedRealtimeMillis: Long,
        serverHost: String = "manual",
    ): TimeAnchorSnapshot {
        val snapshot = TimeAnchorSnapshot(
            baseNetworkTimeMillis = networkTimeMillis,
            baseElapsedRealtimeMillis = elapsedRealtimeMillis,
            serverHost = serverHost,
        )
        synchronized(lock) {
            currentAnchor = snapshot
        }
        return snapshot
    }

    fun nowTrustedMillis(
        currentElapsedRealtimeMillis: Long = SystemClock.elapsedRealtime(),
    ): Long? {
        val anchor = synchronized(lock) { currentAnchor } ?: return null
        return anchor.computeCurrentTimeMillis(currentElapsedRealtimeMillis)
    }

    fun getSnapshot(): TimeAnchorSnapshot? = synchronized(lock) { currentAnchor }

    fun clear() {
        synchronized(lock) {
            currentAnchor = null
        }
    }
}
