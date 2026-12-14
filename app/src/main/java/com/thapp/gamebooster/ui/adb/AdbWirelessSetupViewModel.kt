package com.thapp.gamebooster.ui.adb

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.R
import com.thapp.gamebooster.engines.authorization.AdbShellConnectionResult
import com.thapp.gamebooster.engines.authorization.AdbShellConnectionUseCase
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbConnectionTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbNotificationPairingState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingNotificationController
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelOrchestrator
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelState
import com.thapp.gamebooster.infrastructure.adb_wireless.MdnsAdbDiscovery
import com.thapp.gamebooster.infrastructure.adb_wireless.RemoteInputPairingService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.ConnectException
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val API_LOCAL_NETWORK_PERMISSION = 37
private const val ADB_RECONNECT_CHECK_MS = 18_000L
private const val ADB_DISCOVERY_WAIT_MS = 6_000L

private fun isTlsSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

private fun wirelessDebuggingEnabled(context: Context): Boolean =
    isTlsSupported() && runCatching {
        Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
    }.getOrDefault(false)

private fun canAutoUseLocalNetwork(context: Context): Boolean =
    Build.VERSION.SDK_INT < API_LOCAL_NETWORK_PERMISSION || ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_LOCAL_NETWORK,
    ) == PackageManager.PERMISSION_GRANTED

private fun shouldAutoReconnect(
    permissionGranted: Boolean,
    service: RemoteInputPairingService,
    connecting: Boolean,
    pairing: Boolean,
): Boolean {
    if (!isTlsSupported() || !permissionGranted || !service.canAutomaticallyReconnect()) return false
    if (connecting || pairing || service.isOperationInProgress()) return false
    val state = service.pairingState.value
    if (state is AdbPairingState.Connected) return false
    return state !is AdbPairingState.AuthorizationRevoked
}

private suspend fun discoverOwnConnectionPort(
    discovery: MdnsAdbDiscovery,
    pairing: RemoteInputPairingService,
): Int? {
    val addresses = localDeviceIpAddresses()
    val cached = selectOwnAdbConnectPort(discovery.services.value, addresses)
    if (cached != null) return cached
    val found = if (discovery.start()) {
        withTimeoutOrNull(ADB_DISCOVERY_WAIT_MS) {
            discovery.services.first { services ->
                selectOwnAdbConnectPort(services, addresses) != null
            }
        }
    } else {
        null
    }
    return found?.let { selectOwnAdbConnectPort(it, addresses) }
        ?: pairing.lastVerifiedPort()
}

enum class ConnectionCenterStatus {
    DISCONNECTED,
    NEEDS_ACTIVATION,
    PAIRING,
    CONNECTING,
    PAIRED_NEEDS_CONNECTION,
    CONNECTED_VERIFIED,
    ADB_VERIFIED_TUNNEL_INACTIVE,
    PERMISSION_REVOKED,
    ERROR,
    NOT_COMPATIBLE,
}

internal fun connectionCenterStatus(
    pairing: AdbPairingState,
    tunnel: AdbTunnelState,
    attempted: Boolean,
): ConnectionCenterStatus = when {
    pairing is AdbPairingState.Unsupported -> ConnectionCenterStatus.NOT_COMPATIBLE
    pairing is AdbPairingState.AuthorizationRevoked -> ConnectionCenterStatus.PERMISSION_REVOKED
    tunnel is AdbTunnelState.Ready || tunnel is AdbTunnelState.VipGrace ->
        ConnectionCenterStatus.CONNECTED_VERIFIED
    pairing == AdbPairingState.Pairing -> ConnectionCenterStatus.PAIRING
    pairing == AdbPairingState.Connecting ||
        tunnel is AdbTunnelState.Starting ||
        tunnel is AdbTunnelState.Recovering -> ConnectionCenterStatus.CONNECTING
    pairing is AdbPairingState.Failure || tunnel is AdbTunnelState.Failed ||
        tunnel is AdbTunnelState.RestorationPending -> ConnectionCenterStatus.ERROR
    pairing is AdbPairingState.Connected -> ConnectionCenterStatus.ADB_VERIFIED_TUNNEL_INACTIVE
    pairing == AdbPairingState.PairedAwaitingConnection ->
        ConnectionCenterStatus.PAIRED_NEEDS_CONNECTION
    attempted -> ConnectionCenterStatus.DISCONNECTED
    else -> ConnectionCenterStatus.NEEDS_ACTIVATION
}

@HiltViewModel
class AdbWirelessSetupViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val pairing: RemoteInputPairingService,
    private val discovery: MdnsAdbDiscovery,
    private val connectionUseCase: AdbShellConnectionUseCase,
    private val notificationController: AdbPairingNotificationController,
    private val tunnel: AdbTunnelOrchestrator,
) : ViewModel() {
    private val status = MutableStateFlow(
        when {
            !isTlsSupported() -> context.getString(R.string.adb_ui_vm_initial_legacy_prompt)
            pairing.hasSavedPairing() -> context.getString(R.string.adb_ui_vm_saved_pairing)
            else -> context.getString(R.string.adb_ui_vm_initial_prompt)
        },
    )
    val message = status.asStateFlow()
    private val connectionStatus = MutableStateFlow(
        context.getString(
            if (isTlsSupported()) R.string.adb_ui_vm_connect_auto_hint
            else R.string.adb_ui_vm_connect_legacy_hint,
        ),
    )
    val connectionMessage = connectionStatus.asStateFlow()
    private val connectingState = MutableStateFlow(false)
    val connecting = connectingState.asStateFlow()
    private val pairingInProgress = MutableStateFlow(false)
    private val connectionAttempted = MutableStateFlow(false)
    val centerStatus = combine(
        pairing.pairingState,
        tunnel.state,
        connectionAttempted,
    ) { pairingState, tunnelState, attempted ->
        connectionCenterStatus(pairingState, tunnelState, attempted)
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        ConnectionCenterStatus.NEEDS_ACTIVATION,
    )
    val pairingState = pairing.pairingState
    val notificationPairingState = notificationController.pairingState
    val tunnelState = tunnel.state

    init {

        viewModelScope.launch {
            status.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { visible ->
                if (visible) while (isActive) {
                    val tunnelBusy = tunnel.state.value is AdbTunnelState.Starting ||
                        tunnel.state.value is AdbTunnelState.Recovering
                    if (tunnelBusy || pairing.isOperationInProgress() || tunnel.verifyActiveTunnel() != null) {
                        delay(ADB_RECONNECT_CHECK_MS)
                        continue
                    }
                    if (isTlsSupported()) {
                        if (!wirelessDebuggingEnabled(context)) {
                            pairing.markWirelessUnavailable()
                        } else if (pairing.pairingState.value is AdbPairingState.Connected &&
                            !connectingState.value && !pairingInProgress.value
                        ) {
                            pairing.recheckExistingConnection()
                        } else if (shouldAutoReconnect(
                                canAutoUseLocalNetwork(context),
                                pairing,
                                connectingState.value,
                                pairingInProgress.value,
                            )
                        ) {
                            connectWirelessAdb("")
                        }
                    } else if (pairing.pairingState.value is AdbPairingState.Connected &&
                        !connectingState.value && !pairingInProgress.value
                    ) {
                        pairing.recheckExistingConnection()
                    }
                    delay(ADB_RECONNECT_CHECK_MS)
                }
            }
        }
        viewModelScope.launch {
            notificationController.pairingState.collect { result ->
                if (result is AdbNotificationPairingState.Successful &&
                    wirelessDebuggingEnabled(context) &&
                    !connectingState.value
                ) {

                    connectWirelessAdb("")
                }
            }
        }
    }

    fun onScreenResumed() {
        viewModelScope.launch {
            val tunnelBusy = tunnel.state.value is AdbTunnelState.Starting ||
                tunnel.state.value is AdbTunnelState.Recovering
            if (tunnelBusy || pairing.isOperationInProgress() || tunnel.verifyActiveTunnel() != null) {
                return@launch
            }
            if (!isTlsSupported()) {
                if (pairing.pairingState.value is AdbPairingState.Connected && !connectingState.value) {
                    pairing.recheckExistingConnection()
                }
                return@launch
            }
            if (!wirelessDebuggingEnabled(context)) {
                pairing.markWirelessUnavailable()
                return@launch
            }
            if (pairing.pairingState.value is AdbPairingState.Connected) {
                if (!pairing.recheckExistingConnection() && shouldAutoReconnect(
                        canAutoUseLocalNetwork(context),
                        pairing,
                        connectingState.value,
                        pairingInProgress.value,
                    )
                ) {
                    connectWirelessAdb("")
                }
            } else if (shouldAutoReconnect(
                    canAutoUseLocalNetwork(context),
                    pairing,
                    connectingState.value,
                    pairingInProgress.value,
                )
            ) {
                connectWirelessAdb("")
            }
        }
    }

    fun startNotificationPairing(portText: String): Boolean {
        val cleaned = portText.trim()
        val hint = cleaned.toIntOrNull()
        if (cleaned.isNotEmpty() && (hint == null || hint !in 1024..65535)) {
            status.value = context.getString(R.string.adb_ui_vm_port_hint_invalid)
            return false
        }
        val started = notificationController.requestNotificationPairing(hint)
        status.value = context.getString(
            if (started) R.string.adb_ui_vm_notif_ready
            else R.string.adb_ui_vm_notif_blocked,
        )
        return started
    }

    fun stopNotificationPairing() {
        notificationController.stopNotificationPairing()
        status.value = context.getString(R.string.adb_ui_vm_notif_cancelled)
    }

    fun notificationPermissionDenied() {
        status.value = context.getString(R.string.adb_ui_vm_notif_perm_denied)
    }

    fun pair(portText: String, sixDigitCode: CharArray) {
        val port = portText.toIntOrNull()
        if (port == null || port !in 1024..65535 || sixDigitCode.size != 6 ||
            sixDigitCode.any { !it.isDigit() }
        ) {
            sixDigitCode.fill('\u0000')
            status.value = context.getString(R.string.adb_ui_vm_pair_invalid_input)
            return
        }
        if (pairingInProgress.value) {
            sixDigitCode.fill('\u0000')
            status.value = context.getString(R.string.adb_ui_vm_pair_already_running)
            return
        }
        viewModelScope.launch {
            pairingInProgress.value = true
            var completed = false
            try {
                completed = pairing.pairExplicitly(port, sixDigitCode)
                status.value = if (completed) {
                    context.getString(R.string.adb_ui_vm_pair_succeeded)
                } else {
                    (pairing.pairingState.value as? AdbPairingState.Failure)?.reason
                        ?: context.getString(R.string.adb_ui_vm_pair_failed_generic)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status.value = context.getString(R.string.adb_ui_vm_pair_failed_check)
            } finally {
                pairingInProgress.value = false
                sixDigitCode.fill('\u0000')
            }
            if (completed) connectWirelessAdb("")
        }
    }

    private fun showConnectionStatus(text: String) {
        connectionStatus.value = text
        status.value = text
    }

    fun connectWirelessAdb(portText: String) {
        val entered = portText.trim()
        val manualPort = if (!isTlsSupported() && entered.isEmpty()) {
            5555
        } else {
            entered.toIntOrNull()
        }
        if (entered.isNotEmpty() && (manualPort == null || manualPort !in 1024..65535)) {
            showConnectionStatus(context.getString(R.string.adb_ui_vm_connect_port_invalid))
            return
        }
        if (connectingState.value) return

        connectingState.value = true
        connectionAttempted.value = true
        viewModelScope.launch {
            try {
                val liveTunnel = tunnel.verifyActiveTunnel()
                if (liveTunnel != null && (manualPort == null || manualPort == liveTunnel.port)) {
                    val transport = (pairing.pairingState.value as? AdbPairingState.Connected)?.transport
                        ?: if (isTlsSupported()) {
                            AdbConnectionTransport.TLS
                        } else {
                            AdbConnectionTransport.LEGACY_RSA
                        }
                    val transportName = context.getString(
                        if (transport == AdbConnectionTransport.LEGACY_RSA) {
                            R.string.adb_ui_vm_transport_rsa
                        } else {
                            R.string.adb_ui_vm_transport_tls
                        },
                    )
                    showConnectionStatus(
                        context.getString(R.string.adb_ui_vm_verified_tunnel_ready, transportName),
                    )
                    return@launch
                }
                var port = manualPort
                if (port == null) {
                    showConnectionStatus(context.getString(R.string.adb_ui_vm_searching_own_port))
                    port = discoverOwnConnectionPort(discovery, pairing)
                    if (port == null) {
                        showConnectionStatus(context.getString(R.string.adb_ui_vm_own_port_not_found))
                        return@launch
                    }
                }
                val legacy = !isTlsSupported()
                showConnectionStatus(
                    context.getString(
                        if (legacy) R.string.adb_ui_vm_verifying_legacy
                        else R.string.adb_ui_vm_verifying_tls,
                        port,
                    ),
                )
                when (val result = connectionUseCase(port)) {
                    is AdbShellConnectionResult.Failed ->
                        showConnectionStatus(result.reason)
                    is AdbShellConnectionResult.Verified -> {
                        val transportName = context.getString(
                            if (result.transport == AdbConnectionTransport.LEGACY_RSA) {
                                R.string.adb_ui_vm_transport_rsa
                            } else {
                                R.string.adb_ui_vm_transport_tls
                            },
                        )
                        showConnectionStatus(
                            when {
                                result.tunnelStarted -> context.getString(
                                    R.string.adb_ui_vm_verified_tunnel_ready,
                                    transportName,
                                )
                                result.tunnelState is AdbTunnelState.VipRequired -> context.getString(
                                    R.string.adb_ui_vm_verified_vip_required,
                                    transportName,
                                )
                                else -> context.getString(
                                    R.string.adb_ui_vm_verified_tunnel_not_started,
                                    transportName,
                                )
                            },
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                showConnectionStatus(context.getString(R.string.adb_ui_vm_connect_cancelled))
                throw cancelled
            } catch (error: Exception) {
                showConnectionStatus(
                    context.getString(
                        when (error) {
                            is ConnectException -> R.string.adb_ui_vm_connect_err_refused
                            is SocketTimeoutException -> R.string.adb_ui_vm_connect_err_timeout
                            is SSLHandshakeException -> R.string.adb_ui_vm_connect_err_tls
                            is SecurityException -> R.string.adb_ui_vm_connect_err_security
                            else -> R.string.adb_ui_vm_connect_err_generic
                        },
                    ),
                )
            } finally {
                connectingState.value = false
            }
        }
    }

    fun disconnectTunnel() {
        connectionAttempted.value = true
        viewModelScope.launch {
            val restored = tunnel.disconnect()
            status.value = context.getString(
                if (restored) R.string.adb_ui_vm_disconnect_ok
                else R.string.adb_ui_vm_disconnect_incomplete,
            )
        }
    }

    override fun onCleared() {
        discovery.stop()
        notificationController.stopNotificationPairing()
        pairingInProgress.value = false
    }
}
