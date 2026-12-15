package com.thapp.gamebooster.infrastructure.system_apis

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.net.AppNetRule
import com.thapp.gamebooster.engines.vpn.dns.DnsPrivacyPolicyRepository
import com.thapp.gamebooster.engines.vpn.policy.AppNetPolicyRepository
import com.thapp.gamebooster.engines.vpn.policy.HybridVpnRuntimeCertification
import com.thapp.gamebooster.engines.vpn.relay.NativeVpnCore
import com.thapp.gamebooster.engines.vpn.relay.NativeVpnMetrics
import com.thapp.gamebooster.engines.vpn.relay.UnderlayConnectivityMonitor
import com.thapp.gamebooster.session.GameSessionManager
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val LBVPN_MAX_AWAIT_TIMEOUT_MS = 15_000L
private const val LBVPN_DEFAULT_STOP_AWAIT_MS = 5_000L
private const val MAX_INTENT_PACKAGES = 200
private const val SHUTDOWN_PAIR_JOIN_COUNT = 2

@AndroidEntryPoint
@android.annotation.SuppressLint("UseKtx")
open class LoopbackVpnFirewallService : VpnService() {
    @Inject lateinit var sessions: GameSessionManager
    @Inject lateinit var dnsPrivacyPolicies: DnsPrivacyPolicyRepository
    @Inject lateinit var networkPolicies: AppNetPolicyRepository
    @Inject lateinit var runtimeCertification: HybridVpnRuntimeCertification

    internal val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal var sessionEndMonitor: Job? = null
    internal var hybridLaunch: Job? = null
    internal var metricsJob: Job? = null
    internal var underlayMonitor: UnderlayConnectivityMonitor? = null
    internal var hybridStarting = false
    internal var hybridModeActive = false
    internal var vpnInterface: ParcelFileDescriptor? = null
    internal var activeBlockedPackages: Set<String> = emptySet()
    internal var activeCapturedPackages: Set<String> = emptySet()
    @Volatile internal var generation = 0
    @Volatile internal var nativeEngineHandle: Long = 0L
    internal var commandRevision = 0L

    internal fun createVpnBuilder(): Builder = Builder()

    internal fun updateVpnStatus(transform: (VpnFirewallStatus) -> VpnFirewallStatus) {
        mutableStatus.update(transform)
    }

    internal fun publishEngineMetrics(myGeneration: Int, metrics: NativeVpnMetrics) {
        if (myGeneration != generation) return
        mutableStatus.update {
            if (!it.running) it else it.copy(
                refusedConnections = metrics.refusedPackets,
                droppedPackets = metrics.droppedPackets,
                inspectedBytes = metrics.tunBytes,
                ipv4Packets = metrics.ipv4Packets,
                ipv6Packets = metrics.ipv6Packets,
                activeTcpConnections = metrics.activeTcpFlows,
                activeUdpFlows = metrics.activeUdpFlows,
                dnsCacheHits = metrics.dnsCacheHits,
                dnsBlockedDomains = metrics.dnsBlockedDomains,
                shapedUploadBytes = metrics.uploadBytes,
                shapedDownloadBytes = metrics.downloadBytes,
                limitedUidCount = metrics.limitedUidCount,
            )
        }
    }

    internal fun trackHybridShutdown(next: CompletableDeferred<Unit>) {
        val previous = hybridShutdown?.takeUnless { it.isCompleted }
        if (previous == null) {
            hybridShutdown = next
            next.invokeOnCompletion { if (hybridShutdown === next) hybridShutdown = null }
            return
        }
        val combined = CompletableDeferred<Unit>()
        hybridShutdown = combined
        val remaining = AtomicInteger(SHUTDOWN_PAIR_JOIN_COUNT)
        val failure = AtomicReference<Throwable?>(null)
        val finished: (Throwable?) -> Unit = { error ->
            if (error != null) failure.compareAndSet(null, error)
            if (remaining.decrementAndGet() == 0) {
                val problem = failure.get()
                if (problem == null) combined.complete(Unit)
                else combined.completeExceptionally(problem)
                if (hybridShutdown === combined) hybridShutdown = null
            }
        }
        previous.invokeOnCompletion(finished)
        next.invokeOnCompletion(finished)
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_RELOAD_POLICIES) {
            if (hybridModeActive && nativeEngineHandle != 0L) {
                reloadHybridPoliciesAsync()
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RELOAD_DNS) {
            if (hybridModeActive && nativeEngineHandle != 0L) {
                reloadHybridDnsAsync()
            }
            return START_NOT_STICKY
        }

        val commandTicket = ++commandRevision
        if (intent != null && (intent.action == ACTION_STOP || intent.action == ACTION_STOP_TEMPORARY)) {
            handleStopIntent(intent, startId)
            return START_NOT_STICKY
        }
        if (hybridShutdown?.isCompleted == false) {
            mutableStatus.update { it.copy(error = getString(R.string.vpn_service_error_shutdown_busy)) }
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_START_HYBRID) {
            return startHybridTunnel()
        }
        if (hybridStarting || hybridModeActive) {
            mutableStatus.update { it.copy(error = getString(R.string.vpn_service_error_stop_hybrid_first)) }
            return START_NOT_STICKY
        }

        val temporary = prefs(this).getBoolean(KEY_TEMPORARY, false)
        val restartedTemporary = intent == null && temporary
        val readFromRepo = intent == null || intent.getBooleanExtra(EXTRA_READ_FROM_REPO, false)
        val readTempFromPrefs = intent?.getBooleanExtra(EXTRA_READ_TEMP_FROM_PREFS, false) == true
        val requested = intent?.getStringArrayListExtra(EXTRA_PACKAGES)?.toSet()

        if (vpnInterface == null && !promoteToForeground(requested?.size ?: activeBlockedPackages.size)) {
            mutableStatus.update { it.copy(error = getString(R.string.vpn_error_generic)) }
            cleanupAndStop()
            return START_NOT_STICKY
        }
        if (restartedTemporary) {
            cleanupAndStop()
            return START_NOT_STICKY
        }
        if (intent == null || readFromRepo || readTempFromPrefs) {
            restoreAndStartAsync(commandTicket, readTempFromPrefs)
            return if (temporary) START_NOT_STICKY else START_STICKY
        }
        startBlockTunnel(requested ?: emptySet())
        return if (temporary) START_NOT_STICKY else START_STICKY
    }

    private fun handleStopIntent(intent: Intent, startId: Int) {
        val token = intent.getStringExtra(EXTRA_STOP_TOKEN)
        val stopped = if (intent.action == ACTION_STOP_TEMPORARY && !isTemporary(this)) {
            if (!mutableStatus.value.running && !hybridStarting) stopSelfResult(startId)
            true
        } else {
            runCatching { stopTunnel() }.getOrElse { error ->
                mutableStatus.update {
                    it.copy(
                        error = getString(R.string.vpn_service_error_stop_failed, error.javaClass.simpleName),
                    )
                }
                false
            }
        }
        val shutdown = hybridShutdown?.takeUnless { it.isCompleted }
        if (token != null) {
            if (shutdown == null) {
                pendingStops.remove(token)?.complete(stopped)
            } else {
                shutdown.invokeOnCompletion { failure ->
                    pendingStops.remove(token)?.complete(stopped && failure == null)
                }
            }
        }
    }

    private fun restoreAndStartAsync(commandTicket: Long, readTempFromPrefs: Boolean) {
        lifetime.launch {
            try {
                val packages = withContext(Dispatchers.IO) {
                    if (readTempFromPrefs) loadTemporaryPackages(this@LoopbackVpnFirewallService)
                    else networkPolicies.blockedPackages()
                }
                if (commandTicket == commandRevision) startBlockTunnel(packages)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (commandTicket == commandRevision) {
                    mutableStatus.update { it.copy(error = getString(R.string.vpn_service_error_restore_failed)) }
                    cleanupAndStop()
                }
            }
        }
    }

    internal fun closeInterface() {
        val pendingLaunch = hybridLaunch
        pendingLaunch?.cancel()
        hybridLaunch = null
        if (pendingLaunch != null && !pendingLaunch.isCompleted) {
            val completion = CompletableDeferred<Unit>()
            trackHybridShutdown(completion)
            pendingLaunch.invokeOnCompletion { completion.complete(Unit) }
        }
        metricsJob?.cancel()
        metricsJob = null
        sessionEndMonitor?.cancel()
        sessionEndMonitor = null
        runCatching { underlayMonitor?.close() }
        underlayMonitor = null
        hybridStarting = false
        hybridModeActive = false
        generation++

        val activeEngine = nativeEngineHandle
        nativeEngineHandle = 0L
        val activeTun = vpnInterface
        vpnInterface = null
        activeBlockedPackages = emptySet()
        activeCapturedPackages = emptySet()

        if (activeEngine != 0L) {
            val completion = CompletableDeferred<Unit>()
            trackHybridShutdown(completion)
            val teardown = Runnable {
                try {
                    runCatching { NativeVpnCore.stopEngine(activeEngine) }
                    runCatching { activeTun?.close() }
                    completion.complete(Unit)
                } catch (error: Throwable) {
                    runCatching { activeTun?.close() }
                    completion.completeExceptionally(error)
                }
            }
            try {
                Thread(teardown, "gb-vpn-native-shutdown").apply {
                    isDaemon = true
                    start()
                }
            } catch (_: RuntimeException) {
                teardown.run()
            }
        } else {
            runCatching { activeTun?.close() }
        }
    }

    internal fun cleanupAndStop(): Boolean {
        ++commandRevision
        closeInterface()
        mutableStatus.update {
            it.copy(
                running = false,
                blockedCount = 0,
                capturedCount = 0,
                refusedConnections = 0,
                droppedPackets = 0,
                inspectedBytes = 0,
                ipv4Packets = 0,
                ipv6Packets = 0,
                vipGraceActive = false,
                forwardingSupported = false,
                bandwidthThrottlingSupported = false,
                activeTcpConnections = 0,
                activeUdpFlows = 0,
                dnsCacheHits = 0L,
                dnsBlockedDomains = 0L,
                shapedUploadBytes = 0L,
                shapedDownloadBytes = 0L,
                limitedUidCount = 0,
            )
        }
        val released = !isTemporary(this) ||
            prefs(this).edit()
                .putBoolean(KEY_TEMPORARY, false)
                .remove(KEY_TEMP_PACKAGES)
                .commit()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
        return released
    }

    internal fun stopTunnel(): Boolean = cleanupAndStop()

    override fun onRevoke() {
        lifetime.launch { stopTunnel() }
    }

    override fun onDestroy() {
        ++commandRevision
        closeInterface()
        lifetime.cancel()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        mutableStatus.update {
            it.copy(
                running = false,
                blockedCount = 0,
                capturedCount = 0,
                vipGraceActive = false,
                forwardingSupported = false,
                bandwidthThrottlingSupported = false,
                activeTcpConnections = 0,
                activeUdpFlows = 0,
                dnsCacheHits = 0L,
                dnsBlockedDomains = 0L,
                shapedUploadBytes = 0L,
                shapedDownloadBytes = 0L,
                limitedUidCount = 0,
            )
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.thapp.gamebooster.vpn.START"
        const val ACTION_START_HYBRID = "com.thapp.gamebooster.vpn.START_HYBRID"
        const val ACTION_STOP = "com.thapp.gamebooster.vpn.STOP"
        const val ACTION_RELOAD_POLICIES = "com.thapp.gamebooster.vpn.RELOAD_POLICIES"
        const val ACTION_RELOAD_DNS = "com.thapp.gamebooster.vpn.RELOAD_DNS"
        private const val ACTION_STOP_TEMPORARY = "com.thapp.gamebooster.vpn.STOP_TEMPORARY"
        private const val EXTRA_STOP_TOKEN = "stop_ack_token"
        private const val EXTRA_READ_FROM_REPO = "read_blocked_from_repo"
        private const val EXTRA_READ_TEMP_FROM_PREFS = "read_temp_from_prefs"
        @Volatile private var hybridShutdown: CompletableDeferred<Unit>? = null
        private val pendingStops = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
        const val EXTRA_PACKAGES = "blocked_packages"
        private const val PREFS = "gb_vpn_blocker"
        private const val KEY_BLOCKED = "blocked_pkgs"
        private const val KEY_TEMP_PACKAGES = "gb3_temp_pkgs"
        private const val KEY_TEMPORARY = "gb3_temp_owner"
        internal const val TUNNEL_MTU = 1500
        internal const val V4_ADDRESS = "10.215.173.1"
        internal const val V6_ADDRESS = "fd00:1:fd00:1:fd00:1:fd00:1"

        private val mutableStatus = MutableStateFlow(VpnFirewallStatus())
        val status = mutableStatus.asStateFlow()

        private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        private fun loadTemporaryPackages(context: Context): Set<String> =
            prefs(context).getStringSet(KEY_TEMP_PACKAGES, emptySet()).orEmpty()

        fun saveBlocked(context: Context, packages: Set<String>) {
            require(packages.all { AppNetRule.isValidPackage(it) })
            check(
                prefs(context).edit()
                    .putStringSet(KEY_BLOCKED, packages.toSet())
                    .commit(),
            ) {
                context.getString(R.string.vpn_err_save_rules)
            }
        }

        fun startHybridWhenValidated(context: Context) {
            check(!status.value.running) {
                context.getString(R.string.vpn_err_stop_previous_before_hybrid)
            }
            check(VpnService.prepare(context) == null) {
                context.getString(R.string.vpn_err_android_not_authorized)
            }
            check(!isTemporary(context)) {
                context.getString(R.string.vpn_err_stop_temp_before_mode_switch)
            }
            ContextCompat.startForegroundService(
                context,
                Intent(context, LoopbackVpnFirewallService::class.java)
                    .setAction(ACTION_START_HYBRID),
            )
        }

        fun reloadHybridPolicies(context: Context) {
            if (!status.value.running || !status.value.forwardingSupported) return
            runCatching {
                context.startService(
                    Intent(context, LoopbackVpnFirewallService::class.java)
                        .setAction(ACTION_RELOAD_POLICIES),
                )
            }
        }

        fun reloadHybridDns(context: Context) {
            if (!status.value.running || !status.value.forwardingSupported) return
            runCatching {
                context.startService(
                    Intent(context, LoopbackVpnFirewallService::class.java)
                        .setAction(ACTION_RELOAD_DNS),
                )
            }
        }

        fun startOrUpdate(context: Context, blocked: Set<String>) {
            check(!status.value.forwardingSupported) {
                context.getString(R.string.vpn_err_stop_hybrid_before_block)
            }
            check(!isTemporary(context)) {
                context.getString(R.string.vpn_err_temp_belongs_to_session)
            }
            prefs(context).edit().putBoolean(KEY_TEMPORARY, false).apply()
            saveBlocked(context, blocked)
            if (blocked.isEmpty()) {
                stop(context)
                return
            }
            val intent = Intent(context, LoopbackVpnFirewallService::class.java).apply {
                action = ACTION_START
                if (blocked.size <= MAX_INTENT_PACKAGES) {
                    putStringArrayListExtra(EXTRA_PACKAGES, ArrayList(blocked))
                } else {
                    putExtra(EXTRA_READ_FROM_REPO, true)
                }
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startTemporary(context: Context, blocked: Set<String>) {
            check(!status.value.forwardingSupported) {
                context.getString(R.string.vpn_err_stop_hybrid_before_temp)
            }
            require(blocked.isNotEmpty() && blocked.all { AppNetRule.isValidPackage(it) }) {
                "Invalid temporary VPN application policy."
            }
            val usePrefsTransport = blocked.size > MAX_INTENT_PACKAGES
            val editor = prefs(context).edit().putBoolean(KEY_TEMPORARY, true)
            if (usePrefsTransport) {
                editor.putStringSet(KEY_TEMP_PACKAGES, blocked.toSet())
            } else {
                editor.remove(KEY_TEMP_PACKAGES)
            }
            check(editor.commit()) {
                context.getString(R.string.vpn_err_save_temp_state)
            }
            val intent = Intent(context, LoopbackVpnFirewallService::class.java).apply {
                action = ACTION_START
                if (usePrefsTransport) {
                    putExtra(EXTRA_READ_TEMP_FROM_PREFS, true)
                } else {
                    putStringArrayListExtra(EXTRA_PACKAGES, ArrayList(blocked))
                }
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (error: Exception) {
                prefs(context).edit()
                    .putBoolean(KEY_TEMPORARY, false)
                    .remove(KEY_TEMP_PACKAGES)
                    .apply()
                throw error
            }
        }

        fun isTemporary(context: Context): Boolean =
            prefs(context).getBoolean(KEY_TEMPORARY, false)

        suspend fun stopAndAwait(
            context: Context,
            temporaryOnly: Boolean = false,
            timeoutMillis: Long = LBVPN_DEFAULT_STOP_AWAIT_MS,
        ): Boolean {
            require(timeoutMillis in 1L..LBVPN_MAX_AWAIT_TIMEOUT_MS)
            if (temporaryOnly && !isTemporary(context)) return true
            val token = java.util.UUID.randomUUID().toString()
            val ready = CompletableDeferred<Boolean>()
            pendingStops[token] = ready
            return try {
                withContext(Dispatchers.Main.immediate) {
                    check(
                        context.startService(
                            Intent(context, LoopbackVpnFirewallService::class.java)
                                .setAction(if (temporaryOnly) ACTION_STOP_TEMPORARY else ACTION_STOP)
                                .putExtra(EXTRA_STOP_TOKEN, token),
                        ) != null,
                    )
                }
                withTimeoutOrNull(timeoutMillis) { ready.await() } == true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableStatus.update {
                    it.copy(error = context.getString(R.string.vpn_err_stop_pending, error.javaClass.simpleName))
                }
                false
            } finally {
                pendingStops.remove(token)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, LoopbackVpnFirewallService::class.java).setAction(ACTION_STOP)
            try {
                context.startService(intent)
            } catch (error: Exception) {
                context.stopService(Intent(context, LoopbackVpnFirewallService::class.java))
                mutableStatus.update {
                    it.copy(
                        error = context.getString(R.string.vpn_err_stop_confirm, error.javaClass.simpleName),
                    )
                }
            }
        }
    }
}
