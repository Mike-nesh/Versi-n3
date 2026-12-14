package com.thapp.gamebooster.session.detection

import com.thapp.gamebooster.R

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UsageStatsReader @Inject constructor(@ApplicationContext private val context: Context) {
    private val tracker = VisibleActivityTracker()
    private var lastQueryMillis = 0L
    private var lastElapsedMillis = 0L
    private data class EventKey(val time: Long, val kind: Int, val pkg: String?, val component: String?)
    private var boundaryCounts = emptyMap<EventKey, Int>()

    @Synchronized fun isPackageVisible(pkg: String): Boolean = tracker.isVisible(pkg)
    @Synchronized fun hasAmbiguousVisibility(pkg: String): Boolean = tracker.hasAmbiguousVisibility(pkg)

    fun hasUsageAccess(): Boolean = context.hasUsageAccess()

    private fun reset() {
        tracker.clear()
        lastQueryMillis = 0L
        lastElapsedMillis = 0L
        boundaryCounts = emptyMap()
    }

    @Synchronized fun readForegroundPackage(
        nowMillis: Long = System.currentTimeMillis(),
        lookbackMillis: Long = DEFAULT_LOOKBACK_MILLIS,
    ): ForegroundAppResult {
        if (!hasUsageAccess()) {
            reset()
            return ForegroundAppResult.UsageAccessNotGranted
        }
        val manager = context.getSystemService(UsageStatsManager::class.java) ?: run {
            reset()
            return ForegroundAppResult.Unavailable(context.getString(R.string
                .detection_message_usagestatsmanager_is_unavailable_16))
        }
        val elapsed = SystemClock.elapsedRealtime()
        val bootStart = (nowMillis - elapsed).coerceAtLeast(0L)
        val clockStable = lastElapsedMillis > 0L && elapsed >= lastElapsedMillis &&
            kotlin.math.abs((nowMillis - lastQueryMillis) - (elapsed - lastElapsedMillis)) <= 5000L
        val incremental = clockStable && lastQueryMillis in bootStart..nowMillis &&
            nowMillis - lastQueryMillis < lookbackMillis
        if (!incremental) reset()
        val start = if (incremental) maxOf(bootStart, lastQueryMillis - 1L)
            else maxOf(bootStart, nowMillis - lookbackMillis.coerceAtLeast(1L))
        val events = try { manager.queryEvents(start, nowMillis) } catch (error: Exception) {
            reset()
            return ForegroundAppResult.Unavailable(error.message ?: context.getString(R.string
                .detection_message_could_not_read_activity_17))
        }
        if (events == null) {
            reset()
            return ForegroundAppResult.Unavailable(context.getString(R.string
                .detection_message_the_system_returned_no_usage_events_18))
        }
        val seenThisQuery = mutableMapOf<EventKey, Int>()
        val nextBoundary = mutableMapOf<EventKey, Int>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val key = EventKey(event.timeStamp, event.eventType, event.packageName, event.className)

            if (key in boundaryCounts || event.timeStamp >= nowMillis - 1L) {
                val occurrence = (seenThisQuery[key] ?: 0) + 1
                seenThisQuery[key] = occurrence
                if (event.timeStamp >= nowMillis - 1L) nextBoundary[key] = occurrence
                if (incremental && occurrence <= (boundaryCounts[key] ?: 0)) continue
            }
            when (event.eventType) {
                UsageEvents.Event.DEVICE_SHUTDOWN,
                UsageEvents.Event.DEVICE_STARTUP,
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> tracker.clear()
                UsageEvents.Event.ACTIVITY_RESUMED,
                UsageEvents.Event.ACTIVITY_PAUSED,
                UsageEvents.Event.ACTIVITY_STOPPED -> {
                    val pkg = event.packageName ?: continue
                    val component = "$pkg/${event.className ?: "?"}"
                    when (event.eventType) {
                        UsageEvents.Event.ACTIVITY_RESUMED -> tracker.resumed(pkg, component, event.timeStamp)
                        UsageEvents.Event.ACTIVITY_PAUSED -> tracker.paused(component)
                        UsageEvents.Event.ACTIVITY_STOPPED -> tracker.stopped(component)
                    }
                }
            }
        }
        boundaryCounts = nextBoundary
        lastQueryMillis = nowMillis
        lastElapsedMillis = elapsed
        val foreground = tracker.foreground()
        return foreground?.let { ForegroundAppResult.Found(it.first, it.second) }
            ?: ForegroundAppResult.NoRecentApp(context.getString(R.string
                .detection_message_could_not_confirm_the_foreground_app_events_are_missing_20))
    }

    sealed interface ForegroundAppResult {
        data class Found(val packageName: String, val lastTimeUsedMillis: Long) : ForegroundAppResult
        data object UsageAccessNotGranted : ForegroundAppResult
        data class NoRecentApp(val reason: String) : ForegroundAppResult
        data class Unavailable(val reason: String) : ForegroundAppResult
    }

    private companion object { const val DEFAULT_LOOKBACK_MILLIS = 12 * 60 * 60 * 1000L }
}

internal fun Context.hasUsageAccess(): Boolean {
    val manager = getSystemService(AppOpsManager::class.java) ?: return false
    val mode = manager.checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS,
        Process.myUid(),
        packageName,
    )
    return mode == AppOpsManager.MODE_ALLOWED
}
