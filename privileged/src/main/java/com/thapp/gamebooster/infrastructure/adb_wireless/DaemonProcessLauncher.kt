package com.thapp.gamebooster.infrastructure.adb_wireless

import android.os.Build
import android.os.Process
import com.thapp.gamebooster.infrastructure.ipc.LocalSocketClientAdapter
import com.thapp.gamebooster.infrastructure.ipc.NativeIpcBridge
import com.thapp.gamebooster.infrastructure.ipc.NativeProtocolSupport
import com.thapp.gamebooster.infrastructure.ipc.SubsystemDiagnostics
import com.thapp.gamebooster.privileged.adb.NativeAdbCore
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.privileged.root.RootEngine
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface MasterDaemonStart {
    data object ConsentRequired : MasterDaemonStart
    data object BinaryMissing : MasterDaemonStart
    data object BinaryUntrusted : MasterDaemonStart
    data class Spawned(val processId: Long?, val details: String) : MasterDaemonStart
    data class Failure(val reason: String) : MasterDaemonStart
}

private enum class VerifiedDaemonOwner { ROOT, SHELL }

private sealed interface ExistingDaemon {
    data object Absent : ExistingDaemon
    data class Present(val owner: VerifiedDaemonOwner, val status: String) : ExistingDaemon
    data class Blocked(val reason: String) : ExistingDaemon
}

@Singleton
class DaemonProcessLauncher @Inject constructor(
    private val socket: LocalSocketClientAdapter,
    private val rootEngine: RootEngine,
    private val bundle: VerifiedDaemonBundle,
    private val pairing: RemoteInputPairingService,
    private val nativeAdb: NativeAdbCore,
) {
    private val deploymentMutex = Mutex()

    suspend fun isRunning(): Boolean = try {
        socket.ping().successful
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    suspend fun status(): String = withContext(Dispatchers.IO) {
        try {
            val reply = socket.status()
            if (reply.successful) reply.message else "Daemon rejected status query."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            "Daemon unavailable: ${error.javaClass.simpleName}"
        }
    }

    suspend fun readAllSubsystems(): List<SubsystemDiagnostics> = withContext(Dispatchers.IO) {
        try {
            socket.readAllSubsystemDiagnostics()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun inspectGbmdProtocol(): String = withContext(Dispatchers.IO) {
        when (val result = socket.probeProtocol()) {
            is NativeProtocolSupport.GbmdV2 -> {
                val all = readAllSubsystems()
                val telemetry = result.telemetry
                val activeCount = all.count { it.successful }
                val telemetryText = if (telemetry.successful) {
                    "state=${telemetry.state}; cycles=${telemetry.cycles}; errors=${telemetry.errors}"
                } else {
                    "Telemetry=${telemetry.statusText}"
                }
                val subsystemSummary = if (all.isNotEmpty()) {
                    " ($activeCount/${all.size} subsystems)"
                } else {
                    ""
                }
                "GBMD/v2 authenticated$subsystemSummary; $telemetryText${subsystemReports(all)}"
            }
            NativeProtocolSupport.LegacyV1Only ->
                "Legacy daemon: only GB/v1 protocol confirmed."
            NativeProtocolSupport.Unavailable ->
                "Daemon did not respond to GBMD/v2 or GB/v1."
        }
    }

    private suspend fun subsystemReports(all: List<SubsystemDiagnostics>): String =
        all.filter { it.successful }.mapNotNull { item ->
            val reply = try {
                socket.sendCommand(item.subsystemId, NativeIpcBridge.QUERY)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            reply?.takeIf { it.successful && it.body.isNotBlank() }
                ?.let { "\n#${item.subsystemId} ${it.body}" }
        }.joinToString("")

    suspend fun installAndStartByUserAction(userConfirmed: Boolean): MasterDaemonStart =
        deploymentMutex.withLock { installAndStartRoot(userConfirmed) }

    private suspend fun installAndStartRoot(userConfirmed: Boolean): MasterDaemonStart =
        withContext(Dispatchers.IO) {
            if (!userConfirmed) return@withContext MasterDaemonStart.ConsentRequired
            reuseExistingDaemon(VerifiedDaemonOwner.ROOT)?.let { return@withContext it }
            val uid = Process.myUid()
            if (uid < MIN_APP_UID) return@withContext MasterDaemonStart.Failure("Invalid UID.")
            val root = rootEngine.probe(forceRefresh = true)
            if (!root.available || root.uid != 0) {
                return@withContext MasterDaemonStart.Failure(
                    "Root unauthorized for Gamebooster.",
                )
            }
            if (isRunning()) reuseExistingDaemon(VerifiedDaemonOwner.ROOT)?.let { return@withContext it }
            try {
                val started = rootEngine.execute(
                    SystemCommand.StartNativeDaemon(
                        Build.SUPPORTED_ABIS.firstOrNull {
                            it in SUPPORTED_DAEMON_ABIS
                        } ?: return@withContext MasterDaemonStart.BinaryMissing,
                        uid,
                    ),
                    timeoutMillis = 30_000L,
                )
                if (!started.isSuccess) {
                    return@withContext MasterDaemonStart.Failure(
                        started.failureReason ?: started.stderr.take(512).ifBlank {
                            "Root could not deploy and start daemon."
                        },
                    )
                }
                val ready = waitUntilReady(VerifiedDaemonOwner.ROOT)
                if (ready != null) {
                    MasterDaemonStart.Spawned(null, ready.status)
                } else {
                    MasterDaemonStart.Failure(
                        "ROOT daemon did not confirm its identity on the authorized socket.",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MasterDaemonStart.Failure(
                    "Root deployment unavailable: ${e.javaClass.simpleName}",
                )
            }
        }

    suspend fun installAndStartViaAdbByUserAction(
        userConfirmed: Boolean,
    ): MasterDaemonStart = deploymentMutex.withLock { installAndStartAdb(userConfirmed) }

    private suspend fun installAndStartAdb(
        userConfirmed: Boolean,
    ): MasterDaemonStart = withContext(Dispatchers.IO) {
        if (!userConfirmed) return@withContext MasterDaemonStart.ConsentRequired
        val connected = pairing.pairingState.value as? AdbPairingState.Connected
            ?: return@withContext MasterDaemonStart.Failure(
                "Connect Gamebooster ADB bridge first.",
            )
        if (connected.port !in MIN_ADB_PORT..MAX_ADB_PORT) {
            return@withContext MasterDaemonStart.Failure("Invalid ADB port.")
        }
        reuseExistingDaemon(VerifiedDaemonOwner.SHELL)?.let { return@withContext it }
        val uid = Process.myUid()
        if (uid < MIN_APP_UID) return@withContext MasterDaemonStart.Failure("Invalid UID.")
        val verified = try {
            bundle.extractForDevice()
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            return@withContext MasterDaemonStart.BinaryUntrusted
        } catch (_: Exception) {
            return@withContext MasterDaemonStart.BinaryMissing
        }

        if (!nativeAdb.isConnected() || nativeAdb.activePort() != connected.port) {
            val reconnected = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pairing.connectExplicitly(connected.port)
            } else {
                pairing.connectLegacyExplicitly(connected.port)
            }
            if (!reconnected || !nativeAdb.isConnected()) {
                return@withContext MasterDaemonStart.Failure(
                    "ADB session is no longer verified.",
                )
            }
        }

        try {
            val deploy = nativeAdb.deployAndStartDaemon(
                localPath = verified.file.absolutePath,
                abi = verified.abi,
                sha256 = verified.sha256,
                inNativeLibDir = verified.inNativeLibDir,
                clientUid = uid,
            )
            when {
                deploy.isSuccess -> MasterDaemonStart.Spawned(
                    processId = null,
                    details = deploy.statusOrReason.ifBlank { "ready uid=2000" },
                )
                deploy.statusCode == NativeAdbCore.ERR_AUTH_REJECTED ||
                    deploy.statusCode == NativeAdbCore.ERR_SERVER_IDENTITY_CHANGED -> {
                    pairing.invalidateVerifiedConnection(
                        connected.port,
                        "ADB transport lost uid=2000 identity.",
                        authorizationRevoked = true,
                    )
                    MasterDaemonStart.Failure("ADB transport is not authenticated as shell.")
                }
                deploy.statusCode == NativeAdbCore.ERR_CONNECT_REFUSED ||
                    deploy.statusCode == NativeAdbCore.ERR_STREAM_CLOSED ||
                    deploy.statusCode == NativeAdbCore.ERR_TLS_HANDSHAKE ||
                    deploy.statusCode == NativeAdbCore.ERR_TIMEOUT -> {
                    pairing.invalidateVerifiedConnection(
                        connected.port,
                        "ADB session is no longer verified.",
                    )
                    MasterDaemonStart.Failure(
                        deploy.statusOrReason.ifBlank {
                            "ADB connection failure (code=${deploy.statusCode})."
                        },
                    )
                }
                else -> MasterDaemonStart.Failure(
                    deploy.statusOrReason.ifBlank {
                        "ADB daemon deployment failed (code=${deploy.statusCode})."
                    },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pairing.invalidateVerifiedConnection(
                connected.port,
                "ADB session is no longer verified.",
            )
            MasterDaemonStart.Failure(
                "ADB connection failure: ${e.javaClass.simpleName}",
            )
        }
    }

    suspend fun shutdownByUserAction(userConfirmed: Boolean): Boolean =
        deploymentMutex.withLock {
            if (!userConfirmed) false else try {
                socket.shutdownByUserAction().successful
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

    private suspend fun reuseExistingDaemon(expected: VerifiedDaemonOwner): MasterDaemonStart? =
        when (val current = inspectExistingDaemon()) {
            is ExistingDaemon.Present -> if (current.owner == expected) {
                MasterDaemonStart.Spawned(null, current.status)
            } else {
                MasterDaemonStart.Failure(
                    if (expected == VerifiedDaemonOwner.ROOT) {
                        "Existing daemon does not prove ROOT identity; it will not be reused."
                    } else {
                        "Existing daemon does not prove shell 2000 identity; " +
                            "cannot attribute or replace as ADB daemon."
                    },
                )
            }
            is ExistingDaemon.Blocked -> MasterDaemonStart.Failure(current.reason)
            ExistingDaemon.Absent -> null
        }

    private suspend fun inspectExistingDaemon(): ExistingDaemon {
        val uid = Process.myUid()
        if (uid < MIN_APP_UID) {
            return ExistingDaemon.Blocked("Daemon did not confirm a verifiable ROOT or shell identity.")
        }
        val probe = socket.probeDaemon()
        return when (probe.owner) {
            NativeIpcBridge.OWNER_ABSENT -> ExistingDaemon.Absent
            NativeIpcBridge.OWNER_SHELL -> ExistingDaemon.Present(VerifiedDaemonOwner.SHELL, probe.status)
            NativeIpcBridge.OWNER_ROOT -> ExistingDaemon.Present(VerifiedDaemonOwner.ROOT, probe.status)
            NativeIpcBridge.OWNER_ACCESS_DENIED -> ExistingDaemon.Blocked(
                "Android/SELinux denied access to the daemon socket. " +
                    "Will not attempt to start another process or change permissions.",
            )
            else -> ExistingDaemon.Blocked(
                "Daemon did not confirm a verifiable ROOT or shell identity.",
            )
        }
    }

    private suspend fun waitUntilReady(expectedOwner: VerifiedDaemonOwner): ExistingDaemon.Present? {
        repeat(12) {
            delay(250)
            when (val current = inspectExistingDaemon()) {
                is ExistingDaemon.Present -> if (current.owner == expectedOwner) return current
                is ExistingDaemon.Blocked -> return null
                ExistingDaemon.Absent -> Unit
            }
        }
        return null
    }

    private companion object {
        const val MIN_APP_UID = 10_000
        const val MIN_ADB_PORT = 1_024
        const val MAX_ADB_PORT = 65_535
        val SUPPORTED_DAEMON_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    }
}
