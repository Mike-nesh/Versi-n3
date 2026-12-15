package com.thapp.gamebooster.infrastructure.ipc

import android.os.Process
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface NativeProtocolSupport {
    data class GbmdV2(val telemetry: SubsystemDiagnostics) : NativeProtocolSupport
    data object LegacyV1Only : NativeProtocolSupport
    data object Unavailable : NativeProtocolSupport
}

@Singleton
class LocalSocketClientAdapter @Inject constructor() {

    suspend fun ping(): LegacyControlReply = withContext(Dispatchers.IO) {
        NativeIpcBridge.legacyControl(Process.myUid(), NativeIpcBridge.OP_PING)
    }

    suspend fun status(): LegacyControlReply = withContext(Dispatchers.IO) {
        NativeIpcBridge.legacyControl(Process.myUid(), NativeIpcBridge.OP_STATUS)
    }

    suspend fun shutdownByUserAction(): LegacyControlReply = withContext(Dispatchers.IO) {
        NativeIpcBridge.legacyControl(Process.myUid(), NativeIpcBridge.OP_SHUTDOWN)
    }

    suspend fun probeDaemon(): DaemonProbeSnapshot = withContext(Dispatchers.IO) {
        NativeIpcBridge.probeDaemon(Process.myUid())
    }

    suspend fun readDiagnostics(subsystemId: Int): SubsystemDiagnostics =
        withContext(Dispatchers.IO) {
            require(subsystemId in NativeIpcBridge.MIN_SUBSYSTEM_ID..NativeIpcBridge.MAX_SUBSYSTEM_ID)
            NativeIpcBridge.readDiagnostics(Process.myUid(), subsystemId)
        }

    suspend fun readAllSubsystemDiagnostics(): List<SubsystemDiagnostics> =
        withContext(Dispatchers.IO) {
            NativeIpcBridge.readAllSubsystemDiagnostics(Process.myUid())
        }

    suspend fun sendCommand(
        subsystemId: Int,
        opcode: Int,
        payload: String = "",
    ): SubsystemCommandReply = withContext(Dispatchers.IO) {
        val encoded = if (payload.isEmpty()) EMPTY_BYTES else payload.toByteArray(Charsets.UTF_8)
        NativeIpcBridge.sendCommand(Process.myUid(), subsystemId, opcode, encoded)
    }

    suspend fun updateSessionTarget(
        active: Boolean,
        pid: Int = -1,
        profile: Int = 0,
        packageName: String = "",
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            NativeIpcBridge.updateSessionTarget(
                clientUid = Process.myUid(),
                active = active,
                pid = pid,
                profile = profile,
                packageName = packageName,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    suspend fun probeProtocol(): NativeProtocolSupport = withContext(Dispatchers.IO) {
        try {
            NativeProtocolSupport.GbmdV2(readDiagnostics(TELEMETRY_SUBSYSTEM_ID))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (legacyStatusAlive()) NativeProtocolSupport.LegacyV1Only
            else NativeProtocolSupport.Unavailable
        }
    }

    private suspend fun legacyStatusAlive(): Boolean = try {
        status().successful
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private companion object {
        const val TELEMETRY_SUBSYSTEM_ID = 11
        val EMPTY_BYTES = ByteArray(0)
    }
}
