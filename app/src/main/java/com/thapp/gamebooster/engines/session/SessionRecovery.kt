package com.thapp.gamebooster.engines.session
import com.thapp.gamebooster.infrastructure.adb_wireless.finishShellSession
import com.thapp.gamebooster.R

import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbConnectionTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@android.annotation.SuppressLint("ApplySharedPref", "UseKtx")
internal suspend fun SessionTuningEngine.restoreRecorded(timeoutMillis: Long = 20_000L): OperationReport =
    withContext(Dispatchers.IO + NonCancellable) {
    adaptiveActive = false
    require(timeoutMillis > 0)
    invalidateMeasurements()
    try {
        withTimeout(timeoutMillis) {
            mutex.withLock {
                val outcome = RecoveryPlan.runRecoveryPlan(
                    strings = com.thapp.gamebooster.presentation.AndroidAppStrings(context),
                    privileged = {
                        withTimeout((timeoutMillis - 1000L).coerceAtLeast(1L)) {
                            val entries = store.load()
                            // Sin entradas, transaction.restore sigue informando un diario dañado.
                            val baseOutcome = if (entries.isEmpty()) {
                                transaction.restore(boot())
                            } else {
                                restoreByChannel(entries)
                            }
                            val shellOk = adbTunnel.finishShellSession()
                            val extOk = restoreExtendedRecovery() && shellOk
                            if (baseOutcome.verified && extOk) {
                                baseOutcome
                            } else {
                                TuningOutcome(
                                    false,
                                    true,
                                    listOf(baseOutcome.detail, if (extOk) "" else "Extended recovery pending")
                                        .filter { it.isNotBlank() }
                                        .joinToString("; "),
                                )
                            }
                        }
                    },
                    normal = { dnd.restore() },
                )

                check(prefs.edit().remove("adaptive_pkg").remove("adaptive_mode")
                    .remove("adaptive_cap").commit())
                if (outcome.verified) {
                    inhibitedPackage = null
                    check(prefs.edit().remove("package").commit())
                }
                report(context.getString(R.string.session_message_restore_settings_31), outcome, false).also {
                    publishOperationReport(it) }
            }
        }
    } catch (error: Exception) {
        report(
            context.getString(R.string.session_message_restore_settings_32),
            TuningOutcome(
                false,
                true,
                context.getString(R.string
                    .session_message_recovery_pending_could_not_acquire_or_complete_the_rest_33, error.message),
            ),
            false,
        ).also { publishOperationReport(it) }
    } finally {
        invalidateMeasurements()
    }
}

internal suspend fun SessionTuningEngine.recoveryMode(): AuthorizationMode {
    val raw = prefs.getString("channel", "NORMAL")
    val recorded = raw?.let {
        try {
            AuthorizationMode.valueOf(it)
        } catch (_: Exception) {
            null
        }
    } ?: AuthorizationMode.NORMAL

    return recorded
}

/** Canal para lo que no exige root: si el preferido es root y ya no hay permiso, usa ADB. */
internal suspend fun SessionTuningEngine.nonRootRecoveryMode(): AuthorizationMode {
    val preferred = recoveryMode().takeIf { it != AuthorizationMode.NORMAL } ?: selectedMode
    if (preferred != AuthorizationMode.ROOT_DIRECT || root.isAvailable(forceRefresh = true)) return preferred
    val connected = adbPairing.pairingState.value as? AdbPairingState.Connected
    return if (connected?.transport == AdbConnectionTransport.LEGACY_RSA) {
        AuthorizationMode.SHELL_LEGACY
    } else {
        AuthorizationMode.SHELL_TLS
    }
}
