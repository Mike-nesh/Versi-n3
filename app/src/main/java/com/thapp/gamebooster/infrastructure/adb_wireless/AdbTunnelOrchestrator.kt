package com.thapp.gamebooster.infrastructure.adb_wireless

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.annotation.StringRes
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ads.vip.VipManager
import com.thapp.gamebooster.core.command.TuningSpec
import com.thapp.gamebooster.core.net.VipTunnelDecision
import com.thapp.gamebooster.core.net.vipTunnelDecision
import com.thapp.gamebooster.infrastructure.root.RootCatalogWhitelist
import com.thapp.gamebooster.privileged.adb.NativeAdbCore
import com.thapp.gamebooster.privileged.command.CommandArguments
import com.thapp.gamebooster.privileged.command.CommandResult
import com.thapp.gamebooster.privileged.command.CommandValidator
import com.thapp.gamebooster.privileged.command.ExecutionChannel
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.privileged.security.GameIntegrityGuard
import com.thapp.gamebooster.session.GameSessionManager
import com.thapp.gamebooster.session.SessionState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MIN_ADB_TCP_PORT = 1_024
private const val MAX_ADB_TCP_PORT = 65_535
private const val CONNECTED_POLL_INTERVAL_MS = 4_000L
private const val IDLE_POLL_INTERVAL_MS = 15_000L
private const val MAX_BOOTSTRAP_RETRIES = 4
private const val MAX_BOOTSTRAP_BACKOFF_MS = 20_000L
private const val BASE_BOOTSTRAP_BACKOFF_MS = 800L
private const val MAX_TIMEOUT_MILLIS = 30_000L
private const val SHELL_OP_TIMEOUT_MS = 4_000L
private const val THERMAL_OUTPUT_LIMIT = 65_536
private const val DISCOVERY_CLIENT_ID = "adb_tunnel_orchestrator"
private const val SHELL_JOURNAL_PREFS = "gb_rust_adb_shell_journal_v1"
private const val NO_DISPLAY_MODE = "none"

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
    private val nativeAdb: NativeAdbCore,
    private val pairing: RemoteInputPairingService,
    private val discovery: AdbMdnsDiscoveryManager,
    private val integrityGuard: GameIntegrityGuard,
    private val sessions: GameSessionManager,
    private val vip: VipManager,
    private val applicationScope: CoroutineScope,
) {
    private val mutex = Mutex()
    private val journalMutex = Mutex()
    private val journalPrefs by lazy {
        context.getSharedPreferences(SHELL_JOURNAL_PREFS, Context.MODE_PRIVATE)
    }
    private val stateMutable = MutableStateFlow<AdbTunnelState>(AdbTunnelState.Inactive)
    val state = stateMutable.asStateFlow()

    @Volatile private var requested = false
    @Volatile private var desiredPort: Int? = null
    @Volatile private var starting = false
    private var retryAttempt = 0
    private var retryJob: Job? = null
    private var vipBacked = false

    internal fun getString(@StringRes resId: Int, vararg formatArgs: Any): String =
        if (formatArgs.isEmpty()) context.getString(resId)
        else context.getString(resId, *formatArgs)

    init {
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
                        if (!requested || starting || nativeAdb.isConnected() ||
                            available == desiredPort || pairing.isOperationInProgress()
                        ) {
                            return@withLock
                        }
                        if (reconnectAdb(available)) {
                            desiredPort = available
                            retryAttempt = 0
                            activateSessionLocked(available)
                        }
                    }
                }
        }
        applicationScope.launch(Dispatchers.IO) {
            while (isActive) {
                if (requested || stateMutable.value is AdbTunnelState.RestorationPending) {
                    reconcileSession()
                    if (requested && !starting && !nativeAdb.isConnected()) {
                        scheduleRecovery()
                    }
                    delay(CONNECTED_POLL_INTERVAL_MS)
                } else {
                    delay(IDLE_POLL_INTERVAL_MS)
                }
            }
        }
    }

    fun isConnected(): Boolean = nativeAdb.isConnected()

    suspend fun isTunnelTransportOperational(): Boolean = withContext(Dispatchers.IO) {
        nativeAdb.isConnected() && nativeAdb.activeGeneration() > 0L
    }

    internal fun isTargetingBlocked(command: SystemCommand): Boolean =
        integrityGuard.evaluateTargeting(command, context.packageName) != null

    suspend fun execute(
        command: SystemCommand,
        timeoutMillis: Long,
        channel: ExecutionChannel,
    ): CommandResult = withContext(Dispatchers.IO) {
        require(timeoutMillis in 1L..MAX_TIMEOUT_MILLIS)
        require(channel in setOf(ExecutionChannel.SHELL_LEGACY, ExecutionChannel.SHELL_TLS))
        val started = SystemClock.elapsedRealtime()
        integrityGuard.evaluateTargeting(command, context.packageName)?.let {
            return@withContext failure(command, channel, started, it.reason(context))
        }
        if (command.requiresRoot) {
            return@withContext failure(command, channel, started, "root-only-command")
        }
        val allowed = if (command.isMutation) {
            RootCatalogWhitelist.canMutate(command)
        } else {
            RootCatalogWhitelist.canRead(command)
        }
        if (!allowed) {
            return@withContext failure(command, channel, started, "operation-not-allowed")
        }
        if (!nativeAdb.isConnected()) {
            return@withContext failure(
                command,
                channel,
                started,
                context.getString(R.string.detection_adb_tunnel_not_connected),
            )
        }

        val shellLine = renderShellCommand(command)
            ?: return@withContext failure(
                command,
                channel,
                started,
                context.getString(R.string.detection_adb_tunnel_no_typed_exec),
            )

        val result = nativeAdb.execShell(
            command = shellLine,
            timeoutMillis = timeoutMillis.coerceIn(250L, MAX_TIMEOUT_MILLIS),
            maxOutputBytes = 65_536,
        )
        when {
            result.isTransportOk -> CommandResult(
                command = command,
                renderedCommand = command.description,
                exitCode = result.exitCode,
                stdout = result.stdout,
                stderr = result.stderr,
                timedOut = false,
                durationMillis = SystemClock.elapsedRealtime() - started,
                channel = channel,
                failureReason = null,
            )
            result.timedOut -> failure(
                command,
                channel,
                started,
                context.getString(R.string.detection_adb_tunnel_timeout),
                timedOut = true,
            )
            else -> {
                if (result.statusCode == NativeAdbCore.ERR_STREAM_CLOSED && requested) {
                    applicationScope.launch(Dispatchers.IO) { scheduleRecovery() }
                }
                failure(
                    command,
                    channel,
                    started,
                    context.getString(
                        R.string.detection_adb_tunnel_unavailable,
                        "RustAdb",
                        "code=${result.statusCode}",
                    ),
                )
            }
        }
    }

    suspend fun readThermalSnapshot(): List<String> = withContext(Dispatchers.IO) {
        if (!nativeAdb.isConnected()) return@withContext emptyList()
        val lines = mutableListOf<String>()
        val hal = nativeAdb.execShell("dumpsys thermalservice", 3_000L, THERMAL_OUTPUT_LIMIT)
        if (hal.isSuccess) {
            val section = hal.stdout.substringAfter("Current temperatures from HAL:", hal.stdout)
                .substringBefore("Current cooling devices")
            Regex("mValue=(-?[0-9.]+), mType=([01]),").findAll(section).take(32).forEach { m ->
                val kind = if (m.groupValues[2] == "0") "cpu" else "gpu"
                lines += "hal:$kind=${m.groupValues[1]}"
            }
        }
        val zones = nativeAdb.execShell(
            "for z in /sys/class/thermal/thermal_zone*; do " +
                "t=\$(cat \"\$z/type\" 2>/dev/null); v=\$(cat \"\$z/temp\" 2>/dev/null); " +
                "[ -n \"\$v\" ] && echo \"\${z##*/}:\${t:-unknown}=\$v\"; done",
            3_000L,
            THERMAL_OUTPUT_LIMIT,
        )
        if (zones.isSuccess) {
            zones.stdout.lineSequence().map(String::trim).filter(String::isNotEmpty).take(128).forEach {
                lines += it
            }
        }
        lines
    }

    suspend fun setGameMode(packageName: String, mode: Int): Boolean = journalMutex.withLock {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            !CommandValidator.validatePackage(packageName) ||
            mode !in 1..4 || !nativeAdb.isConnected()
        ) {
            return@withLock false
        }
        val currentOut = nativeAdb.execShell("cmd game get-mode ${quote(packageName)}", SHELL_OP_TIMEOUT_MS)
        val currentMode = Regex("\\b([0-4])\\b").find(currentOut.stdout)?.groupValues?.get(1)?.toIntOrNull()
            ?: return@withLock false
        val editor = journalPrefs.edit()
        if (!journalPrefs.contains("gameModeBefore")) {
            editor.putString("gamePkg", packageName)
            editor.putInt("gameModeBefore", currentMode)
        } else if (journalPrefs.getString("gamePkg", null) != packageName) {
            return@withLock false
        }
        editor.putInt("gameModeApplied", mode).putBoolean("pending", true)
        if (!editor.commit()) return@withLock false

        val applied = nativeAdb.execShell(
            "cmd game mode $mode ${quote(packageName)}",
            SHELL_OP_TIMEOUT_MS,
        )
        applied.isSuccess
    }

    suspend fun setAnimationScales(scales: List<Float>): Boolean = journalMutex.withLock {
        if (scales.size != 3 || scales.any { !it.isFinite() || it !in 0f..1f } || !nativeAdb.isConnected()) {
            return@withLock false
        }
        val keys = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
        val before = keys.map { key ->
            val res = nativeAdb.execShell("settings get global $key", SHELL_OP_TIMEOUT_MS)
            res.stdout.trim().toFloatOrNull() ?: 1.0f
        }
        val editor = journalPrefs.edit()
        if (!journalPrefs.contains("animBefore0")) {
            before.forEachIndexed { idx, v -> editor.putFloat("animBefore$idx", v) }
        }
        scales.forEachIndexed { idx, v -> editor.putFloat("animApplied$idx", v) }
        editor.putBoolean("pending", true)
        if (!editor.commit()) return@withLock false

        keys.indices.all { idx ->
            nativeAdb.execShell("settings put global ${keys[idx]} ${scales[idx]}", SHELL_OP_TIMEOUT_MS).isSuccess
        }
    }

    suspend fun setGameFps(packageName: String, fps: Int): Boolean = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            !CommandValidator.validatePackage(packageName) ||
            fps !in 24..240 || !nativeAdb.isConnected()
        ) {
            return@withContext false
        }
        val previous = nativeAdb.execShell(
            "device_config get game_overlay ${quote(packageName)}",
            SHELL_OP_TIMEOUT_MS,
        )
        if (!previous.isSuccess) return@withContext false
        val merged = runCatching {
            TuningSpec.mergeOverlay(previous.stdout.trim(), 2, null, fps)
        }.getOrNull() ?: return@withContext false
        nativeAdb.execShell(
            "device_config put game_overlay ${quote(packageName)} ${quote(merged)}",
            SHELL_OP_TIMEOUT_MS,
        ).isSuccess
    }

    suspend fun setFixedPerformanceMode(enabled: Boolean): Boolean = journalMutex.withLock {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !nativeAdb.isConnected()) {
            return@withLock false
        }
        if (enabled) {
            if (!journalPrefs.edit()
                    .putBoolean("fixedPerformance", true)
                    .putBoolean("pending", true)
                    .commit()
            ) {
                return@withLock false
            }
        }
        val value = if (enabled) "true" else "false"
        nativeAdb.execShell(
            "cmd power set-fixed-performance-mode-enabled $value",
            SHELL_OP_TIMEOUT_MS,
        ).isSuccess
    }

    suspend fun setPreferredDisplayMode(
        displayId: Int,
        width: Int,
        height: Int,
        refreshRate: Float,
    ): Boolean = journalMutex.withLock {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            displayId !in 0..16 || width <= 0 || height <= 0 ||
            !refreshRate.isFinite() || refreshRate <= 0f || !nativeAdb.isConnected()
        ) {
            return@withLock false
        }
        if (!journalPrefs.contains("displayBefore")) {
            val prevOut = nativeAdb.execShell(
                "cmd display get-user-preferred-display-mode $displayId",
                SHELL_OP_TIMEOUT_MS,
            )
            if (!prevOut.isSuccess) return@withLock false
            val raw = prevOut.stdout.substringAfter("User preferred display mode:", "").trim()
            val prevValue = if (raw == "null" || raw.isEmpty()) NO_DISPLAY_MODE else raw
            if (!journalPrefs.edit()
                    .putInt("displayId", displayId)
                    .putString("displayBefore", prevValue)
                    .putBoolean("pending", true)
                    .commit()
            ) {
                return@withLock false
            }
        }
        nativeAdb.execShell(
            "cmd display set-user-preferred-display-mode $width $height ${refreshRate.roundToInt()} $displayId",
            SHELL_OP_TIMEOUT_MS,
        ).isSuccess
    }

    suspend fun trimBackgroundProcesses(pressureLevel: Int): Boolean = withContext(Dispatchers.IO) {
        if (pressureLevel !in 5..80 || !nativeAdb.isConnected()) return@withContext false
        val caches = nativeAdb.execShell("pm trim-caches 256M", SHELL_OP_TIMEOUT_MS).isSuccess
        val killed = if (pressureLevel >= 40) {
            nativeAdb.execShell("am kill-all", SHELL_OP_TIMEOUT_MS).isSuccess
        } else {
            true
        }
        caches && killed
    }

    fun hasPendingShellSession(): Boolean = journalPrefs.getBoolean("pending", false)

    suspend fun finishShellSession(): Boolean = rollbackShellJournal()

    suspend fun verifyActiveTunnel(): AdbTunnelState.Ready? = withContext(Dispatchers.IO) {
        if (!nativeAdb.isConnected()) return@withContext null
        val verified = nativeAdb.verifyConnection().verified
        if (!verified) return@withContext null
        mutex.withLock {
            val current = stateMutable.value
            if (current is AdbTunnelState.Ready) {
                current
            } else {
                readyFromNative().also {
                    if (current !is AdbTunnelState.RestorationPending && current !is AdbTunnelState.VipGrace) {
                        stateMutable.value = it
                    }
                }
            }
        }
    }

    suspend fun connectAfterVerifiedPairing(port: Int): Boolean = mutex.withLock {
        require(port in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT)
        val paired = pairing.pairingState.value as? AdbPairingState.Connected
        if (paired?.port != port) {
            stateMutable.value = AdbTunnelState.PairingRequired
            return@withLock false
        }
        requested = true
        desiredPort = port
        retryJob?.cancel()
        retryJob = null
        retryAttempt = 0
        discovery.start(DISCOVERY_CLIENT_ID)
        activateSessionLocked(port)
    }

    private suspend fun activateSessionLocked(port: Int): Boolean {
        if (!requested || starting) return false
        starting = true
        stateMutable.value = AdbTunnelState.Starting(port)
        return try {
            val live = nativeAdb.isConnected() && nativeAdb.activePort() == port &&
                nativeAdb.verifyConnection().verified
            if (!live) {
                val reconnected = reconnectAdb(port)
                if (!reconnected || !nativeAdb.isConnected()) {
                    stateMutable.value = AdbTunnelState.Failed(
                        context.getString(R.string.adb_tunnel_bootstrap_failed, "RustAdb"),
                    )
                    return false
                }
            }
            retryAttempt = 0
            stateMutable.value = readyFromNative(port)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            stateMutable.value = AdbTunnelState.Failed(
                context.getString(R.string.adb_tunnel_bootstrap_failed, error.javaClass.simpleName),
            )
            false
        } finally {
            starting = false
        }
    }

    suspend fun disconnect(): Boolean = mutex.withLock { shutdownLocked(AdbTunnelState.Inactive) }

    suspend fun onGameSessionServiceFinished() {
        val ok = rollbackShellJournal()
        mutex.withLock {
            if (ok) {
                if (stateMutable.value is AdbTunnelState.RestorationPending && nativeAdb.isConnected()) {
                    stateMutable.value = readyFromNative()
                }
            } else {
                stateMutable.value = AdbTunnelState.RestorationPending(
                    context.getString(R.string.adb_tunnel_restore_unconfirmed),
                )
            }
        }
    }

    private suspend fun reconcileSession() {
        val verifiedVipNow = vip.isVipEffectiveAfterRestore()
        val needsPendingRollback = mutex.withLock {
            val game = activeGamePackage()
            game == null && stateMutable.value is AdbTunnelState.RestorationPending
        }
        if (needsPendingRollback) {
            val restored = rollbackShellJournal()
            mutex.withLock {
                if (restored && nativeAdb.isConnected() &&
                    stateMutable.value is AdbTunnelState.RestorationPending
                ) {
                    stateMutable.value = readyFromNative()
                }
            }
        }
        mutex.withLock {
            applyVipDecisionLocked(verifiedVipNow, activeGamePackage())
        }
    }

    private fun activeGamePackage(): String? = when (val session = sessions.sessionState.value) {
        is SessionState.Active -> session.packageName
        is SessionState.Ending -> session.packageName
        SessionState.Idle -> null
    }

    private suspend fun applyVipDecisionLocked(verifiedVipNow: Boolean, game: String?) {
        val current = stateMutable.value
        if (verifiedVipNow && (current is AdbTunnelState.Ready || current is AdbTunnelState.VipGrace)) {
            vipBacked = true
        }
        if (!requested || !vipBacked || starting) return
        when (vipTunnelDecision(verifiedVipNow, game != null)) {
            VipTunnelDecision.KEEP_ACTIVE -> if (current is AdbTunnelState.VipGrace && nativeAdb.isConnected()) {
                stateMutable.value = readyFromNative()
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

    private suspend fun shutdownLocked(finalState: AdbTunnelState): Boolean {
        requested = false
        vipBacked = false
        retryJob?.cancel()
        retryJob = null
        retryAttempt = 0
        desiredPort = null
        discovery.stop(DISCOVERY_CLIENT_ID)
        if (!rollbackShellJournal()) {
            stateMutable.value = AdbTunnelState.RestorationPending(
                context.getString(R.string.adb_tunnel_restore_unconfirmed),
            )
            return false
        }
        nativeAdb.disconnect()
        stateMutable.value = finalState
        return true
    }

    private suspend fun rollbackShellJournal(): Boolean = journalMutex.withLock {
        if (!journalPrefs.getBoolean("pending", false)) return@withLock true
        if (!nativeAdb.isConnected()) return@withLock false

        var ok = true
        val keys = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
        if (journalPrefs.contains("animBefore0")) {
            for (idx in keys.indices) {
                val before = journalPrefs.getFloat("animBefore$idx", 1.0f)
                val applied = journalPrefs.getFloat("animApplied$idx", -1f)
                val current = nativeAdb.execShell("settings get global ${keys[idx]}", SHELL_OP_TIMEOUT_MS)
                    .stdout.trim().toFloatOrNull()
                if (current != null && applied >= 0f && abs(current - applied) <= 0.002f) {
                    if (!nativeAdb.execShell("settings put global ${keys[idx]} $before", SHELL_OP_TIMEOUT_MS).isSuccess) {
                        ok = false
                    }
                }
            }
        }
        if (journalPrefs.contains("gameModeBefore")) {
            val pkg = journalPrefs.getString("gamePkg", null)
            val before = journalPrefs.getInt("gameModeBefore", -1)
            val applied = journalPrefs.getInt("gameModeApplied", -1)
            if (pkg != null && before >= 0 && applied >= 0) {
                val curOut = nativeAdb.execShell("cmd game get-mode ${quote(pkg)}", SHELL_OP_TIMEOUT_MS)
                val cur = Regex("\\b([0-4])\\b").find(curOut.stdout)?.groupValues?.get(1)?.toIntOrNull()
                if (cur == applied) {
                    if (!nativeAdb.execShell("cmd game mode $before ${quote(pkg)}", SHELL_OP_TIMEOUT_MS).isSuccess) {
                        ok = false
                    }
                }
            }
        }
        if (journalPrefs.getBoolean("fixedPerformance", false)) {
            if (!nativeAdb.execShell("cmd power set-fixed-performance-mode-enabled false", SHELL_OP_TIMEOUT_MS).isSuccess) {
                ok = false
            }
        }
        val displayBefore = journalPrefs.getString("displayBefore", null)
        if (displayBefore != null) {
            val displayId = journalPrefs.getInt("displayId", 0)
            val cmd = if (displayBefore == NO_DISPLAY_MODE) {
                "cmd display clear-user-preferred-display-mode $displayId"
            } else {
                "cmd display set-user-preferred-display-mode $displayBefore $displayId"
            }
            if (!nativeAdb.execShell(cmd, SHELL_OP_TIMEOUT_MS).isSuccess) {
                ok = false
            }
        }

        if (ok) {
            journalPrefs.edit().clear().commit()
        }
        ok
    }

    private fun readyFromNative(portOverride: Int? = null): AdbTunnelState.Ready =
        AdbTunnelState.Ready(
            port = portOverride ?: nativeAdb.activePort() ?: desiredPort ?: pairing.lastVerifiedPort() ?: 0,
            generation = nativeAdb.activeGeneration(),
            capabilities = supportedCapabilities(),
        )

    private fun supportedCapabilities(): List<String> = buildList {
        add("rust-adb-v1")
        add("typed-exec-v1")
        add("read-thermal")
        add("trim-background")
        add("animation-scales-rollback")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) add("fixed-performance-mode")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add("set-game-fps")
            add("game-mode-rollback")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add("preferred-display-mode")
    }

    private fun canRecoverLocked(): Boolean =
        requested && !starting && !nativeAdb.isConnected()

    private fun nextRecoveryAttemptLocked(): Int {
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
        return activateSessionLocked(port)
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

    private fun renderShellCommand(command: SystemCommand): String? {
        val args: List<String> = when (command) {
            is SystemCommand.ReadNode -> listOf("/system/bin/cat", command.path.value)
            is SystemCommand.ListNodes -> {
                val dir = command.directory
                val prefix = if (dir.absolute) "${dir.path}/" else ""
                return "ls -1 ${quote(dir.path)} | while IFS= read -r f; do echo ${quote(prefix)}\"\$f\"; done"
            }
            is SystemCommand.WifiControl -> when (command.action) {
                SystemCommand.WifiControl.Action.GET_SCAN_THROTTLE ->
                    listOf("/system/bin/cmd", "wifi", "get-scan-throttle")
                SystemCommand.WifiControl.Action.SET_SCAN_THROTTLE_ON ->
                    listOf("/system/bin/cmd", "wifi", "set-scan-throttle", "enabled")
                SystemCommand.WifiControl.Action.SET_SCAN_THROTTLE_OFF ->
                    listOf("/system/bin/cmd", "wifi", "set-scan-throttle", "disabled")
                else -> return null
            }
            is SystemCommand.MaintenanceAction -> when (command.kind) {
                SystemCommand.MaintenanceAction.Kind.TRIM_CACHED_MEM ->
                    listOf("/system/bin/am", "kill-all")
                SystemCommand.MaintenanceAction.Kind.COMPILE_SPEED_PROFILE ->
                    listOf("/system/bin/cmd", "package", "compile", "-m", "speed-profile", "-f", requireNotNull(command.pkg).value)
                else -> return null
            }
            is SystemCommand.ReadValue -> {
                val node = command.key as? com.thapp.gamebooster.privileged.command.SettingKey.Node
                if (node != null) {
                    listOf("/system/bin/cat", node.path.value)
                } else {
                    CommandArguments.of(command).let { list ->
                        listOf("/system/bin/${list[0]}") + list.drop(1)
                    }
                }
            }
            SystemCommand.HardwareInventory -> {
                val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
                val cpus = Runtime.getRuntime().availableProcessors()
                return "echo 'api=${Build.VERSION.SDK_INT}'; echo 'abi=$abi'; echo 'cpuCount=$cpus'; head -n 1 /proc/meminfo"
            }
            SystemCommand.RootVersion,
            is SystemCommand.ProcessAffinity,
            is SystemCommand.ProcessPriority,
            is SystemCommand.StartNativeDaemon,
            -> return null
            else -> runCatching {
                val list = CommandArguments.of(command)
                listOf("/system/bin/${list[0]}") + list.drop(1)
            }.getOrNull() ?: return null
        }
        return args.joinToString(" ", transform = ::quote)
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private fun failure(
        command: SystemCommand,
        channel: ExecutionChannel,
        started: Long,
        reason: String,
        timedOut: Boolean = false,
    ): CommandResult = CommandResult(
        command = command,
        renderedCommand = command.description,
        exitCode = -1,
        stdout = "",
        stderr = reason,
        timedOut = timedOut,
        durationMillis = SystemClock.elapsedRealtime() - started,
        channel = channel,
        failureReason = if (timedOut) null else reason,
    )
}
