package com.thapp.gamebooster.infrastructure.ipc

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

data class LegacyControlReply(
    val operation: Int,
    val status: Int,
    val message: String,
) {
    val successful: Boolean get() = status == 0
}

data class DaemonProbeSnapshot(
    val owner: Int,
    val status: String,
)

data class SubsystemDiagnostics(
    val subsystemId: Int,
    val status: Int,
    val state: Int?,
    val supported: Boolean?,
    val cycles: Long?,
    val errors: Long?,
) {
    val successful: Boolean get() = status == 0
    val statusText: String get() = NativeIpcBridge.statusLabel(status)
}

data class SubsystemCommandReply(
    val subsystemId: Int,
    val opcode: Int,
    val status: Int,
    val body: String,
) {
    val successful: Boolean get() = status == 0
    val statusText: String get() = NativeIpcBridge.statusLabel(status)
}

/**
 * Thin JNI bridge into `libgb_vpn_core.so` (Rust `ipc` + `persistence` modules).
 * Reuses thread-local direct [ByteBuffer] and [LongArray] buffers to avoid GC pressure on hot paths.
 */
object NativeIpcBridge {
    const val OP_PING = 1
    const val OP_STATUS = 2
    const val OP_SHUTDOWN = 3

    const val READ_DIAGNOSTICS = 1
    const val APPLY_TUNING = 2
    const val RESTORE_TUNING = 3
    const val SESSION_START = 4
    const val SESSION_STOP = 5
    const val QUERY = 6
    const val CONTROL = 7
    const val PUBLISH_VPN_METRICS = 8

    const val MIN_SUBSYSTEM_ID = 1
    const val MAX_SUBSYSTEM_ID = 17
    const val SUBSYSTEM_COUNT = 17
    const val MAX_CONTROL_PAYLOAD_BYTES = 256
    const val DEFAULT_TIMEOUT_MS = 3_000L

    const val DIAG_FIELDS_PER_SUBSYSTEM = 6
    const val ALL_DIAG_FIELD_COUNT = SUBSYSTEM_COUNT * DIAG_FIELDS_PER_SUBSYSTEM
    const val DIAG_NONE_SENTINEL = -1L

    const val OWNER_ABSENT = 0
    const val OWNER_SHELL = 1
    const val OWNER_ROOT = 2
    const val OWNER_ACCESS_DENIED = 3
    const val OWNER_UNVERIFIED = 4

    const val ERR_OK = 0
    const val ERR_INVALID_INPUT = -1
    const val ERR_NOT_RUNNING = -2
    const val ERR_ACCESS_DENIED = -3
    const val ERR_PEER_UNAUTHORIZED = -4
    const val ERR_TIMEOUT = -5
    const val ERR_PROTOCOL = -6
    const val ERR_IO = -7
    const val ERR_BUFFER_TOO_SMALL = -8
    const val ERR_CORRUPT = -9

    const val CODEC_PROFILE_SEAL_B64 = 1
    const val CODEC_PROFILE_OPEN_B64 = 2
    const val CODEC_SNAPSHOT_SEAL = 3
    const val CODEC_SNAPSHOT_OPEN = 4
    const val CODEC_TUNING_JOURNAL_SEAL = 5
    const val CODEC_TUNING_JOURNAL_OPEN = 6
    const val CODEC_EXTENDED_JOURNAL_SEAL_B64 = 7
    const val CODEC_EXTENDED_JOURNAL_OPEN_B64 = 8

    private const val INITIAL_IPC_BUFFER_BYTES = 4_096
    private const val MAX_IPC_BUFFER_BYTES = 65_536
    private const val INITIAL_CODEC_BUFFER_BYTES = 16_384
    private const val MAX_CODEC_BUFFER_BYTES = 262_144

    private val sequenceGenerator = AtomicInteger(1)

    @JvmField
    val isAvailable: Boolean = runCatching {
        System.loadLibrary("gb_vpn_core")
        true
    }.getOrDefault(false)

    private class ThreadBuffers {
        var ipcOut: ByteBuffer = ByteBuffer.allocateDirect(INITIAL_IPC_BUFFER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        var codecIn: ByteBuffer = ByteBuffer.allocateDirect(INITIAL_CODEC_BUFFER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        var codecOut: ByteBuffer = ByteBuffer.allocateDirect(INITIAL_CODEC_BUFFER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val diagSingle: LongArray = LongArray(DIAG_FIELDS_PER_SUBSYSTEM)
        val diagAll: LongArray = LongArray(ALL_DIAG_FIELD_COUNT)
        val intOutA: IntArray = IntArray(1)
        val intOutB: IntArray = IntArray(1)
        var utf8Scratch: ByteArray = ByteArray(INITIAL_IPC_BUFFER_BYTES)

        fun ensureIpcOut(capacity: Int): ByteBuffer {
            if (ipcOut.capacity() < capacity) {
                val next = capacity.coerceAtMost(MAX_IPC_BUFFER_BYTES)
                ipcOut = ByteBuffer.allocateDirect(next).order(ByteOrder.LITTLE_ENDIAN)
            }
            ipcOut.clear()
            return ipcOut
        }

        fun ensureCodecIn(capacity: Int): ByteBuffer {
            if (codecIn.capacity() < capacity) {
                val next = capacity.coerceAtMost(MAX_CODEC_BUFFER_BYTES)
                codecIn = ByteBuffer.allocateDirect(next).order(ByteOrder.LITTLE_ENDIAN)
            }
            codecIn.clear()
            return codecIn
        }

        fun ensureCodecOut(capacity: Int): ByteBuffer {
            if (codecOut.capacity() < capacity) {
                val next = capacity.coerceAtMost(MAX_CODEC_BUFFER_BYTES)
                codecOut = ByteBuffer.allocateDirect(next).order(ByteOrder.LITTLE_ENDIAN)
            }
            codecOut.clear()
            return codecOut
        }

        fun decodeDirectUtf8(buf: ByteBuffer, len: Int): String {
            if (len <= 0) return ""
            if (utf8Scratch.size < len) {
                utf8Scratch = ByteArray(len)
            }
            buf.position(0)
            buf.get(utf8Scratch, 0, len)
            return String(utf8Scratch, 0, len, Charsets.UTF_8)
        }
    }

    private val buffers = ThreadLocal.withInitial { ThreadBuffers() }

    fun nextSequence(): Int {
        while (true) {
            val candidate = sequenceGenerator.getAndIncrement()
            if (candidate != 0) return candidate
        }
    }

    fun statusLabel(status: Int): String = when (status) {
        0 -> "ok"
        1 -> "invalid-request"
        2 -> "unknown-subsystem"
        3 -> "unknown-operation"
        4 -> "insufficient-privilege"
        5 -> "capability-unavailable"
        6 -> "internal-failure"
        else -> "invalid-status"
    }

    fun legacyControl(
        clientUid: Int,
        operation: Int,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): LegacyControlReply {
        ensureLoaded()
        val tls = buffers.get()!!
        var outBuf = tls.ensureIpcOut(INITIAL_IPC_BUFFER_BYTES)
        var rc = nativeLegacyControl(clientUid, operation, timeoutMs, tls.intOutA, outBuf, tls.intOutB)
        if (rc == ERR_BUFFER_TOO_SMALL && tls.intOutB[0] in 1..MAX_IPC_BUFFER_BYTES) {
            outBuf = tls.ensureIpcOut(tls.intOutB[0])
            rc = nativeLegacyControl(clientUid, operation, timeoutMs, tls.intOutA, outBuf, tls.intOutB)
        }
        throwIfTransportError(rc, "legacyControl")
        val msg = tls.decodeDirectUtf8(outBuf, tls.intOutB[0])
        return LegacyControlReply(operation, tls.intOutA[0], msg)
    }

    fun probeDaemon(clientUid: Int): DaemonProbeSnapshot {
        if (!isAvailable) return DaemonProbeSnapshot(OWNER_UNVERIFIED, "")
        val tls = buffers.get()!!
        var outBuf = tls.ensureIpcOut(INITIAL_IPC_BUFFER_BYTES)
        var rc = nativeProbeDaemon(clientUid, tls.intOutA, outBuf, tls.intOutB)
        if (rc == ERR_BUFFER_TOO_SMALL && tls.intOutB[0] in 1..MAX_IPC_BUFFER_BYTES) {
            outBuf = tls.ensureIpcOut(tls.intOutB[0])
            rc = nativeProbeDaemon(clientUid, tls.intOutA, outBuf, tls.intOutB)
        }
        if (rc != ERR_OK) return DaemonProbeSnapshot(OWNER_UNVERIFIED, "")
        val msg = tls.decodeDirectUtf8(outBuf, tls.intOutB[0])
        return DaemonProbeSnapshot(tls.intOutA[0], msg)
    }

    /**
     * Reads a single subsystem's diagnostics into caller-provided [outFields] (`size >= 6`)
     * with zero JVM allocations.
     */
    fun readDiagnosticsInto(
        clientUid: Int,
        subsystemId: Int,
        outFields: LongArray,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): Int {
        if (!isAvailable) return ERR_NOT_RUNNING
        return nativeReadDiagnostics(clientUid, subsystemId, nextSequence(), timeoutMs, outFields)
    }

    fun readDiagnostics(
        clientUid: Int,
        subsystemId: Int,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): SubsystemDiagnostics {
        ensureLoaded()
        val tls = buffers.get()!!
        val rc = nativeReadDiagnostics(clientUid, subsystemId, nextSequence(), timeoutMs, tls.diagSingle)
        throwIfTransportError(rc, "readDiagnostics")
        return unpackDiagnostics(tls.diagSingle, 0)
    }

    /**
     * Reads all 17 subsystems in one native call directly into [outFields] (`size >= 102`)
     * with zero JVM allocations.
     */
    fun readAllDiagnosticsInto(
        clientUid: Int,
        outFields: LongArray,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): Int {
        if (!isAvailable) return ERR_NOT_RUNNING
        val tls = buffers.get()!!
        return nativeReadAllDiagnostics(clientUid, nextSequence(), timeoutMs, outFields, tls.intOutA)
    }

    fun readAllSubsystemDiagnostics(
        clientUid: Int,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): List<SubsystemDiagnostics> {
        ensureLoaded()
        val tls = buffers.get()!!
        val rc = nativeReadAllDiagnostics(clientUid, nextSequence(), timeoutMs, tls.diagAll, tls.intOutA)
        throwIfTransportError(rc, "readAllSubsystemDiagnostics")
        val count = tls.intOutA[0].coerceIn(0, SUBSYSTEM_COUNT)
        return List(count) { idx -> unpackDiagnostics(tls.diagAll, idx * DIAG_FIELDS_PER_SUBSYSTEM) }
    }

    fun sendCommand(
        clientUid: Int,
        subsystemId: Int,
        opcode: Int,
        payload: ByteArray,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): SubsystemCommandReply {
        ensureLoaded()
        val tls = buffers.get()!!
        val seq = nextSequence()
        var outBuf = tls.ensureIpcOut(INITIAL_IPC_BUFFER_BYTES)
        var rc = nativeSendCommand(
            clientUid,
            subsystemId,
            opcode,
            payload,
            payload.size,
            seq,
            timeoutMs,
            tls.intOutA,
            outBuf,
            tls.intOutB,
        )
        if (rc == ERR_BUFFER_TOO_SMALL && tls.intOutB[0] in 1..MAX_IPC_BUFFER_BYTES) {
            outBuf = tls.ensureIpcOut(tls.intOutB[0])
            rc = nativeSendCommand(
                clientUid,
                subsystemId,
                opcode,
                payload,
                payload.size,
                nextSequence(),
                timeoutMs,
                tls.intOutA,
                outBuf,
                tls.intOutB,
            )
        }
        throwIfTransportError(rc, "sendCommand")
        val body = tls.decodeDirectUtf8(outBuf, tls.intOutB[0])
        return SubsystemCommandReply(subsystemId, opcode, tls.intOutA[0], body)
    }

    fun updateSessionTarget(
        clientUid: Int,
        active: Boolean,
        pid: Int,
        profile: Int,
        packageName: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): Boolean {
        if (!isAvailable) return false
        val tls = buffers.get()!!
        val pkgBytes = if (active && packageName.isNotBlank()) {
            packageName.trim().take(160).toByteArray(Charsets.UTF_8)
        } else {
            null
        }
        val rc = nativeUpdateSession(
            clientUid,
            active,
            pid,
            profile.coerceIn(0, 3),
            pkgBytes,
            nextSequence(),
            timeoutMs,
            tls.intOutA,
        )
        return rc == ERR_OK && tls.intOutA[0] == 0
    }

    /**
     * Executes a Rust binary codec seal/open transform using reusable direct buffers.
     */
    fun codecTransform(op: Int, input: ByteArray): ByteArray {
        ensureLoaded()
        if (input.size > MAX_CODEC_BUFFER_BYTES) {
            throw IllegalArgumentException("Codec input exceeds maximum allowed size.")
        }
        val tls = buffers.get()!!
        val inBuf = tls.ensureCodecIn(input.size.coerceAtLeast(1))
        inBuf.put(input)
        var outBuf = tls.ensureCodecOut((input.size * 2).coerceIn(INITIAL_CODEC_BUFFER_BYTES, MAX_CODEC_BUFFER_BYTES))
        var rc = nativeCodecTransform(op, inBuf, input.size, outBuf, tls.intOutA)
        if (rc == ERR_BUFFER_TOO_SMALL && tls.intOutA[0] in 1..MAX_CODEC_BUFFER_BYTES) {
            outBuf = tls.ensureCodecOut(tls.intOutA[0])
            rc = nativeCodecTransform(op, inBuf, input.size, outBuf, tls.intOutA)
        }
        if (rc != ERR_OK) {
            throw IllegalArgumentException("Native codec transform failed (op=$op, rc=$rc).")
        }
        val outLen = tls.intOutA[0]
        val result = ByteArray(outLen)
        if (outLen > 0) {
            outBuf.position(0)
            outBuf.get(result, 0, outLen)
        }
        return result
    }

    fun validateTuningTransaction(existingKeysPacked: ByteArray, newKeysPacked: ByteArray): Boolean {
        ensureLoaded()
        val tls = buffers.get()!!
        val existingBuf = tls.ensureCodecIn(existingKeysPacked.size.coerceAtLeast(1))
        existingBuf.put(existingKeysPacked)
        val newBuf = tls.ensureCodecOut(newKeysPacked.size.coerceAtLeast(1))
        newBuf.put(newKeysPacked)
        return nativeValidateTuningTransaction(
            existingBuf,
            existingKeysPacked.size,
            newBuf,
            newKeysPacked.size,
        ) == ERR_OK
    }

    private fun unpackDiagnostics(fields: LongArray, offset: Int): SubsystemDiagnostics {
        val subsystemId = fields[offset].toInt()
        val status = fields[offset + 1].toInt()
        val rawState = fields[offset + 2]
        val rawSupported = fields[offset + 3]
        val rawCycles = fields[offset + 4]
        val rawErrors = fields[offset + 5]
        return SubsystemDiagnostics(
            subsystemId = subsystemId,
            status = status,
            state = if (rawState == DIAG_NONE_SENTINEL) null else rawState.toInt(),
            supported = if (rawSupported == DIAG_NONE_SENTINEL) null else rawSupported == 1L,
            cycles = if (rawCycles == DIAG_NONE_SENTINEL) null else rawCycles,
            errors = if (rawErrors == DIAG_NONE_SENTINEL) null else rawErrors,
        )
    }

    private fun ensureLoaded() {
        if (!isAvailable) {
            throw IOException("Native IPC library libgb_vpn_core is unavailable.")
        }
    }

    private fun throwIfTransportError(rc: Int, op: String) {
        when (rc) {
            ERR_OK -> return
            ERR_INVALID_INPUT -> throw IllegalArgumentException("Invalid native IPC arguments ($op).")
            ERR_NOT_RUNNING -> throw IOException("Connection refused: daemon socket not running ($op).")
            ERR_ACCESS_DENIED -> throw SecurityException("Permission denied accessing daemon socket ($op).")
            ERR_PEER_UNAUTHORIZED -> throw IllegalStateException("Native daemon failed SO_PEERCRED verification ($op).")
            ERR_TIMEOUT -> throw IOException("Timed out waiting for daemon IPC reply ($op).")
            ERR_PROTOCOL -> throw IllegalArgumentException("Daemon IPC protocol/CRC violation ($op).")
            else -> throw IOException("Daemon IPC I/O failure ($op, rc=$rc).")
        }
    }

    @JvmStatic
    external fun nativeLegacyControl(
        clientUid: Int,
        operation: Int,
        timeoutMs: Long,
        outStatus: IntArray,
        outMsgBuf: ByteBuffer,
        outMsgLen: IntArray,
    ): Int

    @JvmStatic
    external fun nativeProbeDaemon(
        clientUid: Int,
        outOwner: IntArray,
        outMsgBuf: ByteBuffer,
        outMsgLen: IntArray,
    ): Int

    @JvmStatic
    external fun nativeReadDiagnostics(
        clientUid: Int,
        subsystemId: Int,
        sequence: Int,
        timeoutMs: Long,
        outFields: LongArray,
    ): Int

    @JvmStatic
    external fun nativeReadAllDiagnostics(
        clientUid: Int,
        startSequence: Int,
        timeoutMs: Long,
        outFields: LongArray,
        outCount: IntArray,
    ): Int

    @JvmStatic
    external fun nativeSendCommand(
        clientUid: Int,
        subsystemId: Int,
        opcode: Int,
        payload: ByteArray?,
        payloadLen: Int,
        sequence: Int,
        timeoutMs: Long,
        outStatus: IntArray,
        outBodyBuf: ByteBuffer,
        outBodyLen: IntArray,
    ): Int

    @JvmStatic
    external fun nativeUpdateSession(
        clientUid: Int,
        active: Boolean,
        pid: Int,
        profile: Int,
        pkgUtf8: ByteArray?,
        sequence: Int,
        timeoutMs: Long,
        outStatus: IntArray,
    ): Int

    @JvmStatic
    external fun nativeCodecTransform(
        op: Int,
        inputBuf: ByteBuffer,
        inputLen: Int,
        outBuf: ByteBuffer,
        outLen: IntArray,
    ): Int

    @JvmStatic
    external fun nativeValidateTuningTransaction(
        existingKeysBuf: ByteBuffer,
        existingKeysLen: Int,
        newKeysBuf: ByteBuffer,
        newKeysLen: Int,
    ): Int
}
