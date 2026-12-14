package com.thapp.gamebooster.infrastructure.ipc

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface NativeProtocolSupport {
    data class GbmdV2(val telemetry: GbmdCodec.Diagnostics) : NativeProtocolSupport
    data object LegacyV1Only : NativeProtocolSupport
    data object Unavailable : NativeProtocolSupport
}

@Singleton
class LocalSocketClientAdapter @Inject constructor() {
    private val nextSequence = AtomicLong(1L)

    suspend fun ping(): BinaryProtocolCodec.Reply =
        legacyRequest(BinaryProtocolCodec.PING)

    suspend fun status(): BinaryProtocolCodec.Reply =
        legacyRequest(BinaryProtocolCodec.STATUS)

    suspend fun shutdownByUserAction(): BinaryProtocolCodec.Reply =
        legacyRequest(BinaryProtocolCodec.SHUTDOWN)

    suspend fun readDiagnostics(subsystemId: Int): GbmdCodec.Diagnostics =
        withContext(Dispatchers.IO) {
            require(subsystemId in GbmdCodec.MIN_SUBSYSTEM_ID..GbmdCodec.MAX_SUBSYSTEM_ID)
            val sequence = sequence()
            withAuthorizedSocket { socket ->
                val output = DataOutputStream(socket.outputStream)
                val input = DataInputStream(socket.inputStream)
                output.write(GbmdCodec.diagnosticRequest(subsystemId, sequence))
                output.flush()
                val reply = GbmdCodec.readFrom(input)
                GbmdCodec.decodeDiagnostics(reply, subsystemId, sequence)
            }
        }

    suspend fun readAllSubsystemDiagnostics(): List<GbmdCodec.Diagnostics> =
        (GbmdCodec.MIN_SUBSYSTEM_ID..GbmdCodec.MAX_SUBSYSTEM_ID).map { readDiagnostics(it) }

    suspend fun sendCommand(
        subsystemId: Int,
        opcode: Int,
        payload: String = "",
    ): GbmdCodec.CommandReply = withContext(Dispatchers.IO) {
        val encoded = payload.toByteArray(Charsets.UTF_8)
        withAuthorizedSocket { socket ->
            val output = DataOutputStream(socket.outputStream)
            val input = DataInputStream(socket.inputStream)
            val sequence = sequence()
            output.write(GbmdCodec.commandRequest(subsystemId, opcode, encoded, sequence))
            output.flush()
            GbmdCodec.decodeCommandReply(GbmdCodec.readFrom(input), subsystemId, opcode, sequence)
        }
    }

    suspend fun updateSessionTarget(
        active: Boolean,
        pid: Int = -1,
        profile: Int = 0,
        packageName: String = "",
    ): Boolean = withContext(Dispatchers.IO) {
        val opcode = if (active) GbmdCodec.SESSION_START else GbmdCodec.SESSION_STOP
        val payload = if (!active) "" else buildString {
            append("profile=").append(profile.coerceIn(0, 3))
            if (pid > 1) append(";pid=").append(pid)
            if (packageName.isNotBlank()) append(";pkg=").append(packageName.take(160))
        }
        try {
            sendCommand(0, opcode, payload).successful
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    suspend fun probeProtocol(): NativeProtocolSupport = withContext(Dispatchers.IO) {
        try {
            NativeProtocolSupport.GbmdV2(readDiagnostics(TELEMETRY_SUBSYSTEM_ID))
        } catch (_: EOFException) {
            if (legacyStatusAlive()) NativeProtocolSupport.LegacyV1Only
            else NativeProtocolSupport.Unavailable
        } catch (_: SocketException) {
            if (legacyStatusAlive()) NativeProtocolSupport.LegacyV1Only
            else NativeProtocolSupport.Unavailable
        } catch (error: IOException) {

            if (error.message?.contains("Connection reset", ignoreCase = true) == true &&
                legacyStatusAlive()) NativeProtocolSupport.LegacyV1Only
            else throw error
        }
    }

    private suspend fun legacyStatusAlive(): Boolean = try {
        status().successful
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private suspend fun legacyRequest(operation: Int): BinaryProtocolCodec.Reply =
        withContext(Dispatchers.IO) {
            withAuthorizedSocket { socket ->
                val output = DataOutputStream(socket.outputStream)
                val input = DataInputStream(socket.inputStream)
                BinaryProtocolCodec.writeFramed(
                    output, BinaryProtocolCodec.buildRequestFrame(operation))
                BinaryProtocolCodec.decodeResponse(
                    BinaryProtocolCodec.readFramed(input), operation)
            }
        }

    private fun <T> withAuthorizedSocket(operation: (LocalSocket) -> T): T {
        val socket = LocalSocket()
        try {
            socket.connect(LocalSocketAddress(
                "gamebooster_master_v1_${Process.myUid()}",
                LocalSocketAddress.Namespace.ABSTRACT,
            ))
            socket.soTimeout = 30_000
            val peer = socket.peerCredentials
            check(peer.pid > 0 && (peer.uid == 0 || peer.uid == 2000)) {
                "Native daemon must be owned by verified root or shell."
            }
            return socket.use(operation)
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun sequence(): Long = nextSequence.getAndUpdate {
        if (it >= GbmdCodec.MAX_SEQUENCE) 1L else it + 1L
    }

    private companion object {
        const val TELEMETRY_SUBSYSTEM_ID = 11
    }
}
