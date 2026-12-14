package com.thapp.gamebooster.infrastructure.adb_wireless

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Base64
import androidx.annotation.StringRes
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ads.vip.VipManager
import com.thapp.gamebooster.core.net.VipTunnelDecision
import com.thapp.gamebooster.core.net.vipTunnelDecision
import com.thapp.gamebooster.infrastructure.adb_wireless.handoff.AdbShellBridgeRegistry
import com.thapp.gamebooster.privileged.adb.AdbShellBootstrapper
import com.thapp.gamebooster.session.GameSessionManager
import com.thapp.gamebooster.session.SessionState
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val MIN_ADB_TCP_PORT = 1_024
private const val MAX_ADB_TCP_PORT = 65_535
private const val CONNECTED_POLL_INTERVAL_MS = 4_000L
private const val IDLE_POLL_INTERVAL_MS = 15_000L
private const val SHELL_TOKEN_BYTES = 32
private const val SHELL_BINDER_HANDSHAKE_TIMEOUT_MS = 12_000L
private const val ANDROID_SHELL_UID = 2_000
private const val MAX_SHELL_CAPABILITIES = 32
private const val MAX_BOOTSTRAP_RETRIES = 4
private const val MAX_BOOTSTRAP_BACKOFF_MS = 20_000L
private const val BASE_BOOTSTRAP_BACKOFF_MS = 800L
private const val DISCOVERY_CLIENT_ID = "adb_tunnel_orchestrator"

sealed interface AdbTunnelState {
    data object Inactive : AdbTunnelState
    data object VipRequired : AdbTunnelState
    data object PairingRequired : AdbTunnelState
    data class Starting(val port: Int) : AdbTunnelState
    data class Ready(val port: Int, val generation: Long, val capabilities: List<String>) : AdbTunnelState
    data class VipGrace(val gamePackage: String) : AdbTunnelState
    data class Recovering(val attempt: Int) : AdbTunnelState
    data class RestorationPending(val reason: String) : AdbTunnelState
    data class Failed(val reason: String) : AdbTunnelState
}

@Singleton
class AdbTunnelOrchestrator @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val pairing: RemoteInputPairingService,
    private val discovery: AdbMdnsDiscoveryManager,
    private val bootstrapper: AdbShellBootstrapper,
    private val sessions: GameSessionManager,
    private val vip: VipManager,
    private val applicationScope: CoroutineScope,
) {
    private val mutex = Mutex()
    private val stateMutable = MutableStateFlow<AdbTunnelState>(AdbTunnelState.Inactive)
    val state = stateMutable.asStateFlow()
    private val random = SecureRandom()
    @Volatile private var requested = false
    @Volatile private var desiredPort: Int? = null
    @Volatile private var bootstrapping = false
    private var retryAttempt = 0
    private var retryJob: Job? = null
    private var vipBacked = false

    internal fun getString(@StringRes resId: Int, vararg formatArgs: Any): String =
        context.getStringOrFormat(resId, *formatArgs)

    init {
        applicationScope.launch(Dispatchers.IO) {
            AdbShellBridgeRegistry.service.collect { binder ->
                if (binder == null) scheduleRecovery()
            }
        }
        applicationScope.launch(Dispatchers.IO) {
            sessions.sessionState.collect {
                if (requested) reconcileSession()
            }
        }
        applicationScope.launch(Dispatchers.IO) {
            discovery.services
                .map { services ->
                    services.asReversed().asSequence()
                        .filterNot { it.pairing }
                        .map { it.port }
                        .firstOrNull { it in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT }
                }
                .distinctUntilChanged()
                .collect { available ->
                    if (available == null) return@collect
                    mutex.withLock {
                        if (!requested || bootstrapping ||
                            AdbShellBridgeRegistry.service.value != null ||
                            available == desiredPort ||
                            pairing.isOperationInProgress()
                        ) {
                            return@withLock
                        }
                        if (reconnectAdb(available)) {
                            desiredPort = available
                            retryAttempt = 0
                            bootstrapLocked(available)
                        }
                    }
                }
        }
        applicationScope.launch(Dispatchers.IO) {
            while (isActive) {
                if (requested || stateMutable.value is AdbTunnelState.RestorationPending) {
                    reconcileSession()
                    delay(CONNECTED_POLL_INTERVAL_MS)
                } else {
                    delay(IDLE_POLL_INTERVAL_MS)
                }
            }
        }
    }

    suspend fun verifyActiveTunnel(): AdbTunnelState.Ready? = withContext(Dispatchers.IO) {
        val service = AdbShellBridgeRegistry.service.value ?: return@withContext null
        val alive = runCatching {
            val gen = service.sessionGeneration
            service.asBinder().isBinderAlive &&
                service.serverUid == ANDROID_SHELL_UID &&
                service.ping(gen)
        }.getOrDefault(false)
        if (!alive) return@withContext null
        mutex.withLock {
            val current = stateMutable.value
            if (current is AdbTunnelState.Ready) {
                current
            } else {
                readyFrom(service).also {
                    if (current !is AdbTunnelState.RestorationPending && current !is AdbTunnelState.VipGrace) {
                        stateMutable.value = it
                    }
                }
            }
        }
    }

    private fun readyFrom(
        service: com.thapp.gamebooster.privileged.adb.IAdbPrivilegedService,
    ) = AdbTunnelState.Ready(
        desiredPort ?: pairing.lastVerifiedPort() ?: 0,
        runCatching { service.sessionGeneration }.getOrDefault(0L),
        runCatching { service.capabilities.toList().take(MAX_SHELL_CAPABILITIES) }.getOrDefault(emptyList()),
    )

    suspend fun connectAfterVerifiedPairing(port: Int): Boolean = mutex.withLock {
        require(port in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT)
        val paired = pairing.pairingState.value as? AdbPairingState.Connected
        if (paired?.port != port) {
            stateMutable.value = AdbTunnelState.PairingRequired
            return@withLock false
        }
        val existing = AdbShellBridgeRegistry.service.value
        if (existing != null) {
            val alive = withContext(Dispatchers.IO) {
                runCatching {
                    val gen = existing.sessionGeneration
                    existing.asBinder().isBinderAlive &&
                        existing.serverUid == ANDROID_SHELL_UID &&
                        existing.ping(gen)
                }.getOrDefault(false)
            }
            if (alive) {
                requested = true
                desiredPort = port
                val current = stateMutable.value
                if (current !is AdbTunnelState.Ready && current !is AdbTunnelState.VipGrace) {
                    val gen = runCatching { existing.sessionGeneration }.getOrDefault(0L)
                    val caps = runCatching {
                        existing.capabilities.toList().take(MAX_SHELL_CAPABILITIES)
                    }.getOrDefault(emptyList())
                    stateMutable.value = AdbTunnelState.Ready(port, gen, caps)
                }
                return@withLock true
            }
        }
        requested = true
        desiredPort = port
        retryJob?.cancel()
        retryJob = null
        retryAttempt = 0
        discovery.start(DISCOVERY_CLIENT_ID)
        bootstrapLocked(port)
    }

    private suspend fun bootstrapLocked(port: Int): Boolean {
        if (!requested || bootstrapping) return false
        bootstrapping = true
        stateMutable.value = AdbTunnelState.Starting(port)
        val tokenBytes = ByteArray(SHELL_TOKEN_BYTES)
        random.nextBytes(tokenBytes)
        val token = try {
            Base64.encodeToString(tokenBytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        } finally {
            tokenBytes.fill(0)
        }
        val generation = AdbShellBridgeRegistry.expect(token)
        return try {
            val apk = context.applicationInfo.sourceDir
                ?: error("Installed APK path is unavailable")
            val started = bootstrapper.launch(
                port,
                apk,
                Process.myUid(),
                generation,
                token,
            )
            check(started) { "ADB rejected the shell bootstrap" }
            val connected = withTimeoutOrNull(SHELL_BINDER_HANDSHAKE_TIMEOUT_MS) {
                AdbShellBridgeRegistry.service.filterNotNull().first {
                    it.sessionGeneration == generation &&
                        it.serverUid == ANDROID_SHELL_UID &&
                        it.ping(generation)
                }
            } ?: error("Timed out awaiting authenticated shell Binder")
            val capabilities = connected.capabilities.toList().take(MAX_SHELL_CAPABILITIES)
            retryAttempt = 0
            stateMutable.value = AdbTunnelState.Ready(port, generation, capabilities)
            true
        } catch (cancelled: CancellationException) {
            AdbShellBridgeRegistry.revokeShellBridge()
            throw cancelled
        } catch (error: Exception) {
            AdbShellBridgeRegistry.revokeShellBridge()
            stateMutable.value = AdbTunnelState.Failed(
                context.getString(R.string.adb_tunnel_bootstrap_failed, error.javaClass.simpleName),
            )
            false
        } finally {
            bootstrapping = false
        }
    }

    suspend fun disconnect(): Boolean = mutex.withLock { shutdownLocked(AdbTunnelState.Inactive) }

    suspend fun onGameSessionServiceFinished() = mutex.withLock {
        rollbackLocked()
    }

    private suspend fun reconcileSession() {
        val verifiedVipNow = vip.isVipEffectiveAfterRestore()
        mutex.withLock {
            val game = when (val session = sessions.sessionState.value) {
                is SessionState.Active -> session.packageName
                is SessionState.Ending -> session.packageName
                SessionState.Idle -> null
            }
            if (game == null && stateMutable.value is AdbTunnelState.RestorationPending) rollbackLocked()
            applyVipDecisionLocked(verifiedVipNow, game)
        }
    }

    private fun applyVipDecisionLocked(verifiedVipNow: Boolean, game: String?) {
        val current = stateMutable.value
        if (verifiedVipNow && (current is AdbTunnelState.Ready || current is AdbTunnelState.VipGrace)) {
            vipBacked = true
        }
        if (!requested || !vipBacked || bootstrapping) return
        when (vipTunnelDecision(verifiedVipNow, game != null)) {
            VipTunnelDecision.KEEP_ACTIVE -> if (current is AdbTunnelState.VipGrace) {
                AdbShellBridgeRegistry.service.value?.let { stateMutable.value = readyFrom(it) }
            }
            VipTunnelDecision.GRACE_UNTIL_SESSION_END -> when {
                current is AdbTunnelState.Ready && game != null ->
                    stateMutable.value = AdbTunnelState.VipGrace(game)
                current is AdbTunnelState.VipGrace && current.gamePackage != game ->
                    shutdownLocked(AdbTunnelState.VipRequired)
            }
            VipTunnelDecision.STOP -> shutdownLocked(AdbTunnelState.VipRequired)
        }
    }

    private fun shutdownLocked(finalState: AdbTunnelState): Boolean {
        requested = false
        vipBacked = false
        retryJob?.cancel()
        retryJob = null
        retryAttempt = 0
        desiredPort = null
        discovery.stop(DISCOVERY_CLIENT_ID)
        val result = restoreAndShutdownLocked()
        if (result) stateMutable.value = finalState
        return result
    }

    private fun rollbackLocked(): Boolean {
        val binder = AdbShellBridgeRegistry.service.value ?: return true
        val success = runCatching { binder.rollbackAll() }.getOrDefault(false)
        if (success) {
            if (stateMutable.value is AdbTunnelState.RestorationPending) {
                stateMutable.value = readyFrom(binder)
            }
        } else {
            stateMutable.value = AdbTunnelState.RestorationPending(
                context.getString(R.string.adb_tunnel_restore_unconfirmed),
            )
        }
        return success
    }

    private fun restoreAndShutdownLocked(): Boolean {
        val binder = AdbShellBridgeRegistry.service.value
        if (binder == null) {
            AdbShellBridgeRegistry.revokeShellBridge()
            return true
        }
        if (!rollbackLocked()) return false
        val stopped = runCatching {
            binder.shutdownServer(binder.sessionGeneration)
        }.getOrDefault(false)
        if (stopped) {
            AdbShellBridgeRegistry.revokeShellBridge()
            return true
        }
        stateMutable.value = AdbTunnelState.RestorationPending(
            context.getString(R.string.adb_tunnel_shutdown_unconfirmed),
        )
        return false
    }

    private fun canRecoverLocked(): Boolean =
        requested && !bootstrapping && AdbShellBridgeRegistry.service.value == null

    private suspend fun nextRecoveryAttemptLocked(): Int {
        if (!canRecoverLocked()) return -1
        if (retryAttempt >= MAX_BOOTSTRAP_RETRIES) {
            stateMutable.value = AdbTunnelState.Failed(
                context.getString(R.string.adb_tunnel_recovery_stopped, MAX_BOOTSTRAP_RETRIES),
            )
            return -1
        }
        val nextAttempt = ++retryAttempt
        stateMutable.value = AdbTunnelState.Recovering(nextAttempt)
        return nextAttempt
    }

    private suspend fun attemptRecoveryLocked(): Boolean? {
        if (!canRecoverLocked()) return null
        if (pairing.isOperationInProgress()) return false
        val discoveredPort = discovery.services.value.asReversed()
            .asSequence()
            .filterNot { it.pairing }
            .map { it.port }
            .firstOrNull { it in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT }
        val port = discoveredPort ?: desiredPort ?: return null
        val verified = try {
            reconnectAdb(port)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!verified) {
            if (pairing.isOperationInProgress()) return false
            stateMutable.value = AdbTunnelState.PairingRequired
            return null
        }
        desiredPort = port
        return bootstrapLocked(port)
    }

    private suspend fun scheduleRecovery() = mutex.withLock {
        if (!canRecoverLocked() || retryJob?.isActive == true) {
            return@withLock
        }
        retryJob = applicationScope.launch(Dispatchers.IO) {
            while (isActive) {
                val attempt = mutex.withLock { nextRecoveryAttemptLocked() }
                if (attempt <= 0) return@launch
                delay(minOf(MAX_BOOTSTRAP_BACKOFF_MS, BASE_BOOTSTRAP_BACKOFF_MS shl (attempt - 1)))
                val recovered = mutex.withLock { attemptRecoveryLocked() }
                if (recovered == null || recovered) return@launch
            }
        }
    }

    private suspend fun reconnectAdb(port: Int): Boolean =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            pairing.connectLegacyExplicitly(port)
        } else {
            pairing.connectExplicitly(port)
        }
}
