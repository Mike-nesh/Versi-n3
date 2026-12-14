package com.thapp.gamebooster.core.time

import android.os.SystemClock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

enum class ClockTrustSource {
    NTP_ANCHORED,
    SYSTEM_UNVERIFIED,
}

data class TrustedTimeReading(
    val timeMillis: Long,
    val elapsedRealtimeMillis: Long,
    val source: ClockTrustSource,
    val systemClockDriftMillis: Long,
    val isClockTampered: Boolean,
) {
    val isTrusted: Boolean
        get() = source == ClockTrustSource.NTP_ANCHORED && !isClockTampered
}

@Singleton
class TrustedClock @Inject constructor(
    private val ntpClient: NtpClient,
    private val anchor: ElapsedRealtimeAnchor,
) {

    suspend fun synchronizeTrustedClock(): NtpSyncResult {
        val result = ntpClient.requestTime()
        if (result is NtpSyncResult.Success) {
            anchor.anchorFromNtp(result.sample)
        }
        return result
    }

    fun readNow(): TrustedTimeReading {
        val elapsedNow = SystemClock.elapsedRealtime()
        val systemNow = System.currentTimeMillis()
        val anchoredNow = anchor.nowTrustedMillis(elapsedNow)

        return if (anchoredNow != null) {
            val drift = systemNow - anchoredNow
            val tampered = abs(drift) > MAX_ALLOWED_DRIFT_MILLIS
            TrustedTimeReading(
                timeMillis = anchoredNow,
                elapsedRealtimeMillis = elapsedNow,
                source = ClockTrustSource.NTP_ANCHORED,
                systemClockDriftMillis = drift,
                isClockTampered = tampered,
            )
        } else {
            TrustedTimeReading(
                timeMillis = systemNow,
                elapsedRealtimeMillis = elapsedNow,
                source = ClockTrustSource.SYSTEM_UNVERIFIED,
                systemClockDriftMillis = 0L,
                isClockTampered = false,
            )
        }
    }

    suspend fun nowTrustedOrSync(): TrustedTimeReading {
        val current = readNow()
        if (current.source == ClockTrustSource.NTP_ANCHORED) {
            return current
        }
        synchronizeTrustedClock()
        return readNow()
    }

    fun isSynchronized(): Boolean = anchor.getSnapshot() != null

    companion object {
        const val MAX_ALLOWED_DRIFT_MILLIS = 5 * 60 * 1000L
    }
}
