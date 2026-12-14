package com.thapp.gamebooster.infrastructure.adb_wireless

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.RemoteInput
import com.thapp.gamebooster.R
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@AndroidEntryPoint
class AdbPairingNotificationService : Service() {
    @Inject lateinit var controller: AdbPairingNotificationController
    @Inject lateinit var pairing: RemoteInputPairingService

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activePairing: Job? = null
    private var startedForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (!controller.notificationsAllowed()) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val requested = intent.getIntExtra(EXTRA_PORT_HINT, -1)
                controller.beginForeground(requested.takeIf { it in 1024..65535 })
                if (!startPairingForeground()) {
                    controller.completePairingNotification(
                        false,
                        getString(R.string.adb_notif_fg_blocked),
                    )
                    stopPairingForeground()
                    controller.stop()
                    stopSelf(startId)
                }
            }
            ACTION_PAIR -> {
                if (!controller.notificationsAllowed()) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val code = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(REMOTE_INPUT_CODE)
                    ?.toString()?.trim()?.toCharArray()
                    ?: CharArray(0)
                val port = intent.getIntExtra(EXTRA_PORT, -1)
                val invalidCode = code.size != 6 || code.any { it !in '0'..'9' }
                if (invalidCode || port !in 1024..65535 ||
                    controller.currentPort() != port
                ) {
                    val errorText = if (invalidCode) {
                        getString(R.string.adb_notif_invalid_code)
                    } else {
                        getString(R.string.adb_notif_port_changed)
                    }
                    code.fill('\u0000')
                    controller.completePairingNotification(false, errorText)
                    stopPairingForeground()
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (activePairing?.isActive == true) {
                    code.fill('\u0000')
                    return START_NOT_STICKY
                }
                controller.beginPairing()
                if (!startPairingForeground()) {
                    code.fill('\u0000')
                    controller.completePairingNotification(
                        false,
                        getString(R.string.adb_notif_fg_blocked),
                    )
                    stopPairingForeground()
                    controller.stop()
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                activePairing = scope.launch {
                    var timeoutMessage: String? = null
                    val success = try {
                        withContext(Dispatchers.IO) {

                            withTimeout(35_000L) {
                                pairing.pairExplicitly(port, code)
                            }
                        }
                    } catch (_: TimeoutCancellationException) {
                        timeoutMessage = getString(R.string.adb_notif_timeout)
                        false
                    } catch (_: CancellationException) {

                        return@launch
                    } catch (error: Exception) {
                        Log.w("AdbPairing", "ADB pairing operation failed", error)
                        timeoutMessage = getString(
                            R.string.adb_notif_failed_exception,
                            error.javaClass.simpleName,
                        )
                        false
                    } finally {
                        code.fill('\u0000')
                    }
                    val explanation = timeoutMessage
                        ?: (pairing.pairingState.value as? AdbPairingState.Failure)?.reason
                    controller.completePairingNotification(success, if (success) null else explanation)
                    stopPairingForeground()
                    stopSelf(startId)
                }
            }
            ACTION_STOP -> {
                activePairing?.cancel()
                controller.stop()
                if (startedForeground) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    startedForeground = false
                }
                stopSelf(startId)
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startPairingForeground(): Boolean =
        try {
            val notification = controller.foregroundNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            startedForeground = true
            true
        } catch (error: Exception) {
            Log.w("AdbPairing", "startForeground failed", error)
            startedForeground = false
            false
        }

    private fun stopPairingForeground() {
        if (startedForeground) {
            stopForeground(STOP_FOREGROUND_DETACH)
            startedForeground = false
        }
    }

    override fun onDestroy() {
        activePairing?.cancel()
        activePairing = null
        stopPairingForeground()

        if (controller.pairingState.value !is AdbNotificationPairingState.Successful &&
            controller.pairingState.value !is AdbNotificationPairingState.Failed
        ) {
            controller.stop()
        }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "gamebooster_adb_pairing"
        const val NOTIFICATION_ID = 4305
        const val ACTION_START = "com.thapp.gamebooster.adb.NOTIFICATION_START"
        const val ACTION_PAIR = "com.thapp.gamebooster.adb.NOTIFICATION_REPLY"
        const val ACTION_STOP = "com.thapp.gamebooster.adb.NOTIFICATION_STOP"
        const val EXTRA_PORT = "adb_pair_port"
        const val EXTRA_PORT_HINT = "adb_pair_port_hint"
        const val REMOTE_INPUT_CODE = "adb_pair_code"
    }
}
