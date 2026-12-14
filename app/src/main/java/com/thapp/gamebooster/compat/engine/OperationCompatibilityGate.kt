package com.thapp.gamebooster.compat.engine

import android.app.NotificationManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.os.SystemClock
import android.os.Build
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.domain.policies.compat.CompatibilityPolicy
import com.thapp.gamebooster.core.operation.CatalogExecutionPolicy
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.operation.OperationRegistry
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbConnectionTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelCommandTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.RemoteInputPairingService
import com.thapp.gamebooster.privileged.root.RootValidator
import com.thapp.gamebooster.privileged.root.RootEngine
import com.thapp.gamebooster.privileged.command.ExecutionChannel
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.presentation.catalog.catalogText
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class OperationCompatibilityGate @Inject constructor(
    @ApplicationContext private val context: Context,
    private val root: RootEngine,
    private val adbTunnel: AdbTunnelCommandTransport,
    private val pairing: RemoteInputPairingService,
) {
    @Volatile private var verifiedChannelMode: AuthorizationMode? = null
    @Volatile private var verifiedChannelAtMs: Long = 0L

    fun canonical(id: OperationId): OperationId = aliases[id] ?: id

    suspend fun deny(
        number: Int, pkg: String, value: String?, selected: AuthorizationMode,
    ): OperationReport? = withContext(Dispatchers.IO) {
        val id = OperationId.fromLegacyNumber(number)
            ?: return@withContext denied(R.string.compat_gate_unknown)
        val target = canonical(id)
        val descriptor = OperationRegistry.get(target)
        CatalogExecutionPolicy.blockReason(descriptor)?.let {
            return@withContext OperationReport.notExecuted(
                context.catalogText(descriptor.advertisedTitle),
                context.getString(R.string.compat_gate_title),
                context.catalogText(it),
                verificationStatus = VerificationStatus.NOT_SUPPORTED,
                operationId = id.name,
            )
        }
        if (!CompatibilityPolicy.acceptsAuthorizationMode(id.requiredMode, selected))
            return@withContext denied(R.string.compat_gate_channel)
        if (id.requiredMode != com.thapp.gamebooster.core.operation.OperationMode.NORMAL &&
            !channelReady(selected)
        ) return@withContext denied(R.string.compat_gate_channel)
        if (descriptor.requiresGame && (pkg == context.packageName ||
                context.packageManager.getLaunchIntentForPackage(pkg) == null)
        ) return@withContext denied(R.string.compat_gate_unknown)
        if (id in setOf(OperationId.AUTO_DND_AL_DETECTAR_JUEGO,
            OperationId.DND_TEMPORAL_CON_TEMPORIZADOR_30M_1H_2H,
                OperationId.MODO_CONCENTRACION_DND_SILENCIAR_MENSAJERIA) &&
            context.getSystemService(NotificationManager::class.java)
                ?.isNotificationPolicyAccessGranted != true
        ) return@withContext denied(R.string.compat_gate_permission)
        if (id == OperationId.OVERLAY_METRICS && !Settings.canDrawOverlays(context))
            return@withContext denied(R.string.compat_gate_permission)
        if (id in setOf(OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE, OperationId.FORZAR_90HZ_EQUILIBRADO,
            OperationId.FORZAR_60HZ_AHORRO_TERMICO)) {
            val hz = value?.toFloatOrNull() ?: when (id) {
                OperationId.FORZAR_90HZ_EQUILIBRADO -> BALANCED_REFRESH_HZ
                OperationId.FORZAR_60HZ_AHORRO_TERMICO -> LOW_POWER_REFRESH_HZ
                else -> HIGH_REFRESH_HZ
            }
            val display = context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            val rates = display?.supportedModes.orEmpty().flatMap { mode ->
                listOf(mode.refreshRate) +
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                        mode.alternativeRefreshRates.toList() else emptyList()
            }
            if (rates.none { kotlin.math.abs(it - hz) < REFRESH_TOLERANCE_HZ })
                return@withContext denied(R.string.compat_gate_selection)
        }
        null
    }

    suspend fun beforeWrite(command: SystemCommand.ApplyValue, mode: AuthorizationMode) {
        check(mode != AuthorizationMode.NORMAL &&
            mode != AuthorizationMode.UNAVAILABLE) {
            context.getString(R.string.compat_gate_channel)
        }
        check(channelReady(mode)) { context.getString(R.string.compat_gate_channel) }
        val previous = when (mode) {
            AuthorizationMode.ROOT_DIRECT ->
                root.execute(SystemCommand.ReadValue(command.value.key), ROOT_READ_TIMEOUT_MILLIS)
            AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS -> {
                val state = pairing.pairingState.value as? AdbPairingState.Connected
                    ?: error(context.getString(R.string.compat_gate_channel))
                adbTunnel.execute(
                    SystemCommand.ReadValue(command.value.key),
                    ROOT_READ_TIMEOUT_MILLIS,
                    channelFor(state),
                )
            }
        }
        if (!previous.isSuccess) verifiedChannelMode = null
        check(previous.isSuccess) { context.getString(R.string.compat_gate_unknown) }
    }

    private suspend fun channelReady(mode: AuthorizationMode): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (verifiedChannelMode == mode && now - verifiedChannelAtMs in 0L until CHANNEL_VERIFY_TTL_MS) {
            if (mode == AuthorizationMode.ROOT_DIRECT ||
                (pairing.pairingState.value is AdbPairingState.Connected && adbTunnel.isConnected())
            ) {
                return true
            }
        }
        val ready = probeChannelReady(mode)
        if (ready) {
            verifiedChannelMode = mode
            verifiedChannelAtMs = SystemClock.elapsedRealtime()
        } else if (verifiedChannelMode == mode) {
            verifiedChannelMode = null
        }
        return ready
    }

    private suspend fun probeChannelReady(mode: AuthorizationMode): Boolean = when (mode) {
        AuthorizationMode.ROOT_DIRECT -> {
            val identity = root.execute(SystemCommand.Identity, ROOT_IDENTITY_TIMEOUT_MILLIS)
            val uid = RootValidator.parseUid(identity.stdout)
            CompatibilityPolicy.channelReady(mode, uid, identity.isSuccess, identity.isSuccess)
        }
        AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS -> {
            val state = pairing.pairingState.value as? AdbPairingState.Connected
            if (state == null || !adbTunnel.isConnected()) false else try {
                val identity = adbTunnel.execute(
                    SystemCommand.Identity,
                    ADB_IDENTITY_TIMEOUT_MILLIS,
                    channelFor(state),
                )
                CompatibilityPolicy.channelReady(
                    mode, if (identity.stdout.contains("uid=2000")) 2000 else null,
                    identity.isSuccess, identity.isSuccess,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
        else -> false
    }

    private fun channelFor(state: AdbPairingState.Connected): ExecutionChannel =
        if (state.transport == AdbConnectionTransport.LEGACY_RSA) {
            ExecutionChannel.SHELL_LEGACY
        } else {
            ExecutionChannel.SHELL_TLS
        }

    private fun denied(message: Int) = OperationReport.notExecuted(
        context.getString(R.string.compat_gate_title),
        context.getString(R.string.compat_gate_title),
        context.getString(message),
        verificationStatus = VerificationStatus.NOT_VERIFIED,
    )

    private companion object {

        const val HIGH_REFRESH_HZ = 120f
        const val BALANCED_REFRESH_HZ = 90f
        const val LOW_POWER_REFRESH_HZ = 60f
        const val REFRESH_TOLERANCE_HZ = 1f
        const val ROOT_READ_TIMEOUT_MILLIS = 2_500L
        const val ROOT_IDENTITY_TIMEOUT_MILLIS = 1_500L
        const val ADB_IDENTITY_TIMEOUT_MILLIS = 2_000L
        const val CHANNEL_VERIFY_TTL_MS = 5_000L
        val aliases = mapOf(
            OperationId.MODO_CONCENTRACION_DND_SILENCIAR_MENSAJERIA to OperationId.AUTO_DND_AL_DETECTAR_JUEGO,
            OperationId.FORZAR_90HZ_EQUILIBRADO to OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE,
            OperationId.FORZAR_60HZ_AHORRO_TERMICO to OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE,
            OperationId.REDUCCION_DE_RESOLUCION_AL_75_SAFE_TEST to OperationId.REDUCCION_DE_RESOLUCION_AL_85_SAFE_TEST,
            OperationId.DNS_PRIVADO_GOOGLE_8_8_8_8 to OperationId.DNS_PRIVADO_CLOUDFLARE_1_1_1_1,
            OperationId.DNS_PRIVADO_QUAD9_9_9_9_9 to OperationId.DNS_PRIVADO_CLOUDFLARE_1_1_1_1,
            OperationId.DNS_PRIVADO_MODO_OPORTUNISTA_DOT to OperationId.DNS_PRIVADO_CLOUDFLARE_1_1_1_1,
            OperationId.GAME_MODE_API_MODO_BATTERY to OperationId.GAME_MODE_API_MODO_PERFORMANCE,
            OperationId.GOBERNADOR_CPU_A_SCHEDUTIL_BALANCE_TERMICO to OperationId.GOBERNADOR_CPU_A_PERFORMANCE_EN_TODOS_LOS_CLUSTERES,
        )
    }
}
