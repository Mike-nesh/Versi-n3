package com.thapp.gamebooster.session

import com.thapp.gamebooster.ui.navigation.Destination
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.thapp.gamebooster.MainActivity
import com.thapp.gamebooster.R
import com.thapp.gamebooster.engines.resource.ResourceEfficiencyEngine
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelOrchestrator
import com.thapp.gamebooster.engines.session.SessionTuningEngine
import com.thapp.gamebooster.session.detection.UsageStatsReader
import com.thapp.gamebooster.session.reminders.BreakReminderEngine
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@AndroidEntryPoint
class GameSessionService : Service() {
    @Inject lateinit var gameSessionManager: GameSessionManager
    @Inject lateinit var resourceEfficiencyEngine: ResourceEfficiencyEngine
    @Inject lateinit var breakReminderEngine: BreakReminderEngine
    @Inject lateinit var tuning: SessionTuningEngine
    @Inject lateinit var coordinator: SessionCoordinator
    @Inject lateinit var usage: UsageStatsReader
    @Inject lateinit var applicationScope: CoroutineScope
    @Inject lateinit var systemMonitor: com.thapp.gamebooster.monitor.SystemMonitor
    @Inject lateinit var runtime: SessionRuntimeObserver
    @Inject lateinit var adbTunnel: AdbTunnelOrchestrator
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitor: Job? = null
    private var runtimeInspection: Job? = null
    private var passiveSample: Job? = null
    private var latestStartId = 0
    @Volatile private var observedGeneration = 0L
    private var stoppedCleanly = false
    private var foregroundReady = false

    override fun onCreate() {
        super.onCreate()
        serviceCreated = true
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        manager?.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string
            .service_message_gaming_session_0), NotificationManager.IMPORTANCE_LOW))
    }
        try {
            val initialNotification = notification(getString(R.string.service_message_preparing_session_1))
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    ID,
                    initialNotification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(ID, initialNotification)
            }
            foregroundReady = true
            breakReminderEngine.attach(scope)
        } catch (error: Exception) {
            android.util.Log.e("GameSessionService", "No se pudo iniciar el servicio en primer plano", error)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val token = intent?.getStringExtra(EXTRA_START_TOKEN)
        token?.let { pendingStarts.remove(it)?.complete(foregroundReady) }
        if (!foregroundReady) { stopSelfResult(startId); return START_NOT_STICKY }
        val generation = coordinator.generation.value
        if (intent?.action == ACTION_STOP) {
            monitor?.cancel()
            runtimeInspection?.cancel()
            passiveSample?.cancel()
            scope.launch {
                if (!finish(generation, onlyIfIdle = false) &&
                    coordinator.generation.value == generation) {

                    withContext(Dispatchers.Main) {
                        breakReminderEngine.detach()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelfResult(startId)
                    }
                }
            }
        } else {
            stoppedCleanly = false
            observedGeneration = generation
            monitor?.cancel()
            runtimeInspection?.cancel()
            passiveSample?.cancel()
            monitor = scope.launch {
                try {
                var observedGame = false
                var daemonPidBound = false
                var graceTicks = 0
                var previousGeneration = -1L
                var lastPassiveSampleAt = SystemClock.elapsedRealtime()
                while (isActive) {
                    val currentGeneration = coordinator.generation.value
                    observedGeneration = currentGeneration
                    if (gameSessionManager.sessionState.value == SessionState.Idle) {
                        if (finish(currentGeneration, onlyIfIdle = true)) break
                        delay(3000L)
                        continue
                    }
                    coordinator.monitor(currentGeneration) {
                        val state = gameSessionManager.sessionState.value
                        val pkg = when (state) {
                            is SessionState.Active -> state.packageName
                            is SessionState.Ending -> state.packageName
                            else -> null
                        }
                        if (pkg != null) {
                            breakReminderEngine.onSessionChanged(state)
                            if (previousGeneration != currentGeneration) {
                                observedGame = false
                                daemonPidBound = false
                                graceTicks = 0
                                previousGeneration = currentGeneration
                                lastPassiveSampleAt = SystemClock.elapsedRealtime()

                                runtimeInspection?.cancel()
                                runtimeInspection = scope.launch {
                                    runtime.inspectSessionRuntime(currentGeneration)
                                    daemonPidBound = runtime.notifyDaemonSessionStart(pkg) > 1
                                }
                                if (!resourceEfficiencyEngine.state.value.mode.isGaming) {
                                    resourceEfficiencyEngine.onGameSessionStarted(getString(R.string
                                        .service_message_active_session_3))
                                }
                                getSystemService(NotificationManager::class.java)?.notify(ID, notification(pkg))
                            }
                            val interactive = getSystemService(PowerManager::class.java)?.isInteractive == true
                            val current = usage.readForegroundPackage()
                            val visible = interactive && ((current as? UsageStatsReader.ForegroundAppResult
                                .Found)?.packageName == pkg || usage.isPackageVisible(pkg))
                            if (visible) {
                                observedGame = true
                                graceTicks = 0
                                if (!daemonPidBound) {
                                    daemonPidBound = true
                                    scope.launch {
                                        runtime.notifyDaemonSessionStart(pkg)
                                    }
                                }
                                if (state is SessionState.Ending) gameSessionManager.startOrResumeSession(pkg,
                                    state.gameLabel)
                            } else if (interactive && usage.hasAmbiguousVisibility(pkg)) {

                                if (++graceTicks >= 20) gameSessionManager.scheduleSessionEnd(endReason =
                                    getString(R.string.service_message_game_visibility_is_uncertain_4))
                            } else if (observedGame || !interactive || ++graceTicks >= 20) {
                                gameSessionManager.scheduleSessionEnd(endReason = getString(R.string
                                    .service_message_could_not_confirm_the_game_is_visible_5))
                            }
                            tuning.enforceSessionLimits()
                            systemMonitor.setAdaptiveMeasurement(tuning.adaptiveEnabled(pkg))
                        }
                    }

                    val sampledAt = SystemClock.elapsedRealtime()
                    if (previousGeneration == currentGeneration &&
                        sampledAt >= lastPassiveSampleAt &&
                        sampledAt - lastPassiveSampleAt >= 10_000L) {
                        lastPassiveSampleAt = sampledAt
                        passiveSample?.cancel()
                        passiveSample = scope.launch {
                            runtime.capturePassiveSnapshot(currentGeneration)
                        }
                    }
                    delay(3000L)
                }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    finish(observedGeneration, onlyIfIdle = false)
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun finish(generation: Long, onlyIfIdle: Boolean) = coordinator.finish(generation, onlyIfIdle) {
        withContext(Dispatchers.Main) {
            stoppedCleanly = true
            breakReminderEngine.detach()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(latestStartId)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        runtimeInspection?.cancel()
        passiveSample?.cancel()
        val generation = coordinator.generation.value
        scope.launch { finish(generation, onlyIfIdle = false) }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        systemMonitor.setAdaptiveMeasurement(false)
        monitor?.cancel()
        runtimeInspection?.cancel()
        passiveSample?.cancel()
        serviceCreated = false
        breakReminderEngine.detach()

        applicationScope.launch(Dispatchers.IO) {
            adbTunnel.onGameSessionServiceFinished()
        }
        if (!stoppedCleanly) {
            val generation = observedGeneration

            applicationScope.launch(Dispatchers.IO) {
                try {
                    coordinator.finish(generation)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    android.util.Log.e(
                        "GameSessionService",
                        "Restoration deferred; durable recovery records retained",
                        error,
                    )
                }
            }
        }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 3102, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_DESTINATION, Destination.HOME.name)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent
            .FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, GameSessionService::class.java).setAction(
            ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.service_message_gamebooster_session_active_6)).setContentText(text)
            .setContentIntent(open).setOngoing(true).setSilent(true)
            .addAction(0, getString(R.string.service_message_end_and_restore_7), stop).build()
    }

    companion object {
        const val ACTION_START = "com.thapp.gamebooster.action.SESSION_START"
        const val ACTION_STOP = "com.thapp.gamebooster.action.SESSION_STOP"
        private const val CHANNEL = "gamebooster_session"
        private const val ID = 1002
        @Volatile private var serviceCreated = false
        private const val EXTRA_START_TOKEN = "session_start_token"
        private val pendingStarts = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines
            .CompletableDeferred<Boolean>>()
        suspend fun start(context: Context): Boolean {
            val token = java.util.UUID.randomUUID().toString()
            val ready = kotlinx.coroutines.CompletableDeferred<Boolean>()
            pendingStarts[token] = ready
            return try {
                withContext(Dispatchers.Main) {
                    ContextCompat.startForegroundService(context, Intent(context, GameSessionService::class.java)
                        .setAction(ACTION_START).putExtra(EXTRA_START_TOKEN, token))
                }
                kotlinx.coroutines.withTimeoutOrNull(8000L) { ready.await() } == true
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
            } catch (_: Exception) { false
            } finally { pendingStarts.remove(token) }
        }

        fun stop(context: Context) {
            if (!serviceCreated) {
                context.stopService(Intent(context, GameSessionService::class.java))
                return
            }
            val command = Intent(context, GameSessionService::class.java)
                .setAction(ACTION_STOP)
            try {

                context.startService(command)
            } catch (error: IllegalStateException) {

                android.util.Log.w(
                    "GameSessionService", "Stop command rejected; falling back to onDestroy recovery", error)
                context.stopService(Intent(context, GameSessionService::class.java))
            } catch (error: SecurityException) {
                android.util.Log.w(
                    "GameSessionService", "Stop command denied; falling back to onDestroy recovery", error)
                context.stopService(Intent(context, GameSessionService::class.java))
            }
        }
    }
}
