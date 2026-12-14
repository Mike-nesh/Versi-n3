package com.thapp.gamebooster.monitor

import com.thapp.gamebooster.R

import android.os.SystemClock
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.command.SurfaceFrameParser
import com.thapp.gamebooster.engines.session.SessionTuningEngine
import com.thapp.gamebooster.privileged.command.CommandParser
import com.thapp.gamebooster.privileged.command.ExecutionChannel
import com.thapp.gamebooster.privileged.root.RootEngine
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbConnectionTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelCommandTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.RemoteInputPairingService
import com.thapp.gamebooster.session.GameSessionManager
import com.thapp.gamebooster.session.SessionState
import com.thapp.gamebooster.session.detection.UsageStatsReader
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val RECENT_FRAME_CACHE_MS = 2_000L
private const val FRAME_POLL_INTERVAL_MS = 500L
private const val STARTUP_RETRY_INTERVAL_MS = 1_500L
private const val MAX_SURFACE_LAYERS = 4
private const val MAX_BATCH_TIMESTAMPS = 120
private const val FRAME_WINDOW_NANOS = 3_000_000_000L
private const val MIN_MEASURED_FRAME_COUNT = 30
private const val NANOS_PER_SECOND = 1_000_000_000L
private const val NANOS_PER_MILLISECOND_DOUBLE = 1e6
private const val NANOS_PER_SECOND_DOUBLE = 1e9
private const val BACKGROUND_POLL_INTERVAL_MS = 3_000L
private const val SURFACE_READ_TIMEOUT_MS = 1_500L

@Singleton
@Suppress("LongParameterList")
class GameSurfaceMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scope: CoroutineScope,
    private val sessions: GameSessionManager,
    private val tuning: SessionTuningEngine,
    private val root: RootEngine,
    private val adbTunnel: AdbTunnelCommandTransport,
    private val pairing: RemoteInputPairingService,
    private val usage: UsageStatsReader,
) {
    @Volatile
    private var reading: GameSurfaceReading? = null
    private var job: Job? = null
    private var epoch = 0L
    private val consumers = mutableSetOf<String>()
    fun readFrameRateSnapshot(): FrameRateSnapshot? {
        val current = sessions.sessionState.value as? SessionState.Active ?: return null
        val value = reading ?: return null
        return value.frames.takeIf {
            value.pkg == current.packageName &&
                    value.startedAt == current.startedAtMillis &&
                    value.mode == tuning.selectedMode &&
                    value.revision == tuning.revision.value &&
                    SystemClock.elapsedRealtime() - value.elapsed in 0L..RECENT_FRAME_CACHE_MS
        }
    }
    @Synchronized
    fun start(consumer: String = "overlay") {
        consumers += consumer
        if (job?.isActive == true) return
        val owner = ++epoch
        job = scope.launch(Dispatchers.IO) {
            var identity: String? = null
            var command: String? = null
            var last = 0L
            val frames = sortedSetOf<Long>()
            while (isActive) {
                try {
                    val session = sessions.sessionState.value as? SessionState.Active
                    val mode = tuning.selectedMode
                    val revision = tuning.revision.value
                    val foreground = usage.readForegroundPackage() as? UsageStatsReader.ForegroundAppResult.Found
                    val isGameVisible = session != null &&
                            (foreground?.packageName == session.packageName || usage.isPackageVisible(session
                                .packageName))
                    if (session == null || mode == AuthorizationMode.NORMAL || !isGameVisible) {
                        publish(owner, null)
                        identity = null
                        command = null
                        frames.clear()
                        delay(STARTUP_RETRY_INTERVAL_MS)
                        continue
                    }
                    val next = "${session.packageName}:${session.startedAtMillis}:$mode:$revision"
                    if (identity != next) {
                        val candidates = SurfaceFrameParser.candidateLayersForPackage(
                            read("dumpsys SurfaceFlinger --list", mode),
                            session.packageName,
                        ).take(MAX_SURFACE_LAYERS)
                        check(candidates.isNotEmpty()) { context.getString(R.string
                            .detection_message_no_game_surface_found_33) }
                        var resolvedCommand: String? = null
                        var resolvedLast = 0L
                        for (layer in candidates) {
                            val candidateCmd = SurfaceFrameParser.latencyCommand(layer)
                            val ts = SurfaceFrameParser.timestamps(read(candidateCmd, mode)).lastOrNull()
                            if (ts != null) {
                                resolvedCommand = candidateCmd
                                resolvedLast = ts
                                break
                            }
                        }
                        command = resolvedCommand ?: error(context.getString(R.string
                            .detection_message_no_timestamps_34))
                        frames.clear()
                        last = resolvedLast
                        identity = next
                    }
                    delay(FRAME_POLL_INTERVAL_MS)
                    val batch = SurfaceFrameParser.timestamps(read(checkNotNull(command), mode))
                    check(batch.size < MAX_BATCH_TIMESTAMPS || batch.first() <= last) { context.getString(R.string
                        .detection_message_incomplete_buffer_35) }
                    val added = batch.filter { it > last }
                    if (added.isNotEmpty()) {
                        frames.addAll(added)
                        last = added.last()
                        val cutoff = last - FRAME_WINDOW_NANOS
                        frames.removeAll { it < cutoff }
                        if (frames.size >= MIN_MEASURED_FRAME_COUNT) {
                            val times = frames.toList()
                            val span = times.last() - times.first()
                            if (span >= NANOS_PER_SECOND) {
                                val intervals = times.zipWithNext { a, b -> (b - a) / NANOS_PER_MILLISECOND_DOUBLE }
                                val minInterval = intervals.minOrNull() ?: 0.0
                                val maxInterval = intervals.maxOrNull() ?: 0.0
                                val sample = FrameRateSnapshot(
                                    (times.size - 1) * NANOS_PER_SECOND_DOUBLE / span,
                                    intervals.average(),
                                    minInterval.toLong(),
                                    maxInterval.toLong(),
                                    times.size,
                                    System.currentTimeMillis(),
                                )
                                tuning.submitFrameReading(com.thapp.gamebooster.engines.session
                                    .AdaptiveSessionPolicy.Reading(
                                    session.packageName, sample.framesPerSecond, intervals.average(), maxInterval,
                                    SystemClock.elapsedRealtime(), revision,
                                ))
                                publish(
                                    owner,
                                    GameSurfaceReading(
                                        session.packageName,
                                        session.startedAtMillis,
                                        mode,
                                        SystemClock.elapsedRealtime(),
                                        revision,
                                        sample,
                                    ),
                                )
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    publish(owner, null)
                    identity = null
                    command = null
                    frames.clear()
                    delay(BACKGROUND_POLL_INTERVAL_MS)
                }
            }
        }
    }
    @Synchronized
    private fun publish(owner: Long, value: GameSurfaceReading?) {
        if (owner == epoch) reading = value
    }
    @Synchronized
    fun stop(consumer: String = "overlay") {
        consumers -= consumer
        if (consumers.isNotEmpty()) return
        ++epoch
        job?.cancel()
        job = null
        reading = null
    }

    private suspend fun read(command: String, mode: AuthorizationMode): String {
        val parsed = requireNotNull(CommandParser.parse(command)) {
            "Measurement command is not in the typed catalog."
        }
        return when (mode) {
            AuthorizationMode.ROOT_DIRECT -> {
                val reply = root.execute(parsed, SURFACE_READ_TIMEOUT_MS)
                check(reply.isSuccess) { context.getString(R.string.surface_monitor_root_denied) }
                reply.stdout
            }
            AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS -> {
                val connected = pairing.pairingState.value as? AdbPairingState.Connected
                    ?: error(context.getString(R.string.surface_monitor_adb_disconnected))
                val channel = if (connected.transport == AdbConnectionTransport.LEGACY_RSA) {
                    ExecutionChannel.SHELL_LEGACY
                } else {
                    ExecutionChannel.SHELL_TLS
                }
                val reply = adbTunnel.execute(parsed, SURFACE_READ_TIMEOUT_MS, channel)
                check(reply.isSuccess) {
                    context.getString(
                        R.string.surface_monitor_adb_denied,
                        reply.stderr.ifBlank { reply.failureReason.orEmpty() },
                    )
                }
                reply.stdout
            }
            else -> error(context.getString(R.string.surface_monitor_channel_unsupported))
        }
    }
}
