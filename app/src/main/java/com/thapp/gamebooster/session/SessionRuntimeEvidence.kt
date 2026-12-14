package com.thapp.gamebooster.session

import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SessionRuntimePhase {
    IDLE,
    ACTIVE,
    RESTORING,
    CLOSED,
    RECOVERY_PENDING,
}

enum class NativeDiagnosticsLink {
    NOT_REQUESTED,
    GBMD_V2,
    LEGACY_V1,
    UNAVAILABLE,
}

data class SessionRuntimeRecord(
    val generation: Long = 0L,
    val phase: SessionRuntimePhase = SessionRuntimePhase.IDLE,
    val selectedChannel: AuthorizationMode = AuthorizationMode.NORMAL,
    val nativeLink: NativeDiagnosticsLink = NativeDiagnosticsLink.NOT_REQUESTED,
    val inspected: Boolean = false,
    val telemetryStatus: Int? = null,
    val telemetryCycles: Long? = null,
    val telemetryErrors: Long? = null,
    val sampleCapturedAtMillis: Long? = null,
    val recoveryPending: Boolean? = null,
)

class SessionRuntimeEvidence {
    private val mutableRecord = MutableStateFlow(SessionRuntimeRecord())
    val record: StateFlow<SessionRuntimeRecord> = mutableRecord.asStateFlow()

    @Synchronized
    fun began(generation: Long): Boolean {
        val previous = mutableRecord.value
        if (generation <= 0L || generation < previous.generation) return false
        if (generation == previous.generation &&
            previous.phase in setOf(
                SessionRuntimePhase.RESTORING,
                SessionRuntimePhase.CLOSED,
                SessionRuntimePhase.RECOVERY_PENDING,
            )) return false
        mutableRecord.value = SessionRuntimeRecord(
            generation = generation, phase = SessionRuntimePhase.ACTIVE)
        return true
    }

    @Synchronized
    fun observed(
        generation: Long,
        channel: AuthorizationMode,
        link: NativeDiagnosticsLink,
        telemetryStatus: Int?,
        cycles: Long?,
        errors: Long?,
        capturedAtMillis: Long?,
        pendingRecovery: Boolean,
    ): Boolean {
        val current = mutableRecord.value
        if (generation != current.generation ||
            current.phase != SessionRuntimePhase.ACTIVE) return false
        mutableRecord.value = current.copy(
            selectedChannel = channel,
            nativeLink = link,
            inspected = true,
            telemetryStatus = telemetryStatus,
            telemetryCycles = cycles,
            telemetryErrors = errors,
            sampleCapturedAtMillis = listOfNotNull(
                current.sampleCapturedAtMillis,
                capturedAtMillis?.takeIf { it > 0L },
            ).maxOrNull(),
            recoveryPending = pendingRecovery,
        )
        return true
    }

    @Synchronized
    fun captured(generation: Long, sampledAtMillis: Long): Boolean {
        val current = mutableRecord.value
        if (generation != current.generation ||
            current.phase != SessionRuntimePhase.ACTIVE ||
            sampledAtMillis <= 0L) return false

        val latest = maxOf(current.sampleCapturedAtMillis ?: 0L, sampledAtMillis)
        mutableRecord.value = current.copy(sampleCapturedAtMillis = latest)
        return true
    }

    @Synchronized
    fun restoring(generation: Long): Boolean {
        val current = mutableRecord.value
        if (generation != current.generation ||
            current.phase != SessionRuntimePhase.ACTIVE) return false
        mutableRecord.value = current.copy(phase = SessionRuntimePhase.RESTORING)
        return true
    }

    @Synchronized
    fun completed(generation: Long, recoveryPending: Boolean): Boolean {
        val current = mutableRecord.value
        if (generation != current.generation ||
            current.phase !in setOf(
                SessionRuntimePhase.ACTIVE,
                SessionRuntimePhase.RESTORING,
                SessionRuntimePhase.RECOVERY_PENDING,
            )) return false
        mutableRecord.value = current.copy(
            phase = if (recoveryPending) SessionRuntimePhase.RECOVERY_PENDING
                    else SessionRuntimePhase.CLOSED,
            recoveryPending = recoveryPending,
        )
        return true
    }
}
