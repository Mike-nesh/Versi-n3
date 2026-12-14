package com.thapp.gamebooster.infrastructure.system_apis

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import com.thapp.gamebooster.R
import com.thapp.gamebooster.engines.vpn.PacketRefuser
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlinx.coroutines.launch

private const val LBVPN_BUFFER_PADDING_BYTES = 64
private const val LBVPN_IP_VERSION_SHIFT = 4
private const val LBVPN_IP_VERSION_MASK = 0x0F
private const val LBVPN_COUNTER_WINDOW_MS = 1_000L
private const val LBVPN_SINK_POLL_TIMEOUT_MS = 250
private const val LBVPN_MAX_REFUSALS_PER_SECOND = 200
private const val LBVPN_PUBLISH_INTERVAL_MS = 500L

private class SinkState(
    val myGeneration: Int,
    rawInbound: ByteArray,
    val outbound: ByteBuffer,
    val output: FileChannel,
) {
    val inbound: ByteBuffer = ByteBuffer.wrap(rawInbound)
    var windowStart: Long = SystemClock.elapsedRealtime()
    var windowRefusals: Int = 0
    var lastPublish: Long = 0L
}

internal fun LoopbackVpnFirewallService.applyEstablishedBlockTunnel(
    fd: ParcelFileDescriptor,
    addedPackages: Set<String>,
) {
    closeInterface()
    vpnInterface = fd
    activeBlockedPackages = addedPackages
    resetVpnTrafficCounters()
    startSink(fd)
    val added = addedPackages.size
    updateVpnStatus {
        it.copy(
            running = true,
            blockedCount = added,
            capturedCount = added,
            error = null,
            vipGraceActive = false,
        )
    }
    notifyVpnStatus(added)
    beginProtectedGameWatcher()
}

private fun LoopbackVpnFirewallService.startSink(fd: ParcelFileDescriptor) {
    val input = ParcelFileDescriptor.dup(fd.fileDescriptor)
    val output = try {
        ParcelFileDescriptor.dup(fd.fileDescriptor)
    } catch (error: IOException) {
        input.close()
        throw error
    }
    sinkInput = input
    sinkOutput = output
    val myGeneration = ++generation
    sinkActive = true
    var launched = false
    try {
        sinkThread = Thread({ runSink(input, output, myGeneration) }, "gb-vpn-sink").apply {
            isDaemon = true
            start()
        }
        launched = true
    } finally {
        if (!launched) {
            sinkActive = false
            runCatching { input.close() }
            runCatching { output.close() }
            sinkInput = null
            sinkOutput = null
        }
    }
}

private fun LoopbackVpnFirewallService.runSink(
    inputDescriptor: ParcelFileDescriptor,
    outputDescriptor: ParcelFileDescriptor,
    myGeneration: Int,
) {
    val rawInbound = ByteArray(LoopbackVpnFirewallService.TUNNEL_MTU + LBVPN_BUFFER_PADDING_BYTES)
    val pollFd = StructPollfd().apply {
        fd = inputDescriptor.fileDescriptor
        events = OsConstants.POLLIN.toShort()
    }
    val pollArray = arrayOf(pollFd)
    try {
        ParcelFileDescriptor.AutoCloseOutputStream(outputDescriptor).use { outputStream ->
            val state = SinkState(
                myGeneration = myGeneration,
                rawInbound = rawInbound,
                outbound = ByteBuffer.allocateDirect(
                    LoopbackVpnFirewallService.TUNNEL_MTU + LBVPN_BUFFER_PADDING_BYTES,
                ),
                output = outputStream.channel,
            )
            pumpSinkLoop(inputDescriptor, rawInbound, pollFd, pollArray, state)
        }
    } catch (error: IOException) {
        if (sinkActive && myGeneration == generation) {
            android.util.Log.w("GameboosterVPN", "TUN read/write stopped", error)
        }
    } catch (error: java.nio.BufferUnderflowException) {
        android.util.Log.e("GameboosterVPN", "TUN packet parser fault", error)
    } catch (error: IllegalArgumentException) {
        android.util.Log.e("GameboosterVPN", "TUN packet parser fault", error)
    } finally {
        runCatching { inputDescriptor.close() }
        runCatching { outputDescriptor.close() }
        publishSinkCounters(myGeneration)
        notifyStoppedIfStillOwner(myGeneration)
    }
}

private fun LoopbackVpnFirewallService.pumpSinkLoop(
    inputDescriptor: ParcelFileDescriptor,
    rawInbound: ByteArray,
    pollFd: StructPollfd,
    pollArray: Array<StructPollfd>,
    state: SinkState,
) {
    var active = true
    while (active && sinkActive && state.myGeneration == generation) {
        if (!awaitReadableTunFrame(pollFd, pollArray, state.myGeneration)) {
            active = false
        } else {
            val length = readTunFrame(inputDescriptor, rawInbound)
            val isOwnerActive = sinkActive && state.myGeneration == generation
            if (length != null && length < 0) {
                active = false
            } else if (length != null && length > 0 && isOwnerActive) {
                processBlockFrame(state, length)
            }
        }
    }
}

private fun LoopbackVpnFirewallService.notifyStoppedIfStillOwner(myGeneration: Int) {
    if (myGeneration == generation && sinkActive) {
        lifetime.launch {
            if (myGeneration == generation && sinkActive) {
                updateVpnStatus { it.copy(error = getString(R.string.vpn_service_error_tun_reader_stopped)) }
                cleanupAndStop()
            }
        }
    }
}

private fun LoopbackVpnFirewallService.awaitReadableTunFrame(
    pollFd: StructPollfd,
    pollArray: Array<StructPollfd>,
    myGeneration: Int,
): Boolean {
    var result: Boolean? = null
    while (result == null) {
        result = if (!sinkActive || myGeneration != generation) {
            false
        } else {
            pollSingleTunEvent(pollFd, pollArray)
        }
    }
    return result
}

private fun pollSingleTunEvent(
    pollFd: StructPollfd,
    pollArray: Array<StructPollfd>,
): Boolean? {
    pollFd.revents = 0
    val readyCount = try {
        Os.poll(pollArray, LBVPN_SINK_POLL_TIMEOUT_MS)
    } catch (error: ErrnoException) {
        if (error.errno == OsConstants.EINTR) return null
        throw IOException("TUN sink poll failed", error)
    }
    val revents = pollFd.revents.toInt()
    val errMask = OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL
    return when {
        readyCount <= 0 -> null
        (revents and errMask) != 0 -> false
        (revents and OsConstants.POLLIN) != 0 -> true
        else -> null
    }
}

private fun readTunFrame(inputDescriptor: ParcelFileDescriptor, rawInbound: ByteArray): Int? =
    try {
        Os.read(inputDescriptor.fileDescriptor, rawInbound, 0, rawInbound.size)
    } catch (error: ErrnoException) {
        if (error.errno == OsConstants.EAGAIN || error.errno == OsConstants.EINTR) null
        else throw IOException("TUN sink read failed", error)
    }

private fun LoopbackVpnFirewallService.processBlockFrame(
    state: SinkState,
    length: Int,
) {
    state.inbound.position(0)
    state.inbound.limit(length)
    recordInspectedTunFrame(
        length,
        (state.inbound.get(0).toInt() ushr LBVPN_IP_VERSION_SHIFT) and LBVPN_IP_VERSION_MASK,
    )
    val now = SystemClock.elapsedRealtime()
    if (now - state.windowStart >= LBVPN_COUNTER_WINDOW_MS) {
        state.windowStart = now
        state.windowRefusals = 0
    }
    state.outbound.clear()
    val replySize = if (state.windowRefusals < LBVPN_MAX_REFUSALS_PER_SECOND) {
        PacketRefuser.refusal(state.inbound, length, state.outbound)
    } else {
        0
    }
    if (replySize > 0) {
        state.outbound.position(0)
        state.outbound.limit(replySize)
        if (state.output.write(state.outbound) != replySize) {
            throw IOException("Partial TUN IP datagram write")
        }
        state.windowRefusals++
        incrementRefusedTunFrame()
    } else {
        incrementDroppedTunFrame()
    }
    if (now - state.lastPublish >= LBVPN_PUBLISH_INTERVAL_MS) {
        state.lastPublish = now
        publishSinkCounters(state.myGeneration)
    }
}
