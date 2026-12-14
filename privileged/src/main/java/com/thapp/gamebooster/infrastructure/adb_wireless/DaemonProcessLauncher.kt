package com.thapp.gamebooster.infrastructure.adb_wireless

import android.os.Build
import android.os.Process
import com.thapp.gamebooster.privileged.adb.AdbClientEngine
import com.thapp.gamebooster.privileged.adb.AdbShellV2
import com.thapp.gamebooster.privileged.adb.AdbSyncClient
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.infrastructure.ipc.GbmdCodec
import com.thapp.gamebooster.infrastructure.ipc.LocalSocketClientAdapter
import com.thapp.gamebooster.infrastructure.ipc.NativeProtocolSupport
import com.thapp.gamebooster.privileged.root.RootEngine
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface MasterDaemonStart {
    data object ConsentRequired : MasterDaemonStart
    data object BinaryMissing : MasterDaemonStart
    data object BinaryUntrusted : MasterDaemonStart
    data class Spawned(val processId: Long?, val details: String) : MasterDaemonStart
    data class Failure(val reason: String) : MasterDaemonStart
}

private sealed interface ExistingDaemon {
    data object Absent : ExistingDaemon
    data class Present(val owner: DaemonOwner, val status: String) : ExistingDaemon
    data class Blocked(val reason: String) : ExistingDaemon
}

@Singleton
class DaemonProcessLauncher @Inject constructor(
    private val socket: LocalSocketClientAdapter,
    private val rootEngine: RootEngine,
    private val bundle: VerifiedDaemonBundle,
    private val pairing: RemoteInputPairingService,
    private val nativeAdb: AdbClientEngine,
    private val tls: AdbTls13Handshake,
    private val sync: AdbSyncClient,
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

    suspend fun readAllSubsystems(): List<GbmdCodec.Diagnostics> = withContext(Dispatchers.IO) {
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

    private suspend fun subsystemReports(all: List<GbmdCodec.Diagnostics>): String =
        all.filter { it.successful }.mapNotNull { item ->
            val reply = try {
                socket.sendCommand(item.subsystemId, GbmdCodec.QUERY)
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
            reuseExistingDaemon(DaemonOwner.ROOT)?.let { return@withContext it }
            val uid = Process.myUid()
            if (uid < 10000) return@withContext MasterDaemonStart.Failure("Invalid UID.")
            val root = rootEngine.probe(forceRefresh = true)
            if (!root.available || root.uid != 0)
                return@withContext MasterDaemonStart.Failure(
                    "Root unauthorized for Gamebooster.")
            if (isRunning()) reuseExistingDaemon(DaemonOwner.ROOT)?.let { return@withContext it }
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
                if (!started.isSuccess) return@withContext MasterDaemonStart.Failure(
                    started.failureReason ?: started.stderr.take(512).ifBlank {
                        "Root could not deploy and start daemon."
                    },
                )
                val ready = waitUntilReady(DaemonOwner.ROOT)
                if (ready != null) MasterDaemonStart.Spawned(null, ready.status)
                else MasterDaemonStart.Failure(
                    "ROOT daemon did not confirm its identity on the authorized socket.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MasterDaemonStart.Failure(
                    "Root deployment unavailable: ${e.javaClass.simpleName}")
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
                "Connect Gamebooster ADB bridge first.")
        if (connected.port !in 1024..65535)
            return@withContext MasterDaemonStart.Failure("Invalid ADB port.")
        reuseExistingDaemon(DaemonOwner.SHELL)?.let { return@withContext it }
        val uid = Process.myUid()
        if (uid < 10000) return@withContext MasterDaemonStart.Failure("Invalid UID.")
        val verified = try {
            bundle.extractForDevice()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            return@withContext MasterDaemonStart.BinaryUntrusted
        } catch (_: Exception) {
            return@withContext MasterDaemonStart.BinaryMissing
        }

        val directory = "/data/local/tmp/gamebooster_adb_$uid"
        val executable = "$directory/gb_masterd_${verified.abi}"
        val temp = "$directory/.gb_masterd_${verified.sha256.take(16)}.pending"
        try {
            val session = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                tls.connectSession(connected.port)
            } else {
                nativeAdb.connectLegacyLoopback(connected.port, 5_000)
            }
            session.use { adb ->
                val identity = AdbShellV2.executeAdbShellV2Command(adb, "id -u", 5_000L)
                if (identity.exitCode != 0 || identity.stdout.trim() != "2000") {
                    pairing.invalidateVerifiedConnection(connected.port,
                        "ADB transport lost uid=2000 identity.",
                        authorizationRevoked = true)
                    return@withContext MasterDaemonStart.Failure(
                        "ADB transport is not authenticated as shell.")
                }
                val nativeCandidate = if (verified.inNativeLibDir) verified.file.absolutePath else null
                val nativeVerified = if (nativeCandidate != null) {
                    val check = AdbShellV2.executeAdbShellV2Command(
                        adb,
                        "sha256sum ${quote(nativeCandidate)}",
                        10_000L,
                    )
                    check.exitCode == 0 && matchesSha(check.stdout, verified.sha256, nativeCandidate)
                } else {
                    false
                }
                val launchTarget = if (nativeVerified && nativeCandidate != null) {
                    nativeCandidate
                } else {
                    val prepared = AdbShellV2.executeAdbShellV2Command(adb,
                        "umask 077 && test ! -L ${quote(directory)} && " +
                        "mkdir -p ${quote(directory)} && " +
                        "chmod 700 ${quote(directory)}", 10_000L)
                    if (prepared.exitCode != 0)
                        return@withContext MasterDaemonStart.Failure(
                            "Shell could not create a private directory.")
                    sync.push(adb, verified.file, temp)
                    val staged = AdbShellV2.executeAdbShellV2Command(adb,
                        "chmod 700 ${quote(temp)} && sha256sum ${quote(temp)}",
                        10_000L)
                    if (staged.exitCode != 0 ||
                        !matchesSha(staged.stdout, verified.sha256, temp))
                        return@withContext MasterDaemonStart.Failure(
                            "ADB transfer failed SHA-256 verification.")
                    val installed = AdbShellV2.executeAdbShellV2Command(adb,
                        "mv -f ${quote(temp)} ${quote(executable)} && " +
                        "chmod 700 ${quote(executable)} && " +
                        "sha256sum ${quote(executable)}", 10_000L)
                    if (installed.exitCode != 0 ||
                        !matchesSha(installed.stdout, verified.sha256, executable))
                        return@withContext MasterDaemonStart.Failure(
                            "Could not verify the binary installed via ADB.")
                    executable
                }
                if (isRunning()) reuseExistingDaemon(DaemonOwner.SHELL)?.let { return@withContext it }
                val started = AdbShellV2.executeAdbShellV2Command(adb,
                    "(nohup ${quote(launchTarget)} --client-uid $uid </dev/null >/dev/null 2>&1 || " +
                        "${quote(launchTarget)} --client-uid $uid </dev/null >/dev/null 2>&1) &", 10_000L)
                if (started.exitCode != 0)
                    return@withContext MasterDaemonStart.Failure(
                        "Shell did not start the daemon.")
                val ready = waitUntilReady(DaemonOwner.SHELL)
                if (ready != null) MasterDaemonStart.Spawned(null, ready.status)
                else MasterDaemonStart.Failure(
                    "ADB daemon did not confirm its identity on the authorized socket.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pairing.invalidateVerifiedConnection(connected.port,
                "ADB session is no longer verified.")
            MasterDaemonStart.Failure(
                "ADB connection failure: ${e.javaClass.simpleName}")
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

    private suspend fun reuseExistingDaemon(expected: DaemonOwner): MasterDaemonStart? =
        when (val current = inspectExistingDaemon()) {
            is ExistingDaemon.Present -> if (current.owner == expected) {
                MasterDaemonStart.Spawned(null, current.status)
            } else {
                MasterDaemonStart.Failure(
                    if (expected == DaemonOwner.ROOT) {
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

    private suspend fun inspectExistingDaemon(): ExistingDaemon = try {
        val reply = socket.status()
        if (!reply.successful) {
            ExistingDaemon.Blocked("Daemon socket rejected identity query.")
        } else {
            when (val owner = DaemonEndpointContract.owner(reply.message)) {
                DaemonOwner.UNKNOWN -> ExistingDaemon.Blocked(
                    "Daemon did not confirm a verifiable ROOT or shell identity.",
                )
                else -> ExistingDaemon.Present(owner, reply.message)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        when (DaemonEndpointContract.socketFailure(failure)) {
            DaemonSocketFailure.NOT_RUNNING -> ExistingDaemon.Absent
            DaemonSocketFailure.ACCESS_DENIED -> ExistingDaemon.Blocked(
                "Android/SELinux denied access to the daemon socket. " +
                    "Will not attempt to start another process or change permissions.",
            )
            DaemonSocketFailure.UNVERIFIED -> ExistingDaemon.Blocked(
                "Could not verify daemon: ${failure.javaClass.simpleName}",
            )
        }
    }

    private suspend fun waitUntilReady(expectedOwner: DaemonOwner): ExistingDaemon.Present? {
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

    private fun matchesSha(output: String, expected: String, path: String): Boolean {
        val line = output.trim().lineSequence().lastOrNull()?.trim() ?: return false
        val digest = line.take(64)
        val rest = line.drop(64).trimStart().removePrefix("*")
        return digest.equals(expected, ignoreCase = true) && rest == path
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private companion object {
        val SUPPORTED_DAEMON_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    }
}
