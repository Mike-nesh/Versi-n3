package com.thapp.gamebooster.engines.vpn.relay

import com.thapp.gamebooster.core.net.TcpFlowMachine
import com.thapp.gamebooster.core.net.TcpPacketCodec
import com.thapp.gamebooster.core.net.UidBandwidthLimiter
import java.io.IOException
import java.nio.ByteBuffer

internal fun ProtectedTcpRelay.sendTcpConnectRefusal(
    id: TcpPacketCodec.FlowKey,
    clientNext: Long,
    reply: ByteBuffer,
    empty: ByteBuffer = TCP_EMPTY_PAYLOAD,
) {
    if (!isTcpRelayReady() || !runCatching { permitFlow(id) }.getOrDefault(false)) return
    val written = TcpPacketCodec.reply(
        id,
        seq = 0L,
        ack = clientNext,
        flags = TcpPacketCodec.RST or TcpPacketCodec.ACK,
        advertisedWindow = 0,
        payload = empty,
        destination = reply,
        mtu = mtu,
    )
    if (written > 0) enqueueTcpReply(reply, written)
}

internal fun ProtectedTcpRelay.sendOrphanTcpReset(
    id: TcpPacketCodec.FlowKey,
    view: TcpPacketCodec.View,
    reply: ByteBuffer,
    empty: ByteBuffer,
) {
    if (!isTcpRelayReady() || (view.flags and TcpPacketCodec.RST) != 0) return
    if (!runCatching { permitFlow(id) }.getOrDefault(false)) return
    val hasAck = (view.flags and TcpPacketCodec.ACK) != 0
    val seq = if (hasAck) view.ack else 0L
    val synOrFin = if ((view.flags and (TcpPacketCodec.SYN or TcpPacketCodec.FIN)) != 0) 1 else 0
    val ack = TcpPacketCodec.increment(view.seq, view.payloadLength + synOrFin)
    val flags = if (hasAck) TcpPacketCodec.RST else (TcpPacketCodec.RST or TcpPacketCodec.ACK)
    val written = TcpPacketCodec.reply(
        id,
        seq = seq,
        ack = ack,
        flags = flags,
        advertisedWindow = 0,
        payload = empty,
        destination = reply,
        mtu = mtu,
    )
    if (written > 0) enqueueTcpReply(reply, written)
}

internal fun ProtectedTcpRelay.finishTcpConnect(
    flow: TcpFlowState,
    reply: ByteBuffer,
    empty: ByteBuffer,
) {
    if (!flow.channel.finishConnect()) return
    if (flow.machine.connected(System.nanoTime() / NANOS_PER_MILLISECOND)) {
        sendTcpPending(flow, reply, empty)
    }
    updateTcpInterest(flow)
}

internal fun ProtectedTcpRelay.writeTcpToRemote(
    flow: TcpFlowState,
    reply: ByteBuffer,
    empty: ByteBuffer,
) {
    if (flow.acceptedClientBytes == 0 || !flow.channel.isConnected) return
    val wanted = flow.toRemote.remaining()
    val allowed = reserveTcpQuota(flow, UidBandwidthLimiter.Direction.UPLOAD, wanted)
    if (allowed <= 0) return
    val previousLimit = flow.toRemote.limit()
    flow.toRemote.limit(flow.toRemote.position() + allowed)
    val accepted = try {
        flow.channel.write(flow.toRemote)
    } catch (error: IOException) {
        refundTcpQuota(flow, UidBandwidthLimiter.Direction.UPLOAD, allowed, 0)
        throw error
    } finally {
        flow.toRemote.limit(previousLimit)
    }
    refundTcpQuota(flow, UidBandwidthLimiter.Direction.UPLOAD, allowed, accepted.coerceAtLeast(0))
    if (accepted < 0) throw IOException("TCP upstream closed.")
    if (flow.toRemote.hasRemaining()) return
    val bytes = flow.acceptedClientBytes
    flow.acceptedClientBytes = 0
    flow.toRemote.clear()
    if (flow.machine.forwardedClientData(bytes)) {
        upstreamBytes.addAndGet(bytes.toLong())
        if (flow.machine.consumeRemoteShutdownRequest()) {
            flow.channel.socket().shutdownOutput()
        }
        sendTcpAck(flow, reply, empty)
    }
}

internal fun ProtectedTcpRelay.readTcpFromRemote(
    flow: TcpFlowState,
    reply: ByteBuffer,
    empty: ByteBuffer,
) {
    val headerBytes = if (flow.id.version == IPV4_VERSION) {
        MIN_IPV4_TCP_PACKET_BYTES
    } else {
        MIN_IPV6_TCP_PACKET_BYTES
    }
    val bytes = minOf(flow.machine.clientMss, flow.machine.advertisedClientWindow, mtu - headerBytes)
    val allowed = if (canReadRemoteTcp(flow) && bytes >= 1) {
        reserveTcpQuota(flow, UidBandwidthLimiter.Direction.DOWNLOAD, bytes)
    } else {
        0
    }
    if (allowed <= 0) return
    flow.fromRemote.clear()
    flow.fromRemote.limit(allowed)
    val received = try {
        flow.channel.read(flow.fromRemote)
    } catch (error: IOException) {
        refundTcpQuota(flow, UidBandwidthLimiter.Direction.DOWNLOAD, allowed, 0)
        throw error
    }
    refundTcpQuota(flow, UidBandwidthLimiter.Direction.DOWNLOAD, allowed, received.coerceAtLeast(0))
    if (received < 0) {
        flow.sawRemoteEof = true
        transmitTcpRemoteFin(flow, reply, empty, System.nanoTime() / NANOS_PER_MILLISECOND)
    } else if (received > 0) {
        flow.fromRemote.flip()
        flow.serverDataHeld = true
        transmitTcpHeldData(flow, reply)
    }
}

internal fun ProtectedTcpRelay.transmitTcpHeldData(flow: TcpFlowState, reply: ByteBuffer) {
    if (!flow.serverDataHeld || flow.machine.pending != null) return
    val size = flow.fromRemote.remaining()
    if (!flow.machine.canSendRemoteData(size)) return
    val written = TcpPacketCodec.reply(
        flow.id,
        flow.machine.serverNext,
        flow.machine.clientNext,
        TcpPacketCodec.ACK or TcpPacketCodec.PSH,
        clientTcpWindow(flow),
        flow.fromRemote,
        reply,
        mtu,
    )
    if (written > 0 && enqueueTcpReply(reply, written)) {
        flow.machine.sentRemoteData(size, System.nanoTime() / NANOS_PER_MILLISECOND)
        downstreamBytes.addAndGet(size.toLong())
    }
}

internal fun ProtectedTcpRelay.transmitTcpRemoteFin(
    flow: TcpFlowState,
    reply: ByteBuffer,
    empty: ByteBuffer,
    nowMillis: Long,
) {
    if (!flow.sawRemoteEof || !flow.machine.canSendRemoteFin()) return
    val length = TcpPacketCodec.reply(
        flow.id,
        flow.machine.serverNext,
        flow.machine.clientNext,
        TcpPacketCodec.FIN or TcpPacketCodec.ACK,
        0,
        empty,
        reply,
        mtu,
    )
    if (length > 0 && enqueueTcpReply(reply, length)) {
        flow.machine.sentRemoteFin(nowMillis)
    }
}

internal fun ProtectedTcpRelay.sendTcpAck(flow: TcpFlowState, reply: ByteBuffer, empty: ByteBuffer) {
    val window = clientTcpWindow(flow)
    val length = TcpPacketCodec.reply(
        flow.id,
        flow.machine.serverNext,
        flow.machine.clientNext,
        TcpPacketCodec.ACK,
        window,
        empty,
        reply,
        mtu,
    )
    if (length > 0 && enqueueTcpReply(reply, length)) {
        flow.advertisedWindow = window
        flow.lastWindowUpdateNanos = System.nanoTime()
    } else {
        dropped.incrementAndGet()
    }
}

internal fun ProtectedTcpRelay.sendTcpPending(
    flow: TcpFlowState,
    reply: ByteBuffer,
    empty: ByteBuffer,
): Boolean {
    val flight = flow.machine.pending ?: return false
    val payload = if (flight.kind == TcpFlowMachine.PendingKind.PAYLOAD) flow.fromRemote else empty
    val flags = when (flight.kind) {
        TcpFlowMachine.PendingKind.SYN -> TcpPacketCodec.SYN or TcpPacketCodec.ACK
        TcpFlowMachine.PendingKind.PAYLOAD -> TcpPacketCodec.PSH or TcpPacketCodec.ACK
        TcpFlowMachine.PendingKind.FIN -> TcpPacketCodec.FIN or TcpPacketCodec.ACK
    }
    val mss = if (flight.kind == TcpFlowMachine.PendingKind.SYN) flow.machine.localReceiveMss else 0
    val window = clientTcpWindow(flow)
    val length = TcpPacketCodec.reply(
        flow.id,
        flight.seq,
        flow.machine.clientNext,
        flags,
        window,
        payload,
        reply,
        mtu,
        synMss = mss,
    )
    if (length > 0 && enqueueTcpReply(reply, length)) {
        flow.advertisedWindow = window
        flow.lastWindowUpdateNanos = System.nanoTime()
        return true
    }
    return false
}

internal fun ProtectedTcpRelay.checkTcpRetransmission(
    flow: TcpFlowState,
    nowMillis: Long,
    reply: ByteBuffer,
    empty: ByteBuffer,
): Boolean {
    if (!flow.machine.retransmissionDue(nowMillis)) return true
    val outstanding = flow.machine.pending ?: return true
    if (outstanding.attempts >= TcpFlowMachine.MAX_RETRIES) return false
    if (sendTcpPending(flow, reply, empty)) {
        if (!flow.machine.markRetry(nowMillis)) return false
        retransmissions.incrementAndGet()
    }
    return true
}
