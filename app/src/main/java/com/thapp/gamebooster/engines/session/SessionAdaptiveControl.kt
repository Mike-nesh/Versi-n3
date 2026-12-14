package com.thapp.gamebooster.engines.session
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.operation.OperationId

import android.os.PowerManager
import android.os.Build
import com.thapp.gamebooster.core.command.TuningSpec
import com.thapp.gamebooster.core.result.OperationReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock

private const val ADAPTIVE_FPS_MIN = 30
private const val ADAPTIVE_FPS_ECONOMY = 45
private const val DEFAULT_ADAPTIVE_CAP_FPS = 60
private const val ADAPTIVE_FPS_HIGH = 90
private const val ADAPTIVE_FPS_ULTRA = 120
private val SUPPORTED_ADAPTIVE_FPS = setOf(
    ADAPTIVE_FPS_MIN, ADAPTIVE_FPS_ECONOMY, DEFAULT_ADAPTIVE_CAP_FPS,
    ADAPTIVE_FPS_HIGH, ADAPTIVE_FPS_ULTRA,
)
private const val MIN_ADAPTIVE_DECISION_INTERVAL_MS = 30_000L
private const val REQUIRED_CONSECUTIVE_ADAPTIVE_VOTES = 3

internal suspend fun SessionTuningEngine.checkSessionLimits() {
    val hasPrivileged = try {
        store.load().isNotEmpty()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        true
    }
    val controlled = hasPrivileged || adaptiveEnabled(sessionPackage())
    if (controlled && (thermalUnsafe() || batteryLow())) {
        inhibitedPackage = sessionPackage()
        restore()
    } else if (controlled) {
        advanceAdaptive()
    }
}

@android.annotation.SuppressLint("UseKtx")
internal suspend fun SessionTuningEngine.startAdaptive(number: Int, pkg: String, cap: Int): TuningOutcome {
    require(cap in SUPPORTED_ADAPTIVE_FPS)
    require(store.load().none { it.key == "overlay:$pkg" || it.key == "game:$pkg" }) { context.getString(
        R.string.session_message_restore_the_previous_intervention_before_starting_the_c_34) }
    val outcome = intervention(pkg, null, cap)
    if (outcome.verified) {
        check(prefs.edit().putString("adaptive_pkg", pkg).putString("adaptive_mode",
            when (OperationId.fromLegacyNumber(number)) {
            OperationId.ADAPTIVE_FPS -> "frames"; OperationId.FRAME_STABILITY -> "stability"; else -> "thermal"
        }).putInt("adaptive_cap", cap).putString("adaptive_expected", transport.read("overlay:$pkg")).commit())
        adaptiveVotes = 0; adaptiveCandidate = null; adaptiveReading = null
        adaptiveActive = true
        lastAdaptiveChange = android.os.SystemClock.elapsedRealtime()
    }
    return outcome.copy(detail = outcome.detail + context.getString(
        R.string.session_message_conservative_control_only_lowers_the_limit_with_recent_35))
}

@android.annotation.SuppressLint("UseKtx")
internal suspend fun SessionTuningEngine.advanceAdaptive() = mutex.withLock {
    if (!adaptiveActive) return@withLock
    val pkg = prefs.getString("adaptive_pkg", null) ?: return@withLock
    if (pkg != sessionPackage() || selectedMode != channel) return@withLock
    val now = android.os.SystemClock.elapsedRealtime()
    if (now - lastAdaptiveChange < MIN_ADAPTIVE_DECISION_INTERVAL_MS) return@withLock
    val cap = prefs.getInt("adaptive_cap", DEFAULT_ADAPTIVE_CAP_FPS)
    val next = AdaptiveSessionPolicy.nextCap((prefs.getString("adaptive_mode", "thermal") ?: "thermal"), pkg, cap,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) context.getSystemService(
            PowerManager::class.java)?.currentThermalStatus else null, adaptiveReading, now)
    if (next == cap) { adaptiveVotes = 0; adaptiveCandidate = null; return@withLock }
    if (adaptiveCandidate == next) adaptiveVotes++ else { adaptiveCandidate = next; adaptiveVotes = 1 }
    if (adaptiveVotes < REQUIRED_CONSECUTIVE_ADAPTIVE_VOTES) return@withLock
    val keys = setOf("overlay:$pkg", "game:$pkg")
    val entries = store.load().filter { it.key in keys }
    if (transport.read("overlay:$pkg") != prefs.getString("adaptive_expected", null) ||
        entries.any { transport.read(it.key)?.let { actual -> TuningSpec.same(it.key, actual,
            it.requested) } != true }) {
        check(prefs.edit().remove("adaptive_pkg").commit())
        adaptiveActive = false
        publishOperationReport(OperationReport.notExecuted(context.getString(
            R.string.session_message_adaptive_control_stopped_36), "Readback", context.getString(
                R.string.session_message_external_change_or_failed_read_no_overwrite_performed_37)))
        return@withLock
    }

    invalidateMeasurements()
    val restored = transaction.restore(boot(), keys)
    if (!restored.verified) {
        adaptiveActive = false
        check(prefs.edit().remove("adaptive_pkg").commit())
        publishOperationReport(report(context.getString(
            R.string.session_message_adaptive_control_recovery_pending_38), restored, true))
        return@withLock
    }
    val previousActionNumber = store.activeActionNumber
    store.activeActionNumber = entries.firstNotNullOfOrNull { it.ownerActionNumber }
    val outcome = try {
        intervention(pkg, null, next)
    } finally {
        store.activeActionNumber = previousActionNumber
    }
    if (outcome.verified) check(prefs.edit().putInt("adaptive_cap", next).putString("adaptive_expected",
        transport.read("overlay:$pkg")).commit())
    else { adaptiveActive = false; check(prefs.edit().remove("adaptive_pkg").commit()) }
    lastAdaptiveChange = now; adaptiveVotes = 0; adaptiveCandidate = null; adaptiveReading = null
    val message = context.getString(
        R.string.session_message_adaptive_limit_1_s_2_s_fps_39, (cap).toString(), (next).toString()
    )
    publishOperationReport(report(message, outcome, true))
    invalidateMeasurements()
}
