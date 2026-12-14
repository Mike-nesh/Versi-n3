package com.thapp.gamebooster.engines.vpn.relay

import com.thapp.gamebooster.core.net.FlowQosClass
import com.thapp.gamebooster.core.net.UdpPacketCodec
import com.thapp.gamebooster.core.net.UidBandwidthLimiter
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey

internal fun ProtectedUdpRelay.flushUdpPending(flow: UdpFlowState) {
    val slot = flow.pending ?: return
    val remaining = slot.bytes.remaining()
    val written = flow.channel.write(slot.bytes)
    if (written == remaining) {
        val uid = (flow.qos as? FlowQosClass.Limited)?.uid
        if (uid != null) limiter?.commitDatagram(uid, UidBandwidthLimiter.Direction.UPLOAD, written)
        flow.reservedPendingBytes = 0
        flow.pending = null
        recycleUdpSlot(slot)
        outboundCount.incrementAndGet()
        flow.lastUsedNanos = System.nanoTime()
        updateUdpInterest(flow)
    } else if (written != 0) {
        throw IOException("Partial UDP datagram cannot be replayed.")
    }
}

internal fun ProtectedUdpRelay.readUdpReplies(flow: UdpFlowState, loop: UdpLoopBuffers) {
    var keepReading = true
    var ticks = 0
    while (keepReading && ticks < UDP_MAX_READS_PER_TICK) {
        ticks++
        keepReading = readSingleUdpReply(flow, loop)
    }
}

private fun ProtectedUdpRelay.readSingleUdpReply(flow: UdpFlowState, loop: UdpLoopBuffers): Boolean {
    val (uid, reserved) = reserveUdpReadQuota(flow)
    if (uid != null && reserved < MIN_UDP_READ_CREDIT) {
        if (reserved > 0) limiter?.refundDatagram(uid, UidBandwidthLimiter.Direction.DOWNLOAD, reserved)
        return false
    }
    loop.recv.clear()
    val received = readFromUdpChannel(flow, loop.recv, uid, reserved, limiter)
    return when {
        received <= 0 -> {
            if (uid != null && reserved > 0) {
                limiter?.refundDatagram(uid, UidBandwidthLimiter.Direction.DOWNLOAD, reserved)
            }
            if (received < 0) throw IOException("UDP channel closed.")
            false
        }
        received >= mtu || !settleUdpDownloadQuota(uid, reserved, received) -> {
            droppedCount.incrementAndGet()
            true
        }
        else -> {
            deliverUdpInboundReply(flow, loop.recv, loop.reply, received)
            true
        }
    }
}

private fun ProtectedUdpRelay.reserveUdpReadQuota(flow: UdpFlowState): Pair<Int?, Int> {
    if (!running.get() ||
        !runCatching { transportReady() && permitFlow(flow.key) }.getOrDefault(false)) {
        throw IOException("UDP flow authorization revoked.")
    }
    val uid = (flow.qos as? FlowQosClass.Limited)?.uid
    val reserved = if (uid != null) {
        limiter?.reserve(uid, UidBandwidthLimiter.Direction.DOWNLOAD, mtu + 1) ?: 0
    } else {
        0
    }
    return uid to reserved
}

private fun readFromUdpChannel(
    flow: UdpFlowState,
    inbound: ByteBuffer,
    uid: Int?,
    reserved: Int,
    limiter: UidBandwidthLimiter? = null,
): Int = try {
    flow.channel.read(inbound)
} catch (error: IOException) {
    if (uid != null) limiter?.refundDatagram(uid, UidBandwidthLimiter.Direction.DOWNLOAD, reserved)
    throw error
}

private fun ProtectedUdpRelay.settleUdpDownloadQuota(uid: Int?, reserved: Int, received: Int): Boolean {
    if (uid == null) return true
    if (received <= reserved) {
        limiter?.settle(uid, UidBandwidthLimiter.Direction.DOWNLOAD, reserved, received)
        return true
    }
    val deficit = received - reserved
    val extra = limiter?.reserve(uid, UidBandwidthLimiter.Direction.DOWNLOAD, deficit) ?: 0
    if (extra == deficit) {
        limiter?.settle(uid, UidBandwidthLimiter.Direction.DOWNLOAD, reserved + extra, received)
        return true
    }
    limiter?.refundDatagram(uid, UidBandwidthLimiter.Direction.DOWNLOAD, reserved + extra)
    return false
}

private fun ProtectedUdpRelay.deliverUdpInboundReply(
    flow: UdpFlowState,
    inbound: ByteBuffer,
    reply: ByteBuffer,
    received: Int,
) {
    inbound.flip()
    if (flow.key.destinationPort == UDP_DNS_PORT) {
        val gateway = dnsGateway
        val candidate = flow.outstandingDns.candidate(inbound, received)
        if (gateway == null || !gateway.response(
                flow.key, candidate, inbound, received, ownerUid = flow.ownerUid,
            )) {
            droppedCount.incrementAndGet()
            return
        }
        if (candidate != null) flow.outstandingDns.completeDnsQuestion(candidate)
    }
    val length = UdpPacketCodec.encodeReply(flow.key, inbound, reply, mtu)
    if (length == 0) {
        droppedCount.incrementAndGet()
        return
    }
    val accepted = try {
        offerTunReply(reply, length)
    } catch (_: RuntimeException) {
        false
    }
    if (accepted) {
        inboundCount.incrementAndGet()
        flow.lastUsedNanos = System.nanoTime()
    } else {
        droppedCount.incrementAndGet()
    }
}

internal fun ProtectedUdpRelay.removeUdpFlow(
    flows: MutableMap<UdpPacketCodec.FlowKey, UdpFlowState>,
    flow: UdpFlowState,
) {
    if (flows.remove(flow.key) != null) flowCount.decrementAndGet()
    closeUdpFlow(flow)
}

internal fun ProtectedUdpRelay.updateUdpInterest(flow: UdpFlowState) {
    if (!flow.selectionKey.isValid) return
    var ops = if (flow.pending != null) SelectionKey.OP_WRITE else 0
    val uid = (flow.qos as? FlowQosClass.Limited)?.uid
    val canRead = uid == null ||
        (limiter?.available(uid, UidBandwidthLimiter.Direction.DOWNLOAD) ?: 0) >= MIN_UDP_READ_CREDIT
    if (canRead) ops = ops or SelectionKey.OP_READ
    flow.selectionKey.interestOps(ops)
}

internal fun ProtectedUdpRelay.closeUdpFlow(flow: UdpFlowState) {
    val pending = flow.pending
    flow.pending = null
    if (pending != null) {
        val uid = (flow.qos as? FlowQosClass.Limited)?.uid
        if (uid != null && flow.reservedPendingBytes > 0) {
            limiter?.refundDatagram(uid, UidBandwidthLimiter.Direction.UPLOAD, flow.reservedPendingBytes)
        }
        flow.reservedPendingBytes = 0
        recycleUdpSlot(pending)
    }
    flow.outstandingDns.clear()
    runCatching { flow.selectionKey.cancel() }
    runCatching { flow.channel.close() }
}
