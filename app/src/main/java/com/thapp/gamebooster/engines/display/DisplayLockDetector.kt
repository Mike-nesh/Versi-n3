package com.thapp.gamebooster.engines.display

import com.thapp.gamebooster.R
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

enum class DisplayLockType {
    BATTERY_SAVER,
    THERMAL_THROTTLING,
    SETTINGS_PEAK_REFRESH_CAPPED,
    SETTINGS_MIN_REFRESH_FORCED,
    OEM_REFRESH_MODE_SETTING,
    CURRENT_BELOW_MAXIMUM,
}

enum class LockConfidence {
    CONFIRMED,
    PROBABLE,
    INFORMATIONAL,
}

data class DisplayLock(
    val type: DisplayLockType,
    val confidence: LockConfidence,
    val evidence: String,
)

data class DisplayLockReport(
    val locks: List<DisplayLock>,
    val checkedAtMillis: Long,
    val summary: String,
) {
    val hasBlockingLock: Boolean
        get() = locks.any { lock -> lock.confidence != LockConfidence.INFORMATIONAL }
}

@Singleton
class DisplayLockDetector @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun detect(info: RefreshRateInfo, nowMillis: Long = System.currentTimeMillis()): DisplayLockReport {
        val locks = buildList {
            detectBatterySaver(info)?.let { lock -> add(lock) }
            detectThermalThrottling(info)?.let { lock -> add(lock) }
            detectPeakRefreshCap(info)?.let { lock -> add(lock) }
            detectMinRefreshForced(info)?.let { lock -> add(lock) }
            addAll(detectOemRefreshSettings(info))
            detectCurrentBelowMaximum(info)?.let { lock -> add(lock) }
        }
        val summary = if (locks.isEmpty()) {
            context.getString(R.string.display_lock_none)
        } else {
            locks.joinToString("\n") { lock -> context.getString(R.string.display_lock_item, lock.evidence) }
        }
        return DisplayLockReport(locks, nowMillis, summary)
    }

    private fun detectBatterySaver(info: RefreshRateInfo): DisplayLock? {
        val powerManager = context.getSystemService(PowerManager::class.java) ?: return null
        val powerSaveEnabled = try { powerManager.isPowerSaveMode } catch (_: Exception) { false }
        if (!powerSaveEnabled) return null
        val limited = info.maxRefreshRateHz > REFERENCE_60_HZ + 1f &&
                info.currentRefreshRateHz <= REFERENCE_60_HZ + 1f
        return DisplayLock(
            type = DisplayLockType.BATTERY_SAVER,
            confidence = if (limited) LockConfidence.PROBABLE else LockConfidence.INFORMATIONAL,
            evidence = if (limited) {
                context.getString(R.string.display_lock_battery_limited, (info.currentRefreshRateHz).toString(),
                    (info.maxRefreshRateHz).toString())
            } else {
                context.getString(R.string.display_lock_battery_active)
            },
        )
    }

    private fun detectThermalThrottling(info: RefreshRateInfo): DisplayLock? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val powerManager = context.getSystemService(PowerManager::class.java) ?: return null
        val status = try { powerManager.currentThermalStatus } catch (_: Exception) { null } ?: return null
        if (status < PowerManager.THERMAL_STATUS_MODERATE) return null
        val limited = info.isRunningBelowMaximum
        return DisplayLock(
            type = DisplayLockType.THERMAL_THROTTLING,
            confidence = if (limited) LockConfidence.PROBABLE else LockConfidence.INFORMATIONAL,
            evidence = context.getString(R.string.display_lock_thermal, (status).toString()),
        )
    }

    private fun detectPeakRefreshCap(info: RefreshRateInfo): DisplayLock? {
        val peak = readSystemFloat(KEY_PEAK_REFRESH_RATE) ?: return null
        if (peak <= 0f) return null
        if (peak + RATE_TOLERANCE_HZ >= info.maxRefreshRateHz) return null
        return DisplayLock(
            type = DisplayLockType.SETTINGS_PEAK_REFRESH_CAPPED,
            confidence = LockConfidence.PROBABLE,
            evidence = context.getString(R.string.display_lock_peak, KEY_PEAK_REFRESH_RATE, (peak).toString(),
                (info.maxRefreshRateHz).toString()),
        )
    }

    private fun detectMinRefreshForced(info: RefreshRateInfo): DisplayLock? {
        val minimum = readSystemFloat(KEY_MIN_REFRESH_RATE) ?: return null
        if (minimum <= 0f) return null
        if (minimum <= info.minRefreshRateHz + RATE_TOLERANCE_HZ) return null
        return DisplayLock(
            type = DisplayLockType.SETTINGS_MIN_REFRESH_FORCED,
            confidence = LockConfidence.PROBABLE,
            evidence = context.getString(R.string.display_lock_minimum, KEY_MIN_REFRESH_RATE, (minimum)
                .toString(), (info.minRefreshRateHz).toString()),
        )
    }

    private fun detectOemRefreshSettings(info: RefreshRateInfo): List<DisplayLock> {
        return OEM_REFRESH_KEYS.mapNotNull { (key, vendor) ->
            val rawValue = readSystemString(key) ?: return@mapNotNull null
            DisplayLock(
                type = DisplayLockType.OEM_REFRESH_MODE_SETTING,
                confidence = LockConfidence.INFORMATIONAL,
                evidence = context.getString(R.string.display_lock_oem, vendor, key, rawValue, (info
                    .currentRefreshRateHz).toString(), (info.maxRefreshRateHz).toString()),
            )
        }
    }

    private fun detectCurrentBelowMaximum(info: RefreshRateInfo): DisplayLock? {
        if (!info.isRunningBelowMaximum) return null
        val variableNote = when (info.variableRefreshAssessment) {
            VariableRefreshAssessment.POSSIBLE ->
                context.getString(R.string.display_lock_variable)
            else -> context.getString(R.string.display_lock_adaptive)
        }
        return DisplayLock(
            type = DisplayLockType.CURRENT_BELOW_MAXIMUM,
            confidence = LockConfidence.INFORMATIONAL,
            evidence = context.getString(R.string.display_lock_below, (info.currentRefreshRateHz).toString(),
                (info.maxRefreshRateHz).toString(), variableNote),
        )
    }

    private fun readSystemString(key: String): String? {
        return try { Settings.System.getString(context.contentResolver, key) } catch (_: Exception) { null }
            ?.takeIf { value -> value.isNotBlank() }
    }

    private fun readSystemFloat(key: String): Float? {
        return readSystemString(key)?.toFloatOrNull()
    }

    private companion object {
        const val KEY_PEAK_REFRESH_RATE = "peak_refresh_rate"
        const val KEY_MIN_REFRESH_RATE = "min_refresh_rate"
        const val REFERENCE_60_HZ = 60f
        const val RATE_TOLERANCE_HZ = 1.0f

        val OEM_REFRESH_KEYS: List<Pair<String, String>> = listOf(
            "refresh_rate_mode" to "Samsung",
            "user_refresh_rate" to "Xiaomi/MIUI/HyperOS",
            "oneplus_screen_refresh_rate" to "OnePlus",
            "screen_refresh_rate" to "OEM",
        )
    }
}
