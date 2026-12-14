package com.thapp.gamebooster.infrastructure.compat.detector

import com.thapp.gamebooster.infrastructure.compat.detector.CapturedTopologySource
import com.thapp.gamebooster.domain.policies.compat.CompatibilityPolicy
import android.app.GameManager
import android.content.Context
import android.os.PerformanceHintManager
import android.os.PowerManager
import android.os.Build
import android.provider.Settings
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.NodeEvidence
import com.thapp.gamebooster.domain.models.compat.NodePresence
import com.thapp.gamebooster.domain.models.compat.PlatformCapabilities
import com.thapp.gamebooster.domain.models.compat.ProbeState
import com.thapp.gamebooster.engines.thermal.ThermalHeadroomReader
import com.thapp.gamebooster.engines.thermal.ThermalHeadroomReading
import com.thapp.gamebooster.privileged.command.HardwareInventoryReader
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.privileged.ipc.PrivilegedServiceClient
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PlatformCapabilityDetector @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: PrivilegedServiceClient,
    private val headroom: ThermalHeadroomReader,
) {
    suspend fun detect(auth: AuthorizationState): PlatformInspection = withContext(Dispatchers.IO) {

        val selected = auth.mode == AuthorizationMode.ROOT_DIRECT && auth.isRootAvailable
        val raw = try {
            if (selected) client.execute(SystemCommand.HardwareInventory,
                selected, 5000L)
                .takeIf { it.isSuccess }?.stdout
            else HardwareInventoryReader.capture()
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { null }
        val captured = raw?.let { runCatching { CapturedTopologySource(it) }.getOrNull() }?.takeIf {
            !selected || CompatibilityPolicy.channelReady(auth.mode,
                it.uid, true, true)
        }
        val topology = captured?.let { HardwareTopologyDetector(it).detect() }
        val game = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            runCatching { context.getSystemService(GameManager::class.java)?.gameMode }.getOrNull() else null
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            runCatching { context.getSystemService(
                PerformanceHintManager::class.java)?.preferredUpdateRateNanos }.getOrNull() else null
        val thermal = headroom.read() as? ThermalHeadroomReading.Available
        val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            runCatching { context.getSystemService(
                PowerManager::class.java)?.currentThermalStatus }.getOrNull() else null
        val nodes = HardwareInventoryReader.candidates.map { path ->
            NodeEvidence(path, captured?.presence(path) ?: NodePresence.UNKNOWN, captured?.read(path),
                captured?.writable(path), auth.mode)
        }
        PlatformInspection(PlatformCapabilities(
            gameModeService = if (game != null && game > 0) ProbeState.OBSERVED else ProbeState.UNVERIFIED,
            ownGameMode = game,
            adpfService = if (hint != null && hint > 0) ProbeState.OBSERVED else ProbeState.UNVERIFIED,
            preferredHintRateNanos = hint?.takeIf { it > 0 },
            thermalHeadroom = thermal?.headroom, thermalStatus = status,
            privateDnsMode = setting("private_dns_mode"), freezerConfigured = setting("cached_apps_freezer"),
            nodes = nodes, channel = auth.mode, observedAtMillis = System.currentTimeMillis(),
        ), topology)
    }

    private fun setting(key: String): String? = runCatching { Settings.Global.getString(
        context.contentResolver, key) }.getOrNull()
}
