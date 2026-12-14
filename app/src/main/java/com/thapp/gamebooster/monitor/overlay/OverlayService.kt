package com.thapp.gamebooster.monitor.overlay

import com.thapp.gamebooster.R

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.content.ContextCompat
import android.view.WindowManager
import com.thapp.gamebooster.monitor.SystemMonitor
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@AndroidEntryPoint
@android.annotation.SuppressLint("UseKtx")
class OverlayService : Service() {

    @Inject
    lateinit var resources: com.thapp.gamebooster.engines.resource.ResourceEfficiencyEngine
    @Inject
    lateinit var systemMonitor: SystemMonitor
    @Inject lateinit var thermalEngine: com.thapp.gamebooster.engines.thermal.ThermalEngine
    @Inject lateinit var pingMeter: com.thapp.gamebooster.engines.network.PingMeter

    internal val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal var updateJob: Job? = null

    internal var windowManager: WindowManager? = null
    internal var overlayView: OverlayView? = null
    internal var layoutParams: WindowManager.LayoutParams? = null

    internal var foregroundReady = false
    internal var currentConfig: OverlayConfig = OverlayConfig.Default

    override fun onCreate() {
        super.onCreate()
        currentConfig = OverlayConfigStore(this).load()
        windowManager = getSystemService(WindowManager::class.java)
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(),
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
            foregroundReady = true

        } catch (_: Exception) {
            mutableStatus.value = Status(error = getString(R.string
                .service_message_android_did_not_allow_the_monitor_service_to_start_8))
            stopSelf()
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (!foregroundReady) return START_NOT_STICKY
        if (intent != null) {
            when (intent.action) {
                ACTION_START -> {
                    currentConfig = readConfigFromIntent(intent)
                    startOverlay()
                }
                ACTION_STOP -> stopSelfSafely()
                ACTION_UPDATE_CONFIG -> {
                    currentConfig = readConfigFromIntent(intent)
                    startOverlay()
                }
            }
        } else {
            startOverlay()
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopUpdates()
        resources.onEmergencyCleared()
        removeOverlay()
        mutableStatus.value = mutableStatus.value.copy(running = false, starting = false)
        systemMonitor.stopFrameMeasurement()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {

        const val ACTION_START = "com.thapp.gamebooster.action.OVERLAY_START"
        const val ACTION_STOP = "com.thapp.gamebooster.action.OVERLAY_STOP"
        const val ACTION_UPDATE_CONFIG = "com.thapp.gamebooster.action.OVERLAY_UPDATE"

        const val EXTRA_CORNER = "extra_corner"
        const val EXTRA_SHOW_FPS = "extra_show_fps"
        const val EXTRA_SHOW_BATTERY = "extra_show_battery"
        const val EXTRA_SHOW_MEMORY = "extra_show_memory"
        const val EXTRA_UPDATE_INTERVAL = "extra_update_interval"
        const val EXTRA_MARGIN_DP = "extra_margin_dp"
        const val EXTRA_PADDING_DP = "extra_padding_dp"
        const val EXTRA_TEXT_SIZE_SP = "extra_text_size_sp"
        const val EXTRA_BACKGROUND_COLOR = "extra_background_color"
        const val EXTRA_TEXT_COLOR = "extra_text_color"

        internal const val CHANNEL_ID = "gamebooster_overlay"
        internal const val NOTIFICATION_ID = 1001

        data class Status(val running: Boolean = false, val starting: Boolean = false,
            val corner: OverlayCorner? = null, val error: String? = null, val config: OverlayConfig? = null)
        internal val mutableStatus = MutableStateFlow(Status())
        val status = mutableStatus.asStateFlow()

        fun savedCorner(context: Context): OverlayCorner = runCatching {
        val raw = context.getSharedPreferences("overlay_config", Context.MODE_PRIVATE)
            .getString("corner", OverlayConfig.Default.corner.name)
        OverlayCorner.valueOf(raw ?: OverlayConfig.Default.corner.name)
    }.getOrDefault(OverlayConfig.Default.corner)

        fun saveCorner(context: Context, corner: OverlayCorner): Boolean =
            context.getSharedPreferences("overlay_config", Context.MODE_PRIVATE).edit().putString("corner",
                corner.name).commit()

        fun start(context: Context, config: OverlayConfig): Boolean {
            mutableStatus.value = mutableStatus.value.copy(starting = true, error = null)
            return try {
                check(OverlayConfigStore(context).save(config))
                ContextCompat.startForegroundService(context, Intent(context, OverlayService::class.java).apply {
                    action = ACTION_START
                    putConfigExtras(config)
                })
                true
            } catch (_: Exception) {
                mutableStatus.value = mutableStatus.value.copy(starting = false, error = context.getString(R
                    .string.service_message_android_did_not_allow_the_floating_monitor_to_start_9))
                false
            }
        }

        fun updateConfig(context: Context, config: OverlayConfig): Boolean {
            if (!status.value.running) return false
            return try {
                check(OverlayConfigStore(context).save(config))
                context.startService(Intent(context, OverlayService::class.java).apply {
                    action = ACTION_UPDATE_CONFIG
                    putConfigExtras(config)
                })
                true
            } catch (_: Exception) {
                mutableStatus.value = mutableStatus.value.copy(error = context.getString(R.string
                    .service_message_could_not_change_monitor_settings_10))
                false
            }
        }

        fun stop(context: Context): Boolean = try {
            val stopped = context.stopService(Intent(context, OverlayService::class.java))
            if (!stopped) mutableStatus.value = Status()
            true
        } catch (_: Exception) {
            mutableStatus.value = mutableStatus.value.copy(error = context.getString(R.string
                .service_message_could_not_request_a_monitor_stop_11))
            false
        }

        private fun Intent.putConfigExtras(config: OverlayConfig) {
            putExtra("extra_temperature", config.showTemperature)
            putExtra("extra_network", config.showNetwork)
            putExtra(EXTRA_CORNER, config.corner.ordinal)
            putExtra(EXTRA_SHOW_FPS, config.showFps)
            putExtra(EXTRA_SHOW_BATTERY, config.showBattery)
            putExtra(EXTRA_SHOW_MEMORY, config.showMemory)
            putExtra(EXTRA_UPDATE_INTERVAL, config.updateIntervalMillis)
            putExtra(EXTRA_MARGIN_DP, config.marginDp)
            putExtra(EXTRA_PADDING_DP, config.paddingDp)
            putExtra(EXTRA_TEXT_SIZE_SP, config.textSizeSp)
            putExtra(EXTRA_BACKGROUND_COLOR, config.backgroundColorArgb)
            putExtra(EXTRA_TEXT_COLOR, config.textColorArgb)
        }
    }
}
