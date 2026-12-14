package com.thapp.gamebooster.core.root

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.thapp.gamebooster.core.command.RecordedProcessEnded
import com.thapp.gamebooster.core.command.TuningSpec
import com.thapp.gamebooster.core.result.AppError
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.engines.session.TuningEntry

class RootNineStepExecutor(
    private val driver: RootNodeDriver,
    private val store: RootSnapshotStore,
) {
    suspend fun executeTransaction(
        actionTitle: String,
        method: String,
        requests: List<NodeMutationRequest>,
        postCheck: (suspend () -> Boolean)? = null,
    ): NineStepResult {
        if (requests.isEmpty()) {
            return unsupported(actionTitle, method, "No compatible kernel nodes found")
        }
        val currentReadings = LinkedHashMap<String, String>()
        for (req in requests) {
            if (!driver.exists(req.path)) {
                return unsupported(actionTitle, method, "Node absent: ${req.path}")
            }
            val current = try { driver.read(req.path)?.trim() } catch (_: RecordedProcessEnded) { null }
                ?: return unsupported(actionTitle, method, "Node unreadable: ${req.path}")
            currentReadings[req.path] = current
        }
        val boot = driver.bootId()
        val existingEntries = store.load().toMutableList()
        if (boot < 0) return unsupported(actionTitle, method, "Unknown boot identity")
        for (req in requests) {
            if (!TuningSpec.validValue(req.path, currentReadings.getValue(req.path)) ||
                !TuningSpec.validValue(req.path, req.targetValue) ||
                req.allowedValues?.contains(req.targetValue) == false ||
                req.validator?.invoke(req.targetValue) == false
            ) return unsupported(actionTitle, method, "Unrecoverable or unsupported value for ${req.path}")
        }
        val beforeSummary = currentReadings.entries.joinToString("; ") { "${it.key}=${it.value}" }
        if (requests.all { TuningSpec.same(it.path, currentReadings.getValue(it.path), it.targetValue) }) {
            val postVerified = try {
                postCheck?.invoke() ?: true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { false }
            if (!postVerified) return failed(actionTitle, method, beforeSummary, "Post-verification failed", true)
            return NineStepResult(
                verified = true, rolledBack = false, unsupported = false,
                stepsCompleted = 2, previousState = beforeSummary, newState = beforeSummary,
                report = OperationReport(
                    action = actionTitle, method = method,
                    authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
                    compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
                    execution = OperationReport.ExecutionOutcome.NOT_EXECUTED,
                    verification = VerificationStatus.VERIFIED,
                    previousState = beforeSummary,
                    newState = "Sin cambios: los valores ya coinciden con lo solicitado.",
                    reversible = existingEntries.any { entry -> requests.any { it.path == entry.key } },
                    restoration = null, error = null,
                ),
            )
        }
        if (requests.any { req -> existingEntries.any { it.key == req.path } }) {
            return unsupported(actionTitle, method, "Restore the previous change first")
        }
        val newEntries = requests.map { request ->
            TuningEntry(
                key = request.path,
                before = currentReadings.getValue(request.path),
                requested = request.targetValue,
                boot = boot,
                ownerActionNumber = store.activeActionNumber,
            )
        }
        store.save(existingEntries + newEntries)
        val touchedPaths = mutableListOf<String>()
        try {
            for (req in requests) {
                touchedPaths += req.path
                val wrote = driver.write(req.path, req.targetValue)
                val observed = driver.read(req.path)?.trim()
                check(wrote && observed != null && TuningSpec.same(req.path, observed, req.targetValue)) {
                    "Readback mismatch on ${req.path}"
                }
            }
            check(postCheck == null || postCheck()) { "Post-verification failed" }
        } catch (error: Exception) {
            val restored = withContext(NonCancellable) {
                try {
                    withTimeoutOrNull(12_000L) { rollbackPaths(touchedPaths, newEntries) } ?: false
                } catch (recoveryFailure: Exception) {
                    error.addSuppressed(recoveryFailure)
                    false
                }
            }
            if (error is CancellationException) throw error
            return failed(actionTitle, method, beforeSummary, error.message ?: "Write failed", restored)
        }
        val afterSummary = requests.joinToString("; ") { "${it.path}=${it.targetValue}" }
        val report = OperationReport(
            action = actionTitle,
            method = method,
            authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
            compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
            execution = OperationReport.ExecutionOutcome.APPLIED,
            verification = VerificationStatus.APPLIED_VERIFIED,
            previousState = beforeSummary,
            newState = afterSummary,
            reversible = true,
            restoration = null,
            error = null,
        )
        return NineStepResult(true, false, false, 9, beforeSummary, afterSummary, report)
    }

    private suspend fun rollbackPaths(touched: List<String>, entries: List<TuningEntry>): Boolean {
        val resolved = entries.filterTo(mutableSetOf()) { it.key !in touched }
        for (entry in entries.asReversed()) {
            if (entry in resolved) continue
            try {
                val current = driver.read(entry.key)?.trim() ?: continue
                if (TuningSpec.same(entry.key, current, entry.before)) resolved += entry
                else if (
                    TuningSpec.same(entry.key, current, entry.requested) &&
                    driver.restore(entry.key, entry.before)
                ) {
                    val after = driver.read(entry.key)?.trim()
                    if (after != null && TuningSpec.same(entry.key, after, entry.before)) resolved += entry
                }
            } catch (_: RecordedProcessEnded) {
                resolved += entry
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {

            }
        }
        store.save(store.load().filterNot { it in resolved })
        return resolved.size == entries.size
    }

    private fun unsupported(action: String, method: String, reason: String): NineStepResult {
        val report = OperationReport.notExecuted(
            action = action,
            method = method,
            reason = reason,
            authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
            verificationStatus = VerificationStatus.NOT_SUPPORTED,
        )
        return NineStepResult(false, false, true, 1, null, reason, report)
    }

    private fun failed(
        action: String,
        method: String,
        before: String,
        detail: String,
        rolledBack: Boolean,
    ): NineStepResult {
        val status = if (rolledBack) VerificationStatus.FAILED else VerificationStatus.ROLLBACK_PENDING
        val report = OperationReport(
            action = action,
            method = method,
            authorizationRequirement = OperationReport.AuthorizationRequirement.ROOT,
            compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
            execution = OperationReport.ExecutionOutcome.FAILED,
            verification = status,
            previousState = before,
            newState = detail,
            reversible = !rolledBack,
            restoration = OperationReport.RestorationOutcome(rolledBack, detail),
            error = AppError.Unknown(detail),
        )
        return NineStepResult(false, rolledBack, false, 8, before, detail, report)
    }
}
