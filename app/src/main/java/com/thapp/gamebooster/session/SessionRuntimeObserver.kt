package com.thapp.gamebooster.session

import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.engines.session.SessionTuningEngine
import com.thapp.gamebooster.infrastructure.ipc.LocalSocketClientAdapter
import com.thapp.gamebooster.infrastructure.ipc.NativeIpcBridge
import com.thapp.gamebooster.infrastructure.ipc.NativeProtocolSupport
import com.thapp.gamebooster.monitor.SystemMonitor
import com.thapp.gamebooster.privileged.AuthorizationManager
import com.thapp.gamebooster.privileged.PrivilegedExecutor
import com.thapp.gamebooster.privileged.command.PackageName
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.session.profile.GameProfile
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow

@Singleton
class SessionRuntimeObserver @Inject constructor(
    private val authorization: AuthorizationManager,
    private val socket: LocalSocketClientAdapter,
    private val systemMonitor: SystemMonitor,
    private val tuning: SessionTuningEngine,
    private val recovery: SessionRecovery,
    private val privileged: PrivilegedExecutor,
) {
    private val evidence = SessionRuntimeEvidence()
    val state: StateFlow<SessionRuntimeRecord> = evidence.record

    fun began(generation: Long): Boolean = evidence.began(generation)

    suspend fun inspectSessionRuntime(generation: Long) {
        if (state.value.generation != generation ||
            state.value.phase != SessionRuntimePhase.ACTIVE) return

        val channel = try {
            authorization.refresh(
                probeRoot = false,
            ).mode
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            AuthorizationMode.NORMAL
        }

        val capturedAt = try {
            systemMonitor.captureSnapshot().capturedAtMillis
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

        var link = NativeDiagnosticsLink.NOT_REQUESTED
        var status: Int? = null
        var cycles: Long? = null
        var errors: Long? = null
        if (channel == AuthorizationMode.ROOT_DIRECT ||
            channel in setOf(AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS)) {
            try {
                when (val available = socket.probeProtocol()) {
                    is NativeProtocolSupport.GbmdV2 -> {
                        link = NativeDiagnosticsLink.GBMD_V2
                        status = available.telemetry.status
                        cycles = available.telemetry.cycles
                        errors = available.telemetry.errors
                    }
                    NativeProtocolSupport.LegacyV1Only ->
                        link = NativeDiagnosticsLink.LEGACY_V1
                    NativeProtocolSupport.Unavailable ->
                        link = NativeDiagnosticsLink.UNAVAILABLE
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {

                link = NativeDiagnosticsLink.UNAVAILABLE
            }
        }

        val pending = recovery.hasPendingRecovery()
        evidence.observed(
            generation = generation,
            channel = channel,
            link = link,
            telemetryStatus = status,
            cycles = cycles,
            errors = errors,
            capturedAtMillis = capturedAt,
            pendingRecovery = pending,
        )
    }

    fun capturePassiveSnapshot(generation: Long) {
        if (state.value.generation != generation ||
            state.value.phase != SessionRuntimePhase.ACTIVE) return
        try {
            evidence.captured(
                generation, systemMonitor.captureSnapshot().capturedAtMillis)
        } catch (_: Exception) {

        }
    }

    fun restoring(generation: Long) {
        evidence.restoring(generation)
    }

    fun completed(generation: Long, recoveryPending: Boolean) {
        evidence.completed(generation, recoveryPending)
    }

    suspend fun notifyDaemonSessionStart(packageName: String): Int {
        val profile = tuning.profiles.getProfile(packageName)
        val profileOrdinal = when {
            profile?.thermalMode == GameProfile.ThermalMode.PERFORMANCE -> PROFILE_PERFORMANCE
            profile?.gameMode == GameProfile.GameMode.BATTERY -> PROFILE_BATTERY
            else -> PROFILE_BALANCED
        }
        val channel = resolveChannelSafe(authorization)
        val privilegedChannel = channel == AuthorizationMode.ROOT_DIRECT ||
            channel in setOf(AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS)
        val pid = if (privilegedChannel) queryPidSafe(privileged, packageName) else -1
        if (privilegedChannel && probeProtocolSafe(socket) is NativeProtocolSupport.GbmdV2) {
            socket.updateSessionTarget(
                active = true,
                pid = pid,
                profile = profileOrdinal,
                packageName = packageName,
            )
            sendDaemonCommandSafe(socket, SUBSYSTEM_ADAPTIVE, "profile=$profileOrdinal")
            if (channel == AuthorizationMode.ROOT_DIRECT) {
                applyRootDefaults(socket, profileOrdinal)
            }
        }
        return pid
    }

    suspend fun notifyDaemonSessionStop() {
        try {
            if (socket.probeProtocol() !is NativeProtocolSupport.GbmdV2) return
            socket.updateSessionTarget(active = false)
            for (subsystemId in TUNABLE_SUBSYSTEMS) {
                try {
                    socket.sendCommand(subsystemId, NativeIpcBridge.RESTORE_TUNING)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val PROFILE_BALANCED = 0
        const val PROFILE_BATTERY = 1
        const val PROFILE_PERFORMANCE = 2
        const val SUBSYSTEM_CPU = 1
        const val SUBSYSTEM_IO = 2
        const val SUBSYSTEM_POWER = 3
        const val SUBSYSTEM_MEMORY = 4
        const val SUBSYSTEM_FREEZER = 6
        const val SUBSYSTEM_GRAPHICS = 8
        const val SUBSYSTEM_NETWORK = 9
        const val SUBSYSTEM_ADAPTIVE = 12
        const val SUBSYSTEM_ISOLATION = 13
        const val SUBSYSTEM_KERNEL = 14
        val TUNABLE_SUBSYSTEMS = listOf(
            SUBSYSTEM_CPU, SUBSYSTEM_IO, SUBSYSTEM_POWER, SUBSYSTEM_MEMORY, SUBSYSTEM_FREEZER,
            SUBSYSTEM_GRAPHICS, SUBSYSTEM_NETWORK, SUBSYSTEM_ADAPTIVE, SUBSYSTEM_ISOLATION, SUBSYSTEM_KERNEL,
        )
    }
}

private const val PERF_ORDINAL = 2
private const val SWAPPINESS_PERF = 20
private const val SWAPPINESS_BAL = 40
private const val PID_TIMEOUT_MS = 1_200L
private const val SUBSYS_CPU = 1
private const val SUBSYS_IO = 2
private const val SUBSYS_MEMORY = 4
private const val SUBSYS_NETWORK = 9
private const val SUBSYS_ISOLATION = 13

private suspend fun resolveChannelSafe(
    authorization: AuthorizationManager,
): AuthorizationMode = try {
    authorization.refresh(probeRoot = false).mode
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    AuthorizationMode.NORMAL
}

private suspend fun probeProtocolSafe(socket: LocalSocketClientAdapter): NativeProtocolSupport = try {
    socket.probeProtocol()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    NativeProtocolSupport.Unavailable
}

private suspend fun applyRootDefaults(socket: LocalSocketClientAdapter, profileOrdinal: Int) {
    sendDaemonCommandSafe(socket, SUBSYS_ISOLATION, "active=1")
    sendDaemonCommandSafe(socket, SUBSYS_CPU, "profile=$profileOrdinal")
    val swappiness = if (profileOrdinal >= PERF_ORDINAL) SWAPPINESS_PERF else SWAPPINESS_BAL
    sendDaemonCommandSafe(socket, SUBSYS_MEMORY, "swappiness=$swappiness")
    sendDaemonCommandSafe(socket, SUBSYS_IO, "read_ahead_kb=256")
    sendDaemonCommandSafe(socket, SUBSYS_NETWORK, "tcp_low_latency=1")
}

private suspend fun queryPidSafe(
    privileged: com.thapp.gamebooster.privileged.PrivilegedExecutor,
    packageName: String,
): Int = try {
    val pkg = PackageName.of(packageName)
    val result = privileged.execute(SystemCommand.ProcessId(pkg), PID_TIMEOUT_MS)
    if (!result.isSuccess) {
        -1
    } else {
        result.stdout.trim()
            .split(Regex("\\s+"))
            .firstNotNullOfOrNull { it.toIntOrNull() }
            ?.takeIf { it > 1 }
            ?: -1
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    -1
}

private suspend fun sendDaemonCommandSafe(socket: LocalSocketClientAdapter, subsystemId: Int, payload: String) {
    try {
        socket.sendCommand(subsystemId, NativeIpcBridge.APPLY_TUNING, payload)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
    }
}
