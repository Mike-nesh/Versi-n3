package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.command.TuningSpec
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal suspend fun SessionTuningEngine.restoreAction(
    actionNumber: Int,
    report: OperationReport,
): OperationReport? = withContext(Dispatchers.IO + NonCancellable) {
    mutex.withLock {
        val entries = store.load().filter { it.ownerActionNumber == actionNumber }
        if (entries.isEmpty()) return@withLock null

        invalidateMeasurements()
        val outcome = restoreByChannel(entries)
        invalidateMeasurements()

        report.withRestoration(
            restored = outcome.verified,
            details = outcome.detail,
            reversible = outcome.pending,
        )
    }
}

/** Las entradas root van siempre por root directo; el resto, por nonRootRecoveryMode(). */
internal suspend fun SessionTuningEngine.restoreByChannel(entries: List<TuningEntry>): TuningOutcome {
    val (rootEntries, otherEntries) = entries.partition { TuningSpec.isRoot(it.key) }
    val outcomes = buildList {
        if (rootEntries.isNotEmpty()) add(restoreThrough(AuthorizationMode.ROOT_DIRECT, rootEntries))
        if (otherEntries.isNotEmpty()) {
            add(restoreThrough(nonRootRecoveryMode(), otherEntries))
        }
    }
    return TuningOutcome(
        verified = outcomes.all { it.verified },
        pending = outcomes.any { it.pending },
        detail = outcomes.map { it.detail }.distinct().joinToString("\n"),
    )
}

private suspend fun SessionTuningEngine.restoreThrough(
    mode: AuthorizationMode,
    entries: List<TuningEntry>,
): TuningOutcome {
    channel = mode
    val needsChannel = entries.any { !TuningSpec.isRoot(it.key) || it.boot == boot() }
    if (needsChannel && !isExtendedChannelReady()) {
        val reason = if (mode == AuthorizationMode.ROOT_DIRECT) {
            R.string.session_message_restore_needs_root
        } else {
            R.string.session_message_restore_needs_shell
        }
        return TuningOutcome(false, true, context.getString(reason))
    }
    return withTimeout(ACTION_RESTORE_TIMEOUT_MILLIS) {
        transaction.restore(boot(), entries.map { it.key }.toSet())
    }
}

internal fun SessionTuningEngine.recoveryActionNumbers(): Set<Int> {
    val tuned = runCatching { store.load() }.getOrDefault(emptyList()).mapNotNull { it.ownerActionNumber }
    val extended = extendedEntryPoint()?.extendedCoordinator()?.journal?.loadAll()
        ?.mapNotNull { it.ownerActionNumber }
    return tuned.toSet() + extended.orEmpty()
}

internal fun SessionTuningEngine.hasActionRecovery(actionNumber: Int): Boolean =
    runCatching { store.load().any { it.ownerActionNumber == actionNumber } }.getOrDefault(false) ||
        extendedEntryPoint()?.extendedCoordinator()?.hasActionRecovery(actionNumber) == true

internal suspend fun SessionTuningEngine.restoreExtendedAction(
    actionNumber: Int,
    report: OperationReport,
): OperationReport? {
    val coordinator = extendedEntryPoint()?.extendedCoordinator() ?: return null
    if (!coordinator.hasActionRecovery(actionNumber)) return null

    val restored = withTimeout(ACTION_RESTORE_TIMEOUT_MILLIS) {
        coordinator.restoreAction(actionNumber, nonRootRecoveryMode())
    }
    val details = context.getString(
        if (restored) R.string.boost_feature_restored
        else R.string.message_could_not_complete_the_operation_14,
    )
    return report.withRestoration(
        restored = restored,
        details = details,
        reversible = !restored,
        individuallyReversible = !restored && coordinator.hasActionRecovery(actionNumber),
    )
}

private const val ACTION_RESTORE_TIMEOUT_MILLIS = 20_000L
